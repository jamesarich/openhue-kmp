package io.openhue.kmp

import io.openhue.kmp.discovery.DiscoveredBridge
import io.openhue.kmp.testing.FakeHueBridge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ConnectTest {
    private val fake = FakeHueBridge()
    private val states = mutableListOf<ConnectState>()

    private fun connector(
        store: HueCredentialStore,
        discover: () -> Flow<DiscoveredBridge> = { flowOf(fake.discovered) },
        pairingTimeout: Duration = 30.seconds,
    ) = Connector(
        store = store,
        options = ConnectOptions(
            deviceType = "openhue-test#ci",
            selectBridge = { it.firstOrNull() },
            onState = { states += it },
            pairingTimeout = pairingTimeout,
            pollInterval = 100.milliseconds,
        ),
        config = HueClientConfig().apply { engine = fake.engine },
        discover = discover,
    )

    private fun stored(appKey: String = "fake-app-key") =
        StoredBridge(fake.bridgeId, fake.host, 443, AppCredentials(appKey, null))

    private fun pairingRequests() = fake.requests.count { it.url.encodedPath == "/api" }

    // Catches a first connect that pairs but forgets to store the key and the bridge's address.
    @Test
    fun firstRunPairsAndStoresBridge() = realTimeTest {
        fake.pressLinkButton()
        val store = InMemoryCredentialStore()

        connector(store).connect(null).use { connection ->
            assertTrue(connection.paired)
            assertEquals(
                stored("fake-paired-app-key-1").copy(
                    credentials = AppCredentials(
                        "fake-paired-app-key-1",
                        "1".padStart(32, '0'),
                    )
                ),
                store.load(fake.bridgeId)
            )
        }
        assertEquals(
            listOf(ConnectState.Discovering, ConnectState.PressLinkButton(fake.host), ConnectState.Connected),
            states
        )
    }

    // Catches every launch rediscovering (seconds of mDNS) or pairing again when one bridge is already stored.
    @Test
    fun storedBridgeConnectsWithoutDiscoveryOrPairing() = realTimeTest {
        val store = InMemoryCredentialStore().apply { save(stored()) }

        connector(store, discover = { error("discovery must not run") }).connect(null).use { connection ->
            assertFalse(connection.paired)
        }
        assertEquals(0, pairingRequests())
    }

    // Catches a revoked key leaving the app stuck: it must be dropped and replaced by pairing once.
    @Test
    fun revokedKeyIsReplacedByPairingOnce() = realTimeTest {
        val store = InMemoryCredentialStore().apply { save(stored()) }
        fake.revokeKeys()
        fake.pressLinkButton()

        connector(store).connect(null).use { connection ->
            assertTrue(connection.paired)
            assertEquals("fake-paired-app-key-1", store.load(fake.bridgeId)?.credentials?.appKey)
        }
        assertEquals(1, pairingRequests())
    }

    // Catches a key from the environment being silently replaced by pairing, which nothing could persist.
    @Test
    fun revokedEnvironmentKeyThrows() = realTimeTest {
        val env = HueEnvironment(host = fake.host, bridgeId = fake.bridgeId, appKey = "fake-app-key")
        fake.revokeKeys()
        fake.pressLinkButton()

        val error = assertFailsWith<HueApiException> { connector(EnvironmentCredentialStore(env)).connect(null) }
        assertEquals(403, error.status)
        assertEquals(0, pairingRequests())
    }

    // Catches an environment host without a bridge id being ignored: discovery would then hand the app key to the
    // first bridge it finds, whatever host the user configured.
    @Test
    fun environmentHostWithoutBridgeIdConnectsToThatHost() = realTimeTest {
        val env = HueEnvironment(host = fake.host, appKey = "fake-app-key")

        val connection = connector(EnvironmentCredentialStore(env), discover = { error("discovery must not run") })
            .connect(null)

        assertEquals(fake.bridgeId, connection.bridge.bridgeId)
        assertEquals(0, pairingRequests())
    }

    // Catches discovery picking an unknown bridge over one the app already has credentials for.
    @Test
    fun storedBridgeIsPreferredAmongDiscovered() = realTimeTest {
        val elsewhere = StoredBridge("0017880000000002", "192.0.2.99", 443, AppCredentials("other-app-key", null))
        val store = InMemoryCredentialStore().apply {
            save(stored())
            save(elsewhere)
        }
        val stranger = DiscoveredBridge("0017880000000003", "192.0.2.50", 443, DiscoveredBridge.Source.MDNS)

        connector(store, discover = { flowOf(stranger, fake.discovered) }).connect(null).use { connection ->
            assertEquals(fake.bridgeId, connection.bridge.bridgeId)
            assertFalse(connection.paired)
        }
    }

    // Catches an empty network ending in a confusing error instead of the documented one.
    @Test
    fun noBridgeFound() = realTimeTest {
        assertFailsWith<BridgeNotFoundException> {
            connector(InMemoryCredentialStore(), discover = { emptyFlow() }).connect(null)
        }
    }

    // Catches pairing that never ends, or ends with the wrong error, when nobody presses the button.
    @Test
    fun pairingTimeoutIsReported() = realTimeTest {
        assertFailsWith<LinkButtonNotPressedException> {
            connector(InMemoryCredentialStore(), pairingTimeout = 2.seconds).connect(null)
        }
    }

    // Catches an unreadable stored entry bricking connect instead of being dropped and paired again.
    @Test
    fun corruptedEntryIsDroppedAndPaired() = realTimeTest {
        val backing = InMemoryCredentialStore().apply { save(stored()) }
        val corrupted = object : HueCredentialStore by backing {
            var broken = true

            override suspend fun load(bridgeId: String): StoredBridge? {
                if (broken) throw HueCredentialStoreException(HueCredentialStoreException.Reason.Corrupted)
                return backing.load(bridgeId)
            }

            override suspend fun delete(bridgeId: String) {
                broken = false
                backing.delete(bridgeId)
            }
        }
        fake.pressLinkButton()

        connector(corrupted).connect(null).use { connection -> assertTrue(connection.paired) }
        assertEquals("fake-paired-app-key-1", backing.load(fake.bridgeId)?.credentials?.appKey)
    }

    // Catches an unreadable store bricking connect: listing it fails, so connect must discover and pair instead.
    @Test
    fun unreadableStoreFallsBackToDiscoveryAndPairing() = realTimeTest {
        val backing = InMemoryCredentialStore()
        val unreadable = object : HueCredentialStore by backing {
            override suspend fun list(): List<StoredBridge> =
                throw HueCredentialStoreException(HueCredentialStoreException.Reason.Corrupted)
        }
        fake.pressLinkButton()

        connector(unreadable).connect(null).use { connection -> assertTrue(connection.paired) }
        assertEquals("fake-paired-app-key-1", backing.load(fake.bridgeId)?.credentials?.appKey)
    }

    // Catches an address typed in by hand being used without its bridge id, which would skip pinning.
    @Test
    fun addressWithoutIdResolvesIt() = realTimeTest {
        val store = InMemoryCredentialStore().apply { save(stored()) }

        connector(store).connect(BridgeAddress(fake.host)).use { connection ->
            assertEquals(fake.bridgeId, connection.bridge.bridgeId)
        }
        assertTrue(fake.requests.any { it.url.encodedPath == "/api/0/config" })
    }

    // Catches device types the bridge rejects only after the user pressed the button.
    @Test
    fun invalidDeviceTypeIsRejectedUpFront() {
        assertFailsWith<IllegalArgumentException> { ConnectOptions("no-separator", { null }, {}, 1.seconds) }
        assertFailsWith<IllegalArgumentException> {
            ConnectOptions(
                "an-app-name-over-twenty#cli",
                { null },
                {},
                1.seconds
            )
        }
    }
}

// The fake bridge answers on a real thread, so connect runs on real time: under runTest's virtual clock the pairing
// timeout would expire before the bridge's reply arrives.
private fun realTimeTest(body: suspend CoroutineScope.() -> Unit) =
    runTest { withContext(Dispatchers.Default) { body() } }
