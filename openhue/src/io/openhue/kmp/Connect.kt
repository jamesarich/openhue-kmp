@file:MustUseReturnValues

package io.openhue.kmp

import io.openhue.kmp.HueCredentialStoreException.Reason
import io.openhue.kmp.discovery.DiscoveredBridge
import io.openhue.kmp.discovery.discoverBridges
import io.openhue.kmp.tls.HueRootCertificates
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A connected client, the bridge it talks to, and whether this connect had to pair. Closing it closes [client]. */
public class HueConnection internal constructor(
    public val client: HueClient,
    public val bridge: StoredBridge,
    public val paired: Boolean,
) : AutoCloseable {
    override fun close() {
        client.close()
    }
}

/** Progress of [connectToBridge], for UI. */
public sealed interface ConnectState {
    /** Looking for bridges on the network. */
    public data object Discovering : ConnectState

    /** No stored credentials: press the link button on the bridge at [host] now. */
    public data class PressLinkButton(public val host: String) : ConnectState

    /** The client is connected and its credentials work. */
    public data object Connected : ConnectState
}

/**
 * Connects to a bridge in one call: picks the bridge, reuses its stored credentials or pairs and stores new ones, and
 * checks that the credentials still work.
 *
 * The bridge is [bridge] when given. Otherwise a single bridge in [store] is used without discovery (and rediscovered
 * if it cannot be reached), or discovery runs ([ConnectState.Discovering]) with bridges that have stored credentials
 * ranked first, and [selectBridge] picks one. A stored entry that cannot be read is deleted and treated as absent.
 * Pairing announces [ConnectState.PressLinkButton] and waits up to [pairingTimeout].
 *
 * A key the bridge has revoked is deleted and paired again once. From an [EnvironmentCredentialStore] it throws
 * instead, since the environment cannot be rewritten.
 *
 * @throws BridgeNotFoundException when discovery finds no bridge that [selectBridge] accepts.
 * @throws LinkButtonNotPressedException when pairing times out.
 * @throws IllegalArgumentException when [deviceType] is not `app#device` within the bridge's limits.
 */
public suspend fun connectToBridge(
    store: HueCredentialStore,
    deviceType: String,
    bridge: BridgeAddress? = null,
    selectBridge: (List<DiscoveredBridge>) -> DiscoveredBridge? = { it.firstOrNull() },
    useCloud: Boolean = true,
    onState: suspend (ConnectState) -> Unit = {},
    pairingTimeout: Duration = 30.seconds,
    configure: HueClientConfig.() -> Unit = {},
): HueConnection = Connector(
    store = store,
    options = ConnectOptions(deviceType, selectBridge, onState, pairingTimeout),
    config = HueClientConfig().apply(configure),
    discover = { discoverBridges(useCloud = useCloud) },
).connect(bridge)

/** The behavior settings of one [connectToBridge] call. */
internal class ConnectOptions(
    val deviceType: String,
    val selectBridge: (List<DiscoveredBridge>) -> DiscoveredBridge?,
    val onState: suspend (ConnectState) -> Unit,
    val pairingTimeout: Duration,
    val pollInterval: Duration = 1.seconds,
) {
    init {
        validateDeviceType(deviceType)
    }
}

/** [connectToBridge] with the discovery source injected, for tests. */
internal class Connector(
    private val store: HueCredentialStore,
    private val options: ConnectOptions,
    private val config: HueClientConfig,
    private val discover: () -> Flow<DiscoveredBridge>,
    private val anchorsPem: List<String> = HueRootCertificates.pem,
) {
    private val onState = options.onState

    suspend fun connect(bridge: BridgeAddress?): HueConnection {
        if (bridge != null) return connectTo(withId(bridge))
        // A host from the environment without a bridge id still names the bridge: never send its key to another one.
        if (store is EnvironmentCredentialStore) store.unidentifiedAddress?.let { return connectTo(withId(it)) }
        val known = knownBridges()
        if (known.size == 1) {
            try {
                return connectTo(known.single().address())
            } catch (_: HueTransportException) {
                // The stored address is stale; look for the bridge again.
            } catch (_: BridgeTrustException) {
                // Another device now answers at the stored address; look for the bridge again.
            }
        }
        return connectTo(discovered(known))
    }

    /** The stored bridges, or none when the store cannot be read: discovery and pairing then recover. */
    private suspend fun knownBridges(): List<StoredBridge> = try {
        store.list()
    } catch (e: HueCredentialStoreException) {
        if (e.reason != Reason.Corrupted) throw e
        emptyList()
    }

    private suspend fun connectTo(address: BridgeAddress): HueConnection {
        val id = normalizeBridgeId(checkNotNull(address.bridgeId))
        var paired = false
        var stored =
            loadOrNull(id)?.let { refreshAddress(it, address) } ?: pairAndSave(id, address).also { paired = true }
        var client = probedOrRevoked(stored)
        if (client == null) {
            store.delete(id)
            stored = pairAndSave(id, address)
            paired = true
            client = probedOrRevoked(stored) ?: throw HueApiException(HTTP_FORBIDDEN, emptyList())
        }
        onState(ConnectState.Connected)
        return HueConnection(client, stored, paired)
    }

    /**
     * A client for [stored] whose credentials just worked, or `null` when the bridge revoked them and the store can
     * replace them. Any other failure, including a revoked key from an [EnvironmentCredentialStore], is thrown.
     */
    private suspend fun probedOrRevoked(stored: StoredBridge): HueClient? {
        val client = clientFor(stored)
        var probed = false
        try {
            probe(client)
            probed = true
            return client
        } catch (e: HueApiException) {
            if (e.isRevokedKey() && store !is EnvironmentCredentialStore) return null
            throw e
        } finally {
            // Whatever ended the probe, including cancellation, the client must not outlive it.
            if (!probed) client.close()
        }
    }

    private suspend fun discovered(known: List<StoredBridge>): BridgeAddress {
        onState(ConnectState.Discovering)
        val knownIds = known.map { it.bridgeId }.toSet()
        val found = discover().toList().sortedByDescending { normalizeBridgeId(it.id) in knownIds }
        val chosen = options.selectBridge(found) ?: throw BridgeNotFoundException()
        return BridgeAddress(chosen.host, chosen.port, normalizeBridgeId(chosen.id))
    }

    private suspend fun withId(address: BridgeAddress): BridgeAddress =
        if (address.bridgeId != null) {
            address
        } else {
            address.copy(bridgeId = resolveBridgeId(address.host, address.port, config, anchorsPem))
        }

    private suspend fun loadOrNull(id: String): StoredBridge? = try {
        store.load(id)
    } catch (e: HueCredentialStoreException) {
        if (e.reason != Reason.Corrupted) throw e
        store.delete(id)
        null
    }

    /** Keeps the stored entry's credentials but moves it to where the bridge was just found. */
    private suspend fun refreshAddress(stored: StoredBridge, address: BridgeAddress): StoredBridge {
        if (stored.host == address.host && stored.port == address.port) return stored
        val moved = stored.copy(host = address.host, port = address.port)
        if (store !is EnvironmentCredentialStore) store.save(moved)
        return moved
    }

    private suspend fun pairAndSave(id: String, address: BridgeAddress): StoredBridge {
        if (store is EnvironmentCredentialStore) throw HueCredentialStoreException(Reason.Denied)
        onState(ConnectState.PressLinkButton(address.host))
        val credentials =
            pair(
                address.copy(bridgeId = id),
                options.deviceType,
                options.pairingTimeout,
                options.pollInterval,
                config,
                anchorsPem,
            )
        return StoredBridge(id, address.host, address.port, credentials).also { store.save(it) }
    }

    private fun clientFor(stored: StoredBridge): HueClient =
        HueClient(stored.address(), stored.credentials, config, anchorsPem)

    private suspend fun probe(client: HueClient) {
        val _ = client.bridges.list()
    }
}

private fun HueApiException.isRevokedKey(): Boolean = status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN

/** The bridge accepts `app#device` with an app name of at most 20 characters and a device name of at most 19. */
private fun validateDeviceType(deviceType: String) {
    val parts = deviceType.split('#')
    require(
        parts.size == 2 &&
            parts[0].length in 1..MAX_APP_NAME &&
            parts[1].length in 1..MAX_DEVICE_NAME,
    ) { "deviceType must be app#device, with at most $MAX_APP_NAME and $MAX_DEVICE_NAME characters" }
}

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val MAX_APP_NAME = 20
private const val MAX_DEVICE_NAME = 19
