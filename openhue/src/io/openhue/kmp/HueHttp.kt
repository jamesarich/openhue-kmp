package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.openhue.kmp.model.ResourceIdentifier
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer

/**
 * Sends CLIP v2 requests and unwraps the `{errors, data}` envelope. It throws [HueApiException] only for a non-2xx
 * status or for `errors` with no `data`, so a write the bridge applied with warnings still returns. Every other
 * failure leaves as the [HueException] that [hueFailure] maps it to, judged against [pinned].
 */
internal class HueHttp(
    val client: HttpClient,
    val pinned: PinnedBridgeId? = null,
    val log: HueLog = HueLog.Disabled,
) {
    suspend fun <T> list(path: String, item: KSerializer<T>): List<T> = exchange(HttpMethod.Get, path, item, null).data

    suspend fun <T> single(path: String, item: KSerializer<T>): T {
        val reply = exchange(HttpMethod.Get, path, item, null)
        return reply.data.firstOrNull() ?: throw HueApiException(reply.status, reply.errors, log::redact)
    }

    suspend fun <B> write(method: HttpMethod, path: String, body: B?, bodySerializer: KSerializer<B>?): HueWriteResult {
        val text = if (body != null && bodySerializer != null) HueJson.encodeToString(bodySerializer, body) else null
        val reply = exchange(method, path, serializer<ResourceIdentifier>(), text)
        return HueWriteResult(data = reply.data, warnings = reply.errors)
    }

    /** `GET [path]` and the value of the response header [name]; a missing header is [HueProtocolException]. */
    suspend fun header(path: String, name: String): String =
        mapFailures(pinned, { log.failure(HttpMethod.Get, path, it) }) {
            val response = client.request {
                method = HttpMethod.Get
                url(path)
                expectSuccess = false
            }
            val text = response.bodyAsText()
            log.exchange(HttpMethod.Get, path, response, null, text)
            if (!response.status.isSuccess()) throw HueApiException(response.status.value, emptyList(), log::redact)
            response.headers[name] ?: throw HueProtocolException(null)
        }

    private class Reply<T>(val status: Int, val errors: List<HueError>, val data: List<T>)

    private suspend fun <T> exchange(method: HttpMethod, path: String, item: KSerializer<T>, body: String?): Reply<T> =
        mapFailures(pinned, { log.failure(method, path, it) }) {
            val response = client.request {
                this.method = method
                url(path)
                expectSuccess = false
                body?.let { setBody(TextContent(it, ContentType.Application.Json)) }
            }
            val status = response.status.value
            val text = response.bodyAsText()
            log.exchange(method, path, response, body, text)
            if (!response.status.isSuccess()) {
                val errors = try {
                    HueJson.decodeFromString(HueResponse.serializer(JsonElement.serializer()), text).errors
                } catch (_: SerializationException) {
                    emptyList()
                }
                throw HueApiException(status, errors, log::redact)
            }
            val envelope = HueJson.decodeFromString(HueResponse.serializer(item), text)
            if (envelope.errors.isNotEmpty() && envelope.data.isEmpty()) {
                throw HueApiException(status, envelope.errors, log::redact)
            }
            Reply(status, envelope.errors, envelope.data)
        }
}

/**
 * A resource id as one URL path segment. An empty id is refused: it would turn `get`, `update` or `delete` of one
 * resource into a request for the whole collection.
 */
internal fun String.encodePathId(): String {
    require(isNotEmpty()) { "A resource id must not be empty." }
    return encodeURLPathPart()
}
