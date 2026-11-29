@file:MustUseReturnValues

package io.openhue.kmp.events

import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.sse.ClientSSESession
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.plugins.sse.serverSentEventsSession
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.sse.ServerSentEvent
import io.openhue.kmp.BridgeTrustException
import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueError
import io.openhue.kmp.HueException
import io.openhue.kmp.HueHttp
import io.openhue.kmp.HueJson
import io.openhue.kmp.HueLogLevel
import io.openhue.kmp.HueProtocolException
import io.openhue.kmp.HueResponse
import io.openhue.kmp.HueTransportException
import io.openhue.kmp.PinnedBridgeId
import io.openhue.kmp.hueFailure
import io.openhue.kmp.model.EventType
import io.openhue.kmp.model.HueResource
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val EVENTSTREAM_PATH = "/eventstream/clip/v2"
private val INITIAL_BACKOFF = 1.seconds
private val MAX_BACKOFF = 30.seconds

/**
 * Streams the bridge's events. A dropped connection is resumed with `If-None-Match` set to the last event id, with
 * backoff from 1 s up to 30 s. [HueEvent.ResyncNeeded] comes first on reconnect when nothing can be resumed (no event
 * id arrived yet) or when no session has delivered an event for longer than [resyncAfter], counted from the first
 * failed read. Any HTTP error status (such as 403 for a revoked app key) ends the flow with [HueApiException], a TLS
 * trust rejection ends it with [BridgeTrustException], a transport failure that retrying cannot fix ends it with
 * [HueTransportException], and an event that does not decode ends it with [HueProtocolException]. The stream's
 * request has no request or socket timeout, whatever the client's configuration says.
 */
public fun HueClient.events(
    resyncAfter: Duration = 2.minutes,
    clock: TimeSource = TimeSource.Monotonic,
): Flow<HueEvent> = eventFlow(http, resyncAfter, clock)

internal fun eventFlow(http: HueHttp, resyncAfter: Duration, clock: TimeSource): Flow<HueEvent> = flow {
    var lastId: String? = null
    var lostAt: TimeMark? = null
    var backoff = INITIAL_BACKOFF
    while (true) {
        val session = connect(http, lastId)
        if (session == null) {
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
            continue
        }
        http.log.log(HueLogLevel.INFO) { "event stream connected" }
        var delivered = false
        val since = lostAt
        try {
            // Inside the try: a collector that stops at the resync must still close the session.
            if (since != null && (lastId == null || since.elapsedNow() > resyncAfter)) {
                emit(HueEvent.ResyncNeeded)
                lostAt = null
            }
            readUntilDropped(session, http.pinned) { event ->
                lostAt = null
                if (event.data != null || event.id != null) {
                    delivered = true
                    backoff = INITIAL_BACKOFF
                }
                event.data?.let { data -> decodeOrThrow(data).forEach { emit(it) } }
                event.id?.let { lastId = it }
            }
        } finally {
            session.cancel()
        }
        http.log.log(HueLogLevel.INFO) { "event stream dropped" }
        // The gap runs from the first drop until a session delivers again, however often it reconnects in between.
        if (lostAt == null) lostAt = clock.markNow()
        delay(backoff)
        // A bridge that accepts the stream and closes it before any event backs off like one that refuses it.
        if (!delivered) backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
    }
}

/** Opens the stream, or returns `null` after a transport failure worth retrying. */
@Suppress("SwallowedException") // An error status is fully described by HueApiException's status and errors.
private suspend fun connect(http: HueHttp, lastId: String?): ClientSSESession? = try {
    http.client.serverSentEventsSession(EVENTSTREAM_PATH) {
        timeout {
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
        lastId?.let { header(HttpHeaders.IfNoneMatch, it) }
    }
} catch (e: SSEClientException) {
    val response = e.response
    if (response != null && response.status.isRetryableStatus()) {
        http.log.log(HueLogLevel.INFO) { "event stream refused with ${response.status.value}, retrying" }
        return null
    }
    if (response != null && response.status != HttpStatusCode.OK) {
        throw HueApiException(response.status.value, errorsOf(response), http.log::redact)
    }
    retryOrThrow(e, http.pinned)
    null
}

private const val FIRST_SERVER_ERROR_STATUS = 500

/** A bridge restarting or shedding load answers 429 or 5xx: that ends the connection, not the flow. */
private fun HttpStatusCode.isRetryableStatus(): Boolean =
    value == HttpStatusCode.TooManyRequests.value || value >= FIRST_SERVER_ERROR_STATUS

/** Returns when [e] is a transport failure worth retrying, and throws the [HueException] it maps to otherwise. */
private fun retryOrThrow(e: SSEClientException, pinned: PinnedBridgeId?) {
    val failure = hueFailure(e, pinned) as? HueException ?: HueProtocolException(e)
    if (failure !is HueTransportException || !isRetryableTransportFailure(e.cause)) throw failure
}

private fun decodeOrThrow(data: String): List<HueEvent.Batch> = try {
    decodeEventData(data)
} catch (e: SerializationException) {
    throw HueProtocolException(e)
}

/**
 * Hands each event to [onEvent] until the connection ends. Ktor reports a dropped connection as the end of
 * `incoming`; reading it through a channel keeps exceptions from [onEvent] apart from those of the stream.
 */
private suspend fun FlowCollector<HueEvent>.readUntilDropped(
    session: ClientSSESession,
    pinned: PinnedBridgeId?,
    onEvent: suspend FlowCollector<HueEvent>.(ServerSentEvent) -> Unit,
) {
    try {
        coroutineScope {
            for (event in session.incoming.produceIn(this)) onEvent(event)
        }
    } catch (e: SSEClientException) {
        retryOrThrow(e, pinned)
    }
}

private suspend fun errorsOf(response: HttpResponse): List<HueError> = try {
    HueJson.decodeFromString(HueResponse.serializer(JsonElement.serializer()), response.bodyAsText()).errors
} catch (_: SerializationException) {
    emptyList()
} catch (_: IOException) {
    emptyList()
}

/** Decodes one `data:` payload, a JSON array of event batches. */
internal fun decodeEventData(data: String): List<HueEvent.Batch> =
    HueJson.decodeFromString(ListSerializer(EventBatch.serializer()), data).map {
        HueEvent.Batch(id = it.id, type = it.type, creationTime = it.creationTime, resources = it.data)
    }

@Serializable
private class EventBatch(
    val id: String,
    val type: EventType,
    @SerialName("creationtime") val creationTime: String,
    val data: List<HueResource>,
)
