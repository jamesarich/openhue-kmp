package io.openhue.kmp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A bridge the app has paired with: where it was last reached and the credentials it issued. [bridgeId] is lowercase.
 * [toString] never prints the keys.
 */
public data class StoredBridge(
    public val bridgeId: String,
    public val host: String,
    public val port: Int,
    public val credentials: AppCredentials,
) {
    /** The address to reach this bridge at, pinned to its id. */
    public fun address(): BridgeAddress = BridgeAddress(host, port, bridgeId)
}

/**
 * Where an app keeps the credentials of the bridges it has paired with. Callers pass lowercase bridge ids.
 *
 * Failures are [HueCredentialStoreException]; a store never falls back to weaker storage on its own. The secure
 * platform stores live in the `openhue-kmp-credentials` artifact. `openhue-kmp-testing` has a contract check for
 * custom implementations.
 */
public interface HueCredentialStore {
    /** Every stored bridge. */
    public suspend fun list(): List<StoredBridge>

    /** The bridge stored under [bridgeId], or `null`. */
    public suspend fun load(bridgeId: String): StoredBridge?

    /** Stores [bridge], replacing any entry with the same id. */
    public suspend fun save(bridge: StoredBridge)

    /** Removes the entry for [bridgeId]; removing a missing entry is not an error. */
    public suspend fun delete(bridgeId: String)
}

/** A store that lives only as long as the process, for tests and short-lived tools. */
public class InMemoryCredentialStore : HueCredentialStore {
    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, StoredBridge>()

    override suspend fun list(): List<StoredBridge> = mutex.withLock { entries.values.toList() }

    override suspend fun load(bridgeId: String): StoredBridge? = mutex.withLock { entries[bridgeId] }

    override suspend fun save(bridge: StoredBridge) {
        mutex.withLock { entries[bridge.bridgeId] = bridge }
    }

    override suspend fun delete(bridgeId: String) {
        mutex.withLock { entries.remove(bridgeId) }
    }
}

/** The form every store sees bridge ids in: lowercase, as discovery reports them. */
internal fun normalizeBridgeId(bridgeId: String): String = bridgeId.trim().lowercase()
