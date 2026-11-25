package io.openhue.kmp.credentials

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.testing.verifyCredentialStoreContract
import kotlinx.coroutines.test.runTest
import kotlin.experimental.ExperimentalNativeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KeychainCredentialStoreTest {
    // Catches the keychain store's logic (encoding, list, overwrite, delete) breaking the store contract.
    @Test
    fun meetsContractOnFakeBackend() = runTest {
        verifyCredentialStoreContract(KeychainCredentialStore("io.openhue.kmp.test", FakeKeychain()))
    }

    // Catches an item filed under one bridge id being returned for another.
    @Test
    fun itemUnderWrongAccountIsCorrupted() = runTest {
        val keychain = FakeKeychain()
        val store = KeychainCredentialStore("io.openhue.kmp.test", keychain)
        store.save(StoredBridge("0017880000abcdef", "192.0.2.10", 443, AppCredentials("keychain-app-key", null)))
        keychain.items["0017880000fedcba"] = keychain.items.getValue("0017880000abcdef")

        assertFailsWith<HueCredentialStoreException> { store.load("0017880000fedcba") }
    }

    // Catches the app's own keychain items under the same service failing the list, which would block connect.
    @Test
    fun listSkipsForeignItems() = runTest {
        val keychain = FakeKeychain()
        keychain.items["app-session-token"] = "not an openhue entry".encodeToByteArray()
        val store = KeychainCredentialStore("io.openhue.kmp.test", keychain)
        val bridge = StoredBridge("0017880000abcdef", "192.0.2.10", 443, AppCredentials("keychain-app-key", null))
        store.save(bridge)

        assertEquals(listOf(bridge), store.list())
    }

    // Catches the real keychain calls (dictionary bridging, add-then-update, delete of a missing item) failing on a
    // real keychain. Runs on the macOS host only: iOS simulator test binaries have no keychain entitlement. Over ssh
    // the login keychain is locked (errSecInteractionNotAllowed); that prints LIVE-KEYCHAIN-LOCKED, which is not a pass.
    @OptIn(ExperimentalNativeApi::class)
    @Test
    fun realKeychainOnMacos() = runTest {
        if (Platform.osFamily != OsFamily.MACOSX) return@runTest
        val service = "io.openhue.kmp.test.${kotlin.random.Random.nextLong().toULong()}"
        val store = KeychainCredentialStore(service)
        val probe = StoredBridge("0017880000000001", "192.0.2.1", 443, AppCredentials("keychain-probe", null))
        try {
            store.save(probe)
        } catch (e: HueCredentialStoreException) {
            if (e.osStatus != ERR_SEC_INTERACTION_NOT_ALLOWED) throw e
            println("LIVE-KEYCHAIN-LOCKED")
            return@runTest
        }
        store.delete(probe.bridgeId)
        try {
            verifyCredentialStoreContract(store)
            val bridge = StoredBridge(
                "0017880000abcdef",
                "192.0.2.10",
                443,
                AppCredentials("keychain-app-key", "keychain-client-key")
            )
            store.save(bridge)
            store.save(bridge.copy(host = "192.0.2.11"))
            assertEquals("192.0.2.11", store.load(bridge.bridgeId)?.host)
            println("LIVE-KEYCHAIN-OK")
        } finally {
            store.list().forEach { store.delete(it.bridgeId) }
        }
    }
}

private class FakeKeychain : KeychainBackend {
    val items = LinkedHashMap<String, ByteArray>()

    override fun accounts(service: String): List<String> = items.keys.toList()

    override fun read(service: String, account: String): ByteArray? = items[account]

    override fun write(service: String, account: String, data: ByteArray) {
        items[account] = data
    }

    override fun delete(service: String, account: String) {
        items.remove(account)
    }
}

private const val ERR_SEC_INTERACTION_NOT_ALLOWED = -25308
