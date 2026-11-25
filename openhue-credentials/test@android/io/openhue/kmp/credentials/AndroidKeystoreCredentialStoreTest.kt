package io.openhue.kmp.credentials

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.testing.verifyCredentialStoreContract
import kotlinx.coroutines.test.runTest
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

// The Android Keystore is not available on the host, so these run the store's logic with a software AES key;
// samples/android checks the Keystore itself on a device.
class AndroidKeystoreCredentialStoreTest {
    private val dir: File = createTempDirectory("openhue-android-store").toFile()
    private val file = File(dir, "store.json")
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val bridge =
        StoredBridge("0017880000abcdef", "192.0.2.10", 443, AppCredentials("android-app-key", "android-client-key"))

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    // Catches the encrypted store breaking the contract connectToBridge relies on.
    @Test
    fun meetsContract() = runTest {
        verifyCredentialStoreContract(AndroidKeystoreCredentialStore(file) { key })
    }

    // Catches keys written to disk in the clear.
    @Test
    fun fileHoldsNoPlaintextKeys() = runTest {
        AndroidKeystoreCredentialStore(file) { key }.save(bridge)

        val bytes = file.readText()
        assertFalse("android-app-key" in bytes)
        assertFalse("android-client-key" in bytes)
    }

    // Catches an entry that stops decrypting being read as garbage or as "not stored" instead of reported.
    @Test
    fun entryUnderAnotherKeyIsCorrupted() = runTest {
        AndroidKeystoreCredentialStore(file) { key }.save(bridge)
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        val error = assertFailsWith<HueCredentialStoreException> {
            AndroidKeystoreCredentialStore(file) { otherKey }.load(bridge.bridgeId)
        }
        assertEquals(HueCredentialStoreException.Reason.Corrupted, error.reason)
    }

    // Catches one undecryptable entry failing the whole list, which would block connectToBridge from recovering.
    @Test
    fun listSkipsEntriesThatNoLongerDecrypt() = runTest {
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        AndroidKeystoreCredentialStore(file) { otherKey }.save(bridge)
        val store = AndroidKeystoreCredentialStore(file) { key }
        val fresh = bridge.copy(bridgeId = "0017880000fedcba")
        store.save(fresh)

        assertEquals(listOf(fresh), store.list())
    }

    // Catches a corrupt file blocking recovery: deleting and saving fresh credentials must replace it.
    @Test
    fun corruptFileIsReplacedOnWrite() = runTest {
        val store = AndroidKeystoreCredentialStore(file) { key }
        store.save(bridge)
        file.writeText("{not json")

        store.delete(bridge.bridgeId)
        store.save(bridge)
        assertEquals(bridge, store.load(bridge.bridgeId))
    }

    // Catches an entry copied under another bridge id still decrypting: the id is bound as associated data.
    @Test
    fun entryMovedToAnotherIdIsCorrupted() = runTest {
        AndroidKeystoreCredentialStore(file) { key }.save(bridge)
        file.writeText(file.readText().replace("0017880000abcdef", "0017880000fedcba"))

        assertFailsWith<HueCredentialStoreException> {
            AndroidKeystoreCredentialStore(file) { key }.load("0017880000fedcba")
        }
    }
}
