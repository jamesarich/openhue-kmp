package io.openhue.kmp.syncbox

/** Every failure of the Sync Box client. Cancellation is never wrapped. */
public sealed class SyncBoxException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The box answered with a non-2xx [status]. Its error body, when it has one, gives [code] and [message]. While a
 * registration waits for the button, the box answers 400.
 */
public class SyncBoxApiException(
    public val status: Int,
    public val code: Int?,
    public val apiMessage: String?,
) : SyncBoxException("Sync Box returned HTTP $status" + apiMessage?.let { ": $it" }.orEmpty())

/** The request never got an answer: no route, a refused connection, a timeout or a dropped connection. */
public class SyncBoxTransportException(cause: Throwable) :
    SyncBoxException("Sync Box unreachable: ${cause.message}", cause)

/**
 * The box presented a certificate other than the one pinned for it, or none. [pinned] and [presented] are SHA-256
 * fingerprints as lowercase hex; [pinned] is `null` for a client that had not pinned one yet.
 */
public class SyncBoxTrustException(
    public val pinned: String?,
    public val presented: String?,
    cause: Throwable? = null,
) : SyncBoxException("Sync Box certificate does not match the pinned fingerprint", cause)

/** The box answered 2xx with something that is not the JSON this client reads. */
public class SyncBoxProtocolException(cause: Throwable) : SyncBoxException("Unreadable Sync Box response", cause)
