package io.openhue.kmp.credentials

import io.openhue.kmp.HueCredentialStore
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.HueCredentialStoreException.Reason
import io.openhue.kmp.StoredBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import platform.Foundation.NSBundle

/**
 * Stores each bridge as a generic-password item in the keychain, with the bridge id as its account and [service] as
 * its service. On iOS items are readable after the first unlock and never leave the device. On macOS they go to the
 * login keychain, which works for unsigned command-line tools; the data protection keychain would need an entitlement.
 *
 * Keychain failures raise [HueCredentialStoreException] with the keychain's `OSStatus` in
 * [HueCredentialStoreException.osStatus].
 */
public class KeychainCredentialStore internal constructor(
    private val service: String,
    private val backend: KeychainBackend,
) : HueCredentialStore {
    public constructor(service: String = defaultService()) : this(service, SecItemKeychainBackend)

    private val mutex = Mutex()

    /** Every readable entry; items under [service] that are not ours or no longer decode are left out. */
    override suspend fun list(): List<StoredBridge> = mutex.withLock {
        backend.accounts(service).mapNotNull { account ->
            try {
                backend.read(service, account)?.let { decode(account, it) }
            } catch (e: HueCredentialStoreException) {
                if (e.reason != Reason.Corrupted) throw e
                null
            }
        }
    }

    override suspend fun load(bridgeId: String): StoredBridge? = mutex.withLock {
        backend.read(service, bridgeId)?.let { decode(bridgeId, it) }
    }

    override suspend fun save(bridge: StoredBridge) {
        val data = StoreJson.encodeToString(StoredEntry.serializer(), StoredEntry.of(bridge)).encodeToByteArray()
        mutex.withLock { backend.write(service, bridge.bridgeId, data) }
    }

    override suspend fun delete(bridgeId: String) {
        mutex.withLock { backend.delete(service, bridgeId) }
    }

    private fun decode(account: String, data: ByteArray): StoredBridge {
        val entry = try {
            StoreJson.decodeFromString(StoredEntry.serializer(), data.decodeToString())
        } catch (e: SerializationException) {
            throw HueCredentialStoreException(Reason.Corrupted, cause = e)
        } catch (e: IllegalArgumentException) {
            throw HueCredentialStoreException(Reason.Corrupted, cause = e)
        }
        if (entry.bridgeId != account) throw HueCredentialStoreException(Reason.Corrupted)
        return entry.toStoredBridge()
    }
}

/**
 * `<bundle id>.openhue-kmp`, or `io.openhue.kmp` for tools without a bundle id: a service of its own, apart from
 * the app's other keychain items.
 */
public fun defaultService(): String =
    NSBundle.mainBundle.bundleIdentifier?.let { "$it.openhue-kmp" } ?: "io.openhue.kmp"

/**
 * The keychain operations [KeychainCredentialStore] needs, so its logic can be tested without a keychain. Each
 * operation throws [HueCredentialStoreException] on failure.
 */
internal interface KeychainBackend {
    /** Every account stored under [service]. */
    fun accounts(service: String): List<String>

    /** The data stored for [account], or `null` when there is no such item. */
    fun read(service: String, account: String): ByteArray?

    /** Adds the item, or updates it when it exists. */
    fun write(service: String, account: String, data: ByteArray)

    /** Removes the item; a missing item is not an error. */
    fun delete(service: String, account: String)
}
