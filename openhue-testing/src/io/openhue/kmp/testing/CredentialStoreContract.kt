package io.openhue.kmp.testing

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.HueCredentialStore
import io.openhue.kmp.StoredBridge

/**
 * Checks that [store] behaves as [HueCredentialStore] promises: it starts empty, round-trips entries (including a
 * missing client key), overwrites by id, lists everything, deletes, and treats deleting a missing entry as a no-op.
 * Throws [AssertionError] on the first violation. [store] must be empty and writable; the check leaves it empty.
 */
public suspend fun verifyCredentialStoreContract(store: HueCredentialStore) {
    val first = StoredBridge(
        "0017880000abcdef",
        "192.0.2.10",
        443,
        AppCredentials("contract-app-key-1", "contract-client-key-1")
    )
    val second = StoredBridge("0017880000fedcba", "192.0.2.11", 8443, AppCredentials("contract-app-key-2", null))

    expect(store.list().isEmpty()) { "a new store must be empty" }
    expect(store.load(first.bridgeId) == null) { "load of a missing id must return null" }

    store.save(first)
    expect(store.load(first.bridgeId) == first) { "load must return what save stored" }

    store.save(second)
    expect(store.load(second.bridgeId) == second) { "a missing client key must round-trip as null" }
    expect(store.list().toSet() == setOf(first, second)) { "list must return every stored bridge" }

    val moved = first.copy(host = "192.0.2.20", credentials = AppCredentials("contract-app-key-3", null))
    store.save(moved)
    expect(store.load(first.bridgeId) == moved) { "save must replace the entry with the same id" }
    expect(store.list().size == 2) { "replacing an entry must not add one" }

    store.delete(first.bridgeId)
    expect(store.load(first.bridgeId) == null) { "delete must remove the entry" }
    store.delete(first.bridgeId)
    store.delete(second.bridgeId)
    expect(store.list().isEmpty()) { "the store must be empty after deleting everything" }
}

private inline fun expect(condition: Boolean, message: () -> String) {
    if (!condition) throw AssertionError("credential store contract: ${message()}")
}
