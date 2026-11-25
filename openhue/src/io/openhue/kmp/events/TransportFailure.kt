package io.openhue.kmp.events

import kotlinx.io.IOException

/**
 * Whether the stream should reconnect after [cause]: an IO error that is not a TLS trust rejection. Handshake and
 * pin failures are IO errors on every engine, and retrying them would loop forever against the wrong bridge.
 */
internal fun isRetryableTransportFailure(cause: Throwable?): Boolean =
    cause is IOException && generateSequence<Throwable>(cause) { it.cause }.none(::isTlsRejection)

/** Whether [error] is the platform's report of a failed TLS handshake or a rejected server certificate. */
internal expect fun isTlsRejection(error: Throwable): Boolean
