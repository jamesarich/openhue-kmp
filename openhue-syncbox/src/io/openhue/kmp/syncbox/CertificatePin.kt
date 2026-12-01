@file:OptIn(ExperimentalAtomicApi::class)

package io.openhue.kmp.syncbox

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Trust on first use for a box's self-signed certificate. With no [initial] fingerprint, the first certificate seen
 * is pinned; every later one must match. A refusal is kept for [SyncBoxClient] to turn into a
 * [SyncBoxTrustException], because the platform only reports a failed handshake.
 */
internal class CertificatePin(initial: String?) {
    private val pinned = AtomicReference(initial?.lowercase())
    private val rejection = AtomicReference<Rejection?>(null)

    val fingerprint: String? get() = pinned.load()

    class Rejection(val pinned: String?, val presented: String?)

    /** Whether a leaf with [sha256Hex] (`null` when the server sent none) may be trusted. */
    fun accept(sha256Hex: String?): Boolean {
        val presented = sha256Hex?.lowercase()
        if (presented != null && (pinned.compareAndSet(null, presented) || pinned.load() == presented)) return true
        rejection.store(Rejection(pinned.load(), presented))
        return false
    }

    /** The last refusal, once. */
    fun takeRejection(): Rejection? = rejection.exchange(null)
}
