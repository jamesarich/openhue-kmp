@file:OptIn(InternalAPI::class, ExperimentalAtomicApi::class, ExperimentalUuidApi::class)

package io.openhue.kmp.testing

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.ResponseAdapterAttributeKey
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.http.headers
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.writeStringUtf8
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.HueClient
import io.openhue.kmp.discovery.DiscoveredBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.concurrent.atomics.update
import kotlin.coroutines.CoroutineContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val RESOURCE_PATH = "/clip/v2/resource"
private const val EVENTSTREAM_PATH = "/eventstream/clip/v2"
private const val PAIR_PATH = "/api"
private const val CONFIG_PATH = "/api/0/config"
private const val AUTH_PATH = "/auth/v1"
private const val FAKE_APP_KEY = "fake-app-key"
private const val ENTERTAINMENT_CONFIGURATION = "entertainment_configuration"

/**
 * An in-memory Hue bridge for tests, the counterpart of openhue-go's `NewTestHome()`. Resources are CLIP v2 JSON
 * objects with `id` and `type`, seeded from [seed] (recorded fixtures work as they are) or added with [put].
 *
 * `GET /clip/v2/resource[/{rtype}[/{id}]]` reads the store, `PUT` deep-merges its body into the stored resource,
 * `POST` creates one with a fresh UUID and `DELETE` removes it; an unknown id answers 404 with a bridge-style error.
 * `/eventstream/clip/v2` streams whatever [emit] sends, so [io.openhue.kmp.events.events] works against it.
 *
 * Like a real bridge it pairs at `POST /api` (error 101 until [pressLinkButton], then fresh keys), answers the
 * unauthenticated `GET /api/0/config`, and answers 403 `unauthorized user` to a CLIP v2 request whose app key it did
 * not issue or has revoked ([revokeKeys]). [client] uses a key the bridge accepts from the start. `GET /auth/v1`
 * answers each key's application id in the `hue-application-id` header.
 *
 * An `entertainment_configuration` PUT with `action: start` makes the area `active` with the caller's application id
 * as `active_streamer`, unless it is active already, which leaves the owner alone as on a real bridge. `action: stop`
 * makes it `inactive`. Both emit an `update` event to open streams. No DTLS server runs.
 */
public class FakeHueBridge(seed: List<JsonObject> = emptyList()) {
    private val store = AtomicReference<Map<String, JsonObject>>(emptyMap())
    private val subscribers = MutableStateFlow(0)
    private val events = MutableSharedFlow<String>()
    private val nextEventId = AtomicInt(1)
    private val validKeys = AtomicReference(setOf(FAKE_APP_KEY))
    private val linkButtonPressed = AtomicReference(false)
    private val pairings = AtomicInt(0)
    private val applicationIds = AtomicReference(mapOf(FAKE_APP_KEY to "5f0c9a4e-2d7b-4c1a-9e3f-6b8a7d2c1e00"))

    /** The Entertainment API client key that goes with [client]'s app key: 32 hex digits, as a bridge issues. */
    public val clientKey: String = "00112233445566778899aabbccddeeff"

    /** The application id of [client]'s app key, as `GET /auth/v1` reports it. */
    public val applicationId: String = applicationIds.load().getValue(FAKE_APP_KEY)

    /** The bridge's id, lowercase; its certificate and `/api/0/config` report it in uppercase. */
    public val bridgeId: String = "0017880000abcdef"

    /** The address the bridge is reachable at. Every request reaches it, whatever the host. */
    public val host: String = "192.0.2.10"

    /** This bridge as discovery would report it. */
    public val discovered: DiscoveredBridge = DiscoveredBridge(bridgeId, host, 443, DiscoveredBridge.Source.MDNS)

    /** Lets every later `POST /api` succeed, as pressing the physical link button does. */
    public fun pressLinkButton() {
        linkButtonPressed.store(true)
    }

    /** Revokes every app key, so CLIP v2 requests answer 403 until a new pairing. */
    public fun revokeKeys() {
        validKeys.store(emptySet())
    }

    init {
        seed.forEach(::put)
    }

    /** Every request the bridge received, in order. Read it once the calls under test have returned. */
    public val requests: List<HttpRequestData>
        field = mutableListOf()

    /** The engine behind [client], for building an `HttpClient` or [HueClient] of your own. */
    public val engine: HttpClientEngine = Engine()

    /** A new client for this bridge; closing it leaves the bridge and its [engine] running. */
    public fun client(): HueClient =
        HueClient(BridgeAddress(host, bridgeId = bridgeId), FAKE_APP_KEY, engine)

    /**
     * Ends the stream on entertainment configuration [id] as the bridge does when another app stops it or no frame
     * arrives in time: the area turns `inactive` and open streams get the `update` event.
     */
    public suspend fun endStream(id: String) {
        setStreaming(id, null)?.let { publish(it) }
    }

    /** The stored resource with [id] as JSON, including fields the generated models drop; `null` when absent. */
    public fun resource(id: String): JsonObject? = store.load()[id]

    /** Adds [resource], or replaces the stored resource with the same `id`. */
    public fun put(resource: JsonObject) {
        val id = requireNotNull(resource.string("id")) { "resource has no string id: $resource" }
        requireNotNull(resource.string("type")) { "resource $id has no string type" }
        store.update { it + (id to resource) }
    }

    /**
     * Sends [batch] (one event batch: `id`, `type`, `creationtime`, `data`) to every open event stream, framed as the
     * bridge does: an SSE event whose `data:` is a JSON array. Suspends until at least one stream is open.
     */
    public suspend fun emit(batch: JsonObject) {
        subscribers.first { it > 0 }
        events.emit("id: ${nextEventId.fetchAndIncrement()}:0\ndata: ${JsonArray(listOf(batch))}\n\n")
    }

    private suspend fun publish(resource: JsonObject) {
        if (subscribers.value == 0) return
        val batch = JsonObject(
            mapOf(
                "id" to JsonPrimitive(Uuid.random().toString()),
                "type" to JsonPrimitive("update"),
                "creationtime" to JsonPrimitive("2026-01-01T00:00:00Z"),
                "data" to JsonArray(listOf(resource)),
            ),
        )
        events.emit("id: ${nextEventId.fetchAndIncrement()}:0\ndata: ${JsonArray(listOf(batch))}\n\n")
    }

    /** Sets area [id] streaming for [owner], or not streaming when `null`; returns the change as an event body. */
    private fun setStreaming(id: String, owner: String?): JsonObject? {
        var change: JsonObject? = null
        store.update { current ->
            val area = current[id]?.takeIf { it.string("type") == ENTERTAINMENT_CONFIGURATION } ?: return@update current
            val updated = if (owner == null) {
                JsonObject(area - "active_streamer" + ("status" to JsonPrimitive("inactive")))
            } else {
                val streamer = JsonObject(mapOf("rid" to JsonPrimitive(owner), "rtype" to JsonPrimitive("auth_v1")))
                JsonObject(area + ("status" to JsonPrimitive("active")) + ("active_streamer" to streamer))
            }
            change = JsonObject(
                mapOf("id" to JsonPrimitive(id), "type" to JsonPrimitive(ENTERTAINMENT_CONFIGURATION)) +
                    updated.filterKeys { it == "status" || it == "active_streamer" },
            )
            current + (id to updated)
        }
        return change
    }

    private fun route(method: HttpMethod, path: String, body: String, appKey: String?): Reply {
        val authorized = appKey != null && appKey in validKeys.load()
        return when {
            path == PAIR_PATH && method == HttpMethod.Post -> pairing().reply()
            path == CONFIG_PATH && method == HttpMethod.Get -> Reply(HttpStatusCode.OK, config())
            path == AUTH_PATH && method == HttpMethod.Get && authorized ->
                Reply(HttpStatusCode.OK, "", mapOf("hue-application-id" to applicationId(checkNotNull(appKey))))

            path == AUTH_PATH && method == HttpMethod.Get -> unauthorized().reply()
            path != RESOURCE_PATH && !path.startsWith("$RESOURCE_PATH/") -> notFound().reply()
            !authorized -> unauthorized().reply()
            else -> handle(method, path, body, checkNotNull(appKey))
        }
    }

    private fun applicationId(appKey: String): String =
        applicationIds.load()[appKey] ?: Uuid.random().toString()
            .also { id -> applicationIds.update { it + (appKey to id) } }

    private fun entertainmentAction(id: String, patch: JsonObject, appKey: String): Reply {
        val action = (patch["action"] as? JsonPrimitive)?.content
        val rest = JsonObject(patch - "action")
        if (rest.isNotEmpty()) store.update { current ->
            current[id]?.let { current + (id to it.deepMerge(rest)) } ?: current
        }
        val event = when (action) {
            "start" -> if (store.load()[id]?.string("status") == "active") null else setStreaming(
                id,
                applicationId(appKey)
            )

            "stop" -> setStreaming(id, null)
            else -> null
        }
        val (status, body) = written(id, ENTERTAINMENT_CONFIGURATION)
        return Reply(status, body, event = event)
    }

    private fun handle(method: HttpMethod, path: String, body: String, appKey: String): Reply {
        val segments = path.removePrefix(RESOURCE_PATH).split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
        val rtype = segments.getOrNull(0)
        val id = segments.getOrNull(1)
        if (segments.size > 2) return notFound().reply()
        val resources = store.load()
        return when {
            rtype == null && method == HttpMethod.Get -> ok(resources.values).reply()
            rtype == null -> methodNotAllowed().reply()
            id == null -> when (method) {
                HttpMethod.Get -> ok(resources.values.filter { it.string("type") == rtype }).reply()
                HttpMethod.Post -> {
                    val newId = Uuid.random().toString()
                    put(JsonObject(parse(body) + mapOf("id" to JsonPrimitive(newId), "type" to JsonPrimitive(rtype))))
                    written(newId, rtype).reply()
                }

                else -> methodNotAllowed().reply()
            }

            resources[id]?.string("type") != rtype -> notFound().reply()
            else -> when (method) {
                HttpMethod.Get -> ok(listOfNotNull(resources[id])).reply()
                HttpMethod.Put if rtype == ENTERTAINMENT_CONFIGURATION ->
                    entertainmentAction(id, JsonObject(parse(body) - "id" - "type"), appKey)

                HttpMethod.Put -> {
                    val patch = JsonObject(parse(body) - "id" - "type")
                    store.update { current -> current[id]?.let { current + (id to it.deepMerge(patch)) } ?: current }
                    written(id, rtype).reply()
                }

                HttpMethod.Delete -> {
                    store.update { it - id }
                    written(id, rtype).reply()
                }

                else -> methodNotAllowed().reply()
            }
        }
    }

    private fun pairing(): Pair<HttpStatusCode, String> {
        if (!linkButtonPressed.load()) {
            return HttpStatusCode.OK to
                """[{"error":{"type":101,"address":"","description":"link button not pressed"}}]"""
        }
        val n = pairings.fetchAndIncrement() + 1
        val appKey = "fake-paired-app-key-$n"
        validKeys.update { it + appKey }
        // 32 hex digits like a real client key, numbered so tests can predict it.
        val clientKey = n.toString(16).padStart(32, '0')
        return HttpStatusCode.OK to """[{"success":{"username":"$appKey","clientkey":"$clientKey"}}]"""
    }

    private fun config(): String = """{"name":"Fake Bridge","bridgeid":"${bridgeId.uppercase()}","modelid":"BSB002"}"""

    private inner class Engine : HttpClientEngineBase("fake-hue-bridge") {
        // One request at a time, so the store and the request log see a single writer.
        override val config: HttpClientEngineConfig =
            HttpClientEngineConfig().apply { dispatcher = Dispatchers.Default.limitedParallelism(1) }

        override val supportedCapabilities: Set<HttpClientEngineCapability<*>> =
            setOf(SSECapability, HttpTimeoutCapability)

        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val context = callContext()
            requests += data
            val path = data.url.encodedPath
            val appKey = data.headers["hue-application-key"]
            // A revoked or missing key gets the same 403 from the eventstream as from any other path.
            val authorized = appKey != null && appKey in validKeys.load()
            val eventstream = path == EVENTSTREAM_PATH && data.method == HttpMethod.Get
            if (eventstream && authorized) return stream(data, context)
            val reply = if (eventstream) {
                unauthorized().reply()
            } else {
                route(data.method, path, data.body.toByteArray().decodeToString(), appKey)
            }
            reply.event?.let { publish(it) }
            return respond(
                data,
                reply.status,
                ContentType.Application.Json,
                ByteReadChannel(reply.body),
                context,
                reply.headers
            )
        }

        private fun stream(data: HttpRequestData, context: CoroutineContext): HttpResponseData {
            val body = ByteChannel()
            CoroutineScope(context).launch {
                body.writeStringUtf8(": hi\n\n")
                body.flush()
                events
                    .onSubscription { subscribers.update { n -> n + 1 } }
                    .onCompletion { subscribers.update { n -> n - 1 } }
                    .collect { event ->
                        body.writeStringUtf8(event)
                        body.flush()
                    }
            }
            return respond(data, HttpStatusCode.OK, ContentType.Text.EventStream, body, context)
        }

        private fun respond(
            data: HttpRequestData,
            status: HttpStatusCode,
            contentType: ContentType,
            body: ByteReadChannel,
            context: CoroutineContext,
            extraHeaders: Map<String, String> = emptyMap(),
        ): HttpResponseData {
            val headers = headers {
                append(HttpHeaders.ContentType, contentType.toString())
                extraHeaders.forEach { (name, value) -> append(name, value) }
            }
            // The SSE plugin turns the body into a session through this adapter; MockEngine has no equivalent.
            val adapted = data.attributes.getOrNull(ResponseAdapterAttributeKey)
                ?.adapt(data, status, headers, body, data.body, context)
                ?: body
            return HttpResponseData(status, GMTDate(), headers, HttpProtocolVersion.HTTP_1_1, adapted, context)
        }
    }
}

private class Reply(
    val status: HttpStatusCode,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
    val event: JsonObject? = null,
)

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.deepMerge(patch: JsonObject): JsonObject = JsonObject(
    this + patch.mapValues { (key, value) ->
        val current = this[key]
        if (current is JsonObject && value is JsonObject) current.deepMerge(value) else value
    },
)

private fun parse(body: String): JsonObject =
    if (body.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(body).jsonObject

private fun envelope(data: Collection<JsonObject>, errors: List<String> = emptyList()): String = JsonObject(
    mapOf(
        "errors" to JsonArray(errors.map { JsonObject(mapOf("description" to JsonPrimitive(it))) }),
        "data" to JsonArray(data.toList()),
    ),
).toString()

private fun ok(data: Collection<JsonObject>) = HttpStatusCode.OK to envelope(data)

private fun Pair<HttpStatusCode, String>.reply() = Reply(first, second)

private fun written(id: String, rtype: String) =
    ok(listOf(JsonObject(mapOf("rid" to JsonPrimitive(id), "rtype" to JsonPrimitive(rtype)))))

private fun notFound() = HttpStatusCode.NotFound to envelope(emptyList(), listOf("Not Found"))

private fun unauthorized() = HttpStatusCode.Forbidden to envelope(emptyList(), listOf("unauthorized user"))

private fun methodNotAllowed() = HttpStatusCode.MethodNotAllowed to envelope(emptyList(), listOf("Method Not Allowed"))
