package io.openhue.kmp

import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Every failure the library raises. Catch this one type to handle them all; new subclasses may be added, so a `when`
 * over them needs an `else` branch. Messages never contain keys, bridge ids or hosts: ids live in typed fields.
 */
@Suppress("AbstractClassCanBeConcreteClass") // Abstract so that only the library's subclasses exist.
public abstract class HueException internal constructor(message: String?, cause: Throwable?) :
    Exception(message, cause)

/** The bridge answered with a non-2xx [status], or with [errors] and no `data`. */
public class HueApiException internal constructor(
    public val status: Int,
    public val errors: List<HueError>,
    redact: (String) -> String,
) : HueException(redact(describe(status, errors)), null) {
    internal constructor(status: Int, errors: List<HueError>) : this(status, errors, { it })

    /** Whether the bridge rejected the application key (`401` or `403`). */
    public val isUnauthorized: Boolean get() = status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN

    /** Whether the requested resource was not found (`404`). */
    public val isNotFound: Boolean get() = status == HTTP_NOT_FOUND

    /** Whether the bridge rate-limited the request (`429`). */
    public val isRateLimited: Boolean get() = status == HTTP_TOO_MANY_REQUESTS

    private companion object {
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429

        fun describe(status: Int, errors: List<HueError>): String =
            if (errors.isEmpty()) "HTTP $status" else "HTTP $status: ${errors.joinToString("; ") { it.description }}"
    }
}

/** The link button was not pressed before [pair]'s timeout ran out. */
public class LinkButtonNotPressedException internal constructor() :
    HueException("the bridge's link button was not pressed before the pairing timeout", null)

/**
 * The library's TLS trust check rejected the bridge: its chain does not lead to a Hue root CA, or its certificate CN
 * is not [expectedBridgeId]. [presentedBridgeId] is the CN it served, `null` when there was none to read.
 * [expectedBridgeId] is `null` when the client had not pinned an id yet.
 */
public class BridgeTrustException internal constructor(
    public val expectedBridgeId: String?,
    public val presentedBridgeId: String?,
    cause: Throwable?,
) : HueException("the bridge's TLS certificate was rejected", cause)

/** The connection to the bridge failed: unreachable, refused, reset or timed out. */
public class HueTransportException internal constructor(cause: Throwable?) :
    HueException("the connection to the bridge failed", cause)

/** The bridge answered with something the library cannot decode. */
public class HueProtocolException internal constructor(cause: Throwable?) :
    HueException("the bridge's response could not be decoded", cause)

/** Discovery found no bridge that the selector accepted. */
public class BridgeNotFoundException internal constructor() : HueException("no bridge was found", null)

/**
 * A credential store failed. Its constructor is public so that custom stores can throw it.
 * [osStatus] is the platform's error code when there is one (an `OSStatus` from the Apple keychain).
 */
public class HueCredentialStoreException(
    public val reason: Reason,
    public val osStatus: Int? = null,
    cause: Throwable? = null,
) : HueException("credential store failed: $reason${osStatus?.let { " (status $it)" }.orEmpty()}", cause) {
    /** Why a credential store failed. */
    public enum class Reason {
        /** Reading or writing the backing storage failed. */
        IO,

        /** A stored entry exists but cannot be read back. */
        Corrupted,

        /** The store refused the operation, for example a read-only store or unsafe file permissions. */
        Denied,

        /** The platform's secure storage is not available. */
        Unavailable,
    }
}

/**
 * An Entertainment API stream could not start or ended before its owner stopped it. Its constructor is public so that
 * the streaming module, which cannot subclass [HueException], can throw it.
 */
public class HueStreamException(
    public val reason: Reason,
    cause: Throwable? = null,
) : HueException("entertainment stream failed: $reason", cause) {
    /** Why a stream failed. */
    public enum class Reason {
        /** The credentials have no client key: pair again, since [pair] asks the bridge for one. */
        NoClientKey,

        /** Another app is streaming to the entertainment configuration. */
        Busy,

        /** The DTLS handshake did not complete: wrong client key, wrong identity, or no answer from the bridge. */
        HandshakeFailed,

        /** The bridge ended the stream: another app stopped it, or no frame arrived in time. */
        Ended,
    }
}

/**
 * The [HueException] for [error], judged along its cause chain. An IO failure is [BridgeTrustException] only when
 * [pinned] recorded a rejection for it, which is consumed, and [HueTransportException] otherwise. A decoding failure is
 * [HueProtocolException]. Cancellations, library exceptions and anything else come back unchanged.
 */
internal fun hueFailure(error: Throwable, pinned: PinnedBridgeId?): Throwable {
    if (error is HueException || error is CancellationException) return error
    val chain = generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH)
    return when {
        chain.any { it is IOException } -> pinned?.takeRejection()
            ?.let { BridgeTrustException(it.expectedBridgeId, it.presentedBridgeId, error) }
            ?: HueTransportException(error)

        chain.any { it is SerializationException } -> HueProtocolException(error)
        else -> error
    }
}

/** Runs [block] and rethrows its failure as [hueFailure] maps it, after handing the mapped error to [onFailure]. */
@Suppress("TooGenericExceptionCaught") // Every failure leaves the library as a HueException; cancellations pass.
internal inline fun <T> mapFailures(pinned: PinnedBridgeId?, onFailure: (Throwable) -> Unit, block: () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val failure = hueFailure(e, pinned)
        onFailure(failure)
        throw failure
    }

private const val MAX_CAUSE_DEPTH = 16
