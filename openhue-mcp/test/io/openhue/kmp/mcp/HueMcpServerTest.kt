@file:OptIn(ExperimentalMcpApi::class)

package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.Method
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequest
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ResourceUpdatedNotification
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HueMcpServerTest {
    private val home = McpHarness()

    // Catches a tool going missing, or a tool advertised as read-only or idempotent when it is not: clients rely on
    // the hints to decide when to ask before acting.
    @Test
    fun toolsAreListedWithAnnotations() = realTimeTest {
        val tools = home.connect().listTools().tools.associateBy { it.name }

        assertEquals(
            setOf(
                "list_lights", "get_light", "set_light", "set_group", "set_all_lights",
                "list_scenes", "list_smart_scenes", "activate_scene", "set_smart_scene", "create_scene", "update_scene",
                "delete_scene",
                "list_rooms", "list_zones", "create_room", "create_zone", "update_group", "delete_group",
                "get_bridge", "list_devices", "identify_device", "rename_device", "delete_device", "search_new_devices",
                "list_sensors", "set_sensor", "list_automations", "set_automation_enabled", "list_entertainment_areas",
                "stop_entertainment",
                "list_resources", "get_resource", "update_resource", "create_resource", "delete_resource",
            ),
            tools.keys,
        )
        val readOnly = tools.filterKeys { it.startsWith("list_") || it.startsWith("get_") }
        assertTrue(readOnly.values.all { it.annotations?.readOnlyHint == true })
        assertTrue((tools - readOnly.keys).values.all { it.annotations?.readOnlyHint == false })
        // Deltas, alerts and signals do more each call.
        assertEquals(false, tools.getValue("set_light").annotations?.idempotentHint)
        assertEquals(true, tools.getValue("rename_device").annotations?.idempotentHint)
    }

    // Catches the event bridge dying on a change: re-registering a resource throws in this SDK, which once took the
    // server down on the first light event. A second event and a later tool call prove it survives.
    @Test
    fun lightEventsNotifySessionsAndKeepTheServerUp() = realTimeTest {
        val server = hueMcpServer(home.fake.client())
        val transports = ChannelTransport.createLinkedPair()
        val _ = server.createSession(transports.serverTransport)
        val updates = Channel<String>(Channel.UNLIMITED)
        val client = Client(Implementation(name = "test", version = "0"))
        client.setNotificationHandler<ResourceUpdatedNotification>(Method.Defined.NotificationsResourcesUpdated) {
            updates.trySend(it.params.uri)
            CompletableDeferred(Unit)
        }
        client.connect(transports.clientTransport)
        val events = launch { server.publishHueEvents(home.fake.client()) }

        repeat(2) { round ->
            home.fake.emit(lightUpdate("evt-$round"))
            val uris = withTimeout(EVENT_TIMEOUT) { setOf(updates.receive(), updates.receive()) }
            assertEquals(setOf(HueResources.LIGHTS, "hue://light/light-1"), uris)
        }
        client.callTool("list_lights", emptyMap()).assertOk()
        events.cancel()
    }

    // Catches the app key leaking into anything an assistant can read.
    @Test
    fun resultsNeverContainTheAppKey() = realTimeTest {
        val client = home.connect()
        val reads = listOf(
            "list_lights" to emptyMap(), "get_light" to mapOf("light" to "light-1"), "get_bridge" to emptyMap(),
            "list_rooms" to emptyMap(), "list_zones" to emptyMap(), "list_scenes" to emptyMap(),
            "list_devices" to emptyMap(), "list_sensors" to emptyMap(), "list_automations" to emptyMap(),
            "list_entertainment_areas" to emptyMap(), "list_resources" to mapOf("type" to "bridge"),
            "get_resource" to mapOf("type" to "device", "id" to "dev-1"),
        )
        val texts = reads.map { (tool, args) ->
            client.callTool(tool, args).also { it.assertOk() }
                .let { it.text() + (it.structuredContent ?: JsonObject(emptyMap())) }
        }.joinToString()

        assertFalse("fake-app-key" in texts)
        assertTrue("Desk" in texts && "Office" in texts && "Wake up" in texts)
    }

    // Catches a string "true" passing a confirmation, or a mistyped value being silently ignored.
    @Test
    fun wrongTypedArgumentsAreRefused() = realTimeTest {
        val client = home.connect()

        client.callTool("set_light", mapOf("light" to "light-1", "on" to "yes")).assertRefused("boolean")
        client.callTool("set_light", mapOf("light" to "light-1", "brightness" to 140.0)).assertRefused()
        client.callTool("delete_scene", mapOf("scene" to "Focus", "confirm" to "true")).assertRefused()
        assertTrue(home.writes().isEmpty())
    }

    // Catches a bridge error crashing the session instead of coming back as a tool error.
    @Test
    fun bridgeErrorIsToolError() = realTimeTest {
        home.connect().callTool("get_resource", mapOf("type" to "light", "id" to "missing"))
            .assertRefused("HueApiException")
    }

    // Catches the lights resource serving stale or empty state.
    @Test
    fun lightsResourceServesCurrentState() = realTimeTest {
        val client = home.connect()
        client.callTool("set_light", mapOf("light" to "Desk", "on" to true)).assertOk()

        val contents =
            client.readResource(ReadResourceRequest(ReadResourceRequestParams(uri = HueResources.LIGHTS))).contents
        val text = (contents.single() as TextResourceContents).text
        assertTrue(""""name":"Desk","on":true""" in text, text)
    }
}

private const val EVENT_TIMEOUT = 5_000L

/** An `update` batch for light-1, as the bridge sends one when its color changes (spec: EventStream). */
private fun lightUpdate(id: String) = Json.parseToJsonElement(
    """{"id":"$id","type":"update","creationtime":"2026-11-24T00:00:00Z",""" +
        """"data":[{"id":"light-1","type":"light","color":{"xy":{"x":0.27,"y":0.11}}}]}""",
).jsonObject
