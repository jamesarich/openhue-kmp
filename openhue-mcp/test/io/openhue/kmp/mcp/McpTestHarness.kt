@file:OptIn(ExperimentalMcpApi::class)

package io.openhue.kmp.mcp

import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.openhue.kmp.testing.FakeHueBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A small home, with resource shapes from the CLIP v2 responses in spec/openhue.yaml: an office room (a desk light
 * in color mode, a floor lamp in white mode), a zone with a gradient strip, a room with no lights yet, two lights
 * both named "lamp", a hall sensor, an automation, an entertainment area and the bridge's discovery service.
 */
internal val SEED = listOf(
    """{"id":"light-1","type":"light","owner":{"rid":"dev-1","rtype":"device"},"metadata":{"name":"Desk"},"on":{"on":false},"dimming":{"brightness":10.0},"color":{"xy":{"x":0.3,"y":0.3}},"color_temperature":{"mirek_valid":false},"effects":{"status":"no_effect"}}""",
    """{"id":"light-2","type":"light","owner":{"rid":"dev-2","rtype":"device"},"metadata":{"name":"Floor lamp"},"on":{"on":true},"dimming":{"brightness":80.0},"color":{"xy":{"x":0.45,"y":0.41}},"color_temperature":{"mirek":366,"mirek_valid":true}}""",
    """{"id":"light-3","type":"light","owner":{"rid":"dev-3","rtype":"device"},"metadata":{"name":"Lamp"},"on":{"on":false}}""",
    """{"id":"light-4","type":"light","owner":{"rid":"dev-4","rtype":"device"},"metadata":{"name":"lamp"},"on":{"on":false}}""",
    """{"id":"room-1","type":"room","metadata":{"name":"Office","archetype":"office"},"children":[{"rid":"dev-1","rtype":"device"},{"rid":"dev-2","rtype":"device"}],"services":[{"rid":"gl-1","rtype":"grouped_light"}]}""",
    """{"id":"zone-1","type":"zone","metadata":{"name":"Upstairs","archetype":"upstairs"},"children":[{"rid":"light-2","rtype":"light"},{"rid":"light-5","rtype":"light"}],"services":[{"rid":"gl-z","rtype":"grouped_light"}]}""",
    """{"id":"light-5","type":"light","owner":{"rid":"dev-6","rtype":"device"},"metadata":{"name":"Strip"},"on":{"on":true},"dimming":{"brightness":70.0},"color":{"xy":{"x":0.4,"y":0.3}},"color_temperature":{"mirek_valid":false},"gradient":{"points":[{"color":{"xy":{"x":0.6,"y":0.3}}},{"color":{"xy":{"x":0.2,"y":0.6}}}],"mode":"interpolated_palette","points_capable":5}}""",
    """{"id":"dev-6","type":"device","metadata":{"name":"Strip"},"services":[{"rid":"light-5","rtype":"light"}]}""",
    """{"id":"room-2","type":"room","metadata":{"name":"Empty","archetype":"storage"},"children":[]}""",
    """{"id":"dev-1","type":"device","metadata":{"name":"Desk","archetype":"desk_lamp"},"product_data":{"product_name":"Hue go"},"services":[{"rid":"light-1","rtype":"light"},{"rid":"zc-1","rtype":"zigbee_connectivity"}]}""",
    """{"id":"dev-2","type":"device","metadata":{"name":"Floor lamp"},"services":[{"rid":"light-2","rtype":"light"}]}""",
    """{"id":"dev-3","type":"device","metadata":{"name":"Lamp"},"services":[{"rid":"light-3","rtype":"light"}]}""",
    """{"id":"dev-4","type":"device","metadata":{"name":"lamp"},"services":[{"rid":"light-4","rtype":"light"}]}""",
    """{"id":"dev-5","type":"device","metadata":{"name":"Hall sensor"},"services":[{"rid":"motion-1","rtype":"motion"},{"rid":"ll-1","rtype":"light_level"},{"rid":"dp-1","rtype":"device_power"}]}""",
    """{"id":"gl-1","type":"grouped_light","on":{"on":true},"dimming":{"brightness":45.0}}""",
    """{"id":"gl-z","type":"grouped_light","on":{"on":true}}""",
    """{"id":"home-1","type":"bridge_home","services":[{"rid":"gl-all","rtype":"grouped_light"}]}""",
    """{"id":"gl-all","type":"grouped_light","on":{"on":false}}""",
    """{"id":"scene-1","type":"scene","metadata":{"name":"Focus"},"group":{"rid":"room-1","rtype":"room"},"actions":[{"target":{"rid":"light-1","rtype":"light"},"action":{"on":{"on":true},"effects_v2":{"action":{"effect":"candle"}}}}]}""",
    """{"id":"bridge-1","type":"bridge","bridge_id":"0017880000abcdef"}""",
    """{"id":"motion-1","type":"motion","owner":{"rid":"dev-5","rtype":"device"},"enabled":true,"motion":{"motion":false},"sensitivity":{"sensitivity":2,"sensitivity_max":4}}""",
    """{"id":"ll-1","type":"light_level","owner":{"rid":"dev-5","rtype":"device"},"enabled":true,"light":{"light_level":30001}}""",
    """{"id":"dp-1","type":"device_power","owner":{"rid":"dev-5","rtype":"device"},"power_state":{"battery_level":80,"battery_state":"normal"}}""",
    """{"id":"zc-1","type":"zigbee_connectivity","owner":{"rid":"dev-1","rtype":"device"},"status":"connected"}""",
    """{"id":"bi-1","type":"behavior_instance","script_id":"bs-1","enabled":true,"metadata":{"name":"Wake up"}}""",
    """{"id":"bs-1","type":"behavior_script","metadata":{"name":"Natural light"}}""",
    """{"id":"ec-1","type":"entertainment_configuration","metadata":{"name":"TV"},"status":"active","configuration_type":"screen"}""",
    """{"id":"zdd-1","type":"zigbee_device_discovery"}""",
    """{"id":"ss-1","type":"smart_scene","metadata":{"name":"Natural day"},"group":{"rid":"room-1","rtype":"room"},"state":"inactive"}""",
).map { Json.parseToJsonElement(it).jsonObject }

internal class McpHarness(options: HueMcpOptions = HueMcpOptions()) {
    val fake = FakeHueBridge(SEED)
    private val server = hueMcpServer(fake.client(), options = options)

    suspend fun connect(): Client {
        val transports = ChannelTransport.createLinkedPair()
        val _ = server.createSession(transports.serverTransport)
        return Client(Implementation(name = "test", version = "0")).also { it.connect(transports.clientTransport) }
    }

    /** Writes the bridge received: every request but reads. */
    fun writes(): List<HttpRequestData> = fake.requests.filter { it.method != HttpMethod.Get }
}

internal fun CallToolResult.text(): String = content.filterIsInstance<TextContent>().joinToString { it.text }

internal fun CallToolResult.assertOk() = assertFalse(isError == true, text())

internal fun CallToolResult.assertRefused(containing: String? = null) {
    assertEquals(true, isError, "expected a refusal, got ${text()}")
    if (containing != null) assertTrue(containing in text(), text())
}

internal suspend fun HttpRequestData.json(): JsonElement = Json.parseToJsonElement(body.toByteArray().decodeToString())

/** Compares JSON ignoring key order, so tests pin what the bridge receives and not how a serializer orders it. */
internal suspend fun assertBody(expected: String, request: HttpRequestData) =
    assertEquals(
        Json.parseToJsonElement(expected),
        request.json(),
        "${request.method.value} ${request.url.encodedPath}"
    )

// The MCP transport and the fake bridge run on real threads, so these tests run on real time.
internal fun realTimeTest(body: suspend CoroutineScope.() -> Unit) =
    runTest { withContext(Dispatchers.Default) { body() } }
