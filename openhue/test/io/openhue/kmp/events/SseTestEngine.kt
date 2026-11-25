@file:OptIn(InternalAPI::class)

package io.openhue.kmp.events

import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.ResponseAdapterAttributeKey
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlin.time.Duration

/**
 * A scripted engine for SSE tests: `MockEngine` does not declare `SSECapability`, so the SSE plugin rejects it.
 * Each request takes the next [Step]; run it on the test dispatcher so pauses use virtual time.
 */
internal class SseTestEngine(
    dispatcher: CoroutineDispatcher,
    steps: List<Step>,
    private val now: () -> Long,
) : HttpClientEngineBase("sse-test") {
    sealed interface Step

    /** A 200 `text/event-stream` response that plays [parts] and then closes, like a dropped connection. */
    class Stream(val parts: List<Part>) : Step

    /** A connection attempt that fails with an IO error after [after]. */
    class Unreachable(val after: Duration) : Step

    /** A complete non-SSE response. */
    class Status(val code: Int, val body: String) : Step

    sealed interface Part

    class Text(val text: String) : Part

    class Pause(val duration: Duration) : Part

    override val config: HttpClientEngineConfig = HttpClientEngineConfig().apply { this.dispatcher = dispatcher }

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> = setOf(SSECapability, HttpTimeoutCapability)

    private val pending = ArrayDeque(steps)

    val requests: List<HttpRequestData>
        field = mutableListOf()

    /** When each request arrived, in [now]'s units (virtual milliseconds under `runTest`). */
    val requestTimes: List<Long>
        field = mutableListOf()

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val context = callContext()
        requests += data
        requestTimes += now()
        return when (val step = pending.removeFirstOrNull() ?: awaitCancellation()) {
            is Unreachable -> {
                delay(step.after)
                throw IOException("bridge unreachable")
            }

            is Status -> respond(
                data,
                HttpStatusCode.fromValue(step.code),
                ContentType.Application.Json,
                ByteReadChannel(step.body),
                context
            )

            is Stream -> {
                val body = ByteChannel()
                CoroutineScope(context).launch {
                    for (part in step.parts) {
                        when (part) {
                            is Text -> {
                                body.writeStringUtf8(part.text)
                                body.flush()
                            }

                            is Pause -> delay(part.duration)
                        }
                    }
                    body.flushAndClose()
                }
                respond(data, HttpStatusCode.OK, ContentType.Text.EventStream, body, context)
            }
        }
    }

    private fun respond(
        data: HttpRequestData,
        status: HttpStatusCode,
        contentType: ContentType,
        body: ByteReadChannel,
        context: kotlin.coroutines.CoroutineContext,
    ): HttpResponseData {
        val headers = headersOf(HttpHeaders.ContentType, contentType.toString())
        val adapted = data.attributes.getOrNull(ResponseAdapterAttributeKey)
            ?.adapt(data, status, headers, body, data.body, context)
            ?: body
        return HttpResponseData(status, GMTDate(), headers, HttpProtocolVersion.HTTP_1_1, adapted, context)
    }
}

/** One SSE event as the bridge frames it: `id: <unix ts>:0` and a `data:` line holding a JSON array of batches. */
internal fun sseEvent(id: String, data: String): SseTestEngine.Text = SseTestEngine.Text("id: $id\ndata: $data\n\n")

/** The comment the bridge sends right after connecting. */
internal val bridgeHello: SseTestEngine.Text = SseTestEngine.Text(": hi\n\n")
