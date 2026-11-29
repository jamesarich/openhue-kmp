package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceResult
import io.modelcontextprotocol.kotlin.sdk.types.ResourceUpdatedNotification
import io.modelcontextprotocol.kotlin.sdk.types.ResourceUpdatedNotificationParams
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueException
import io.openhue.kmp.HueJson
import io.openhue.kmp.HueWriteResult
import io.openhue.kmp.events.HueEvent
import io.openhue.kmp.events.events
import io.openhue.kmp.model.BridgeGet
import io.openhue.kmp.model.Color
import io.openhue.kmp.model.ColorTemperature
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.Effects
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.GroupedLightPut
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.On
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.SceneGet
import io.openhue.kmp.model.SceneRecall
import io.openhue.kmp.model.ScenePut
import io.openhue.kmp.model.SceneRecallAction
import io.openhue.kmp.model.SupportedEffects
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * An MCP server over [client] with full control of the home: lights, rooms, zones, scenes, smart scenes, devices,
 * sensors, automations and entertainment areas through specific tools, and every other resource type through the
 * generic `*_resource` tools. Tools take ids or names. Anything that deletes, writes raw bodies or changes every
 * light requires `confirm: true`; writes that can reset the bridge or its network need
 * [HueMcpOptions.allowAdministration]. Results never contain the app key or client key.
 *
 * Connect it to a transport with `server.createSession(transport)`, for example the SDK's `StdioServerTransport`.
 * [publishHueEvents] keeps resource subscribers up to date from the bridge's event stream.
 */
public fun hueMcpServer(
    client: HueClient,
    implementation: Implementation = Implementation(name = "openhue-kmp", version = "0.0.1-SNAPSHOT"),
    options: HueMcpOptions = HueMcpOptions(),
): Server {
    val server = Server(
        serverInfo = implementation,
        options = ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = false),
                resources = ServerCapabilities.Resources(subscribe = true, listChanged = false),
            ),
        ),
    )
    val targets = Targets(client)
    registerLightTools(server, client, targets)
    registerSceneTools(server, client, targets)
    registerGroupTools(server, client, targets)
    registerDeviceTools(server, client, targets)
    registerSensorTools(server, client)
    registerAutomationTools(server, client)
    registerResourceTools(server, client, options)
    registerResources(server, client)
    return server
}

private fun registerResources(server: Server, client: HueClient) {
    registerLights(server, client)
    registerRooms(server, client)
    registerScenes(server, client)
    server.addResourceTemplate(
        uriTemplate = HueResources.LIGHT_TEMPLATE,
        name = "light",
        mimeType = JSON
    ) { request, variables ->
        val id = variables["id"].orEmpty()
        text(request.uri, HueJson.encodeToJsonElement(LightGet.serializer(), client.lights.get(id)))
    }
}

private fun registerLights(server: Server, client: HueClient) {
    server.addResource(
        uri = HueResources.LIGHTS,
        name = "lights",
        description = "Every light's current state",
        mimeType = JSON
    ) { request ->
        text(request.uri, JsonArray(client.lights.list().map { it.summary() }))
    }
}

private fun registerRooms(server: Server, client: HueClient) {
    server.addResource(
        uri = HueResources.ROOMS,
        name = "rooms",
        description = "Rooms and their grouped lights",
        mimeType = JSON
    ) { request ->
        val targets = Targets(client)
        val grouped = client.groupedLights.list().associateBy { it.id }
        val rooms = client.rooms.list().map { room ->
            val groupedLight =
                room.services.orEmpty().firstOrNull { it.rtype.value == "grouped_light" }?.let { grouped[it.rid] }
            room.summary(targets.lightIds(room), groupedLight)
        }
        text(request.uri, JsonArray(rooms))
    }
}

private fun registerScenes(server: Server, client: HueClient) {
    server.addResource(
        uri = HueResources.SCENES,
        name = "scenes",
        description = "Scenes and their groups",
        mimeType = JSON
    ) { request ->
        text(request.uri, JsonArray(client.scenes.list().map { it.summary() }))
    }
}

/**
 * Follows [client]'s event stream until cancelled and tells resource subscribers of this server when lights, rooms or
 * scenes change. A resync announces every resource. Run it in a coroutine next to the server's session.
 */
public suspend fun Server.publishHueEvents(client: HueClient) {
    client.events().collect { event -> changedUris(event).forEach { notifyUpdated(it) } }
}

/** The resource URIs an event changes: a resync changes all of the fixed ones, since some events may be lost. */
internal fun changedUris(event: HueEvent): Set<String> = when (event) {
    HueEvent.ResyncNeeded -> setOf(HueResources.LIGHTS, HueResources.ROOMS, HueResources.SCENES)
    is HueEvent.Batch -> buildSet {
        for (resource in event.resources) {
            when (resource.type) {
                "light" -> {
                    add(HueResources.LIGHTS)
                    add(HueResources.LIGHT_TEMPLATE.replace("{id}", resource.id))
                }

                // Room summaries carry their grouped light's on and brightness.
                "grouped_light" -> {
                    add(HueResources.LIGHTS)
                    add(HueResources.ROOMS)
                }

                "room", "zone", "device" -> add(HueResources.ROOMS)
                "scene" -> add(HueResources.SCENES)
            }
        }
    }
}

// The SDK's subscribe handlers keep no list that a server can read, so every session hears every update, subscribed
// or not; one closed session must not stop the others hearing theirs. The resource list itself never changes, so
// `listChanged` is not advertised.
private suspend fun Server.notifyUpdated(uri: String) {
    val notification = ResourceUpdatedNotification(ResourceUpdatedNotificationParams(uri = uri))
    for (sessionId in sessions.keys) {
        runCatching { sendResourceUpdated(sessionId, notification) }
            .onFailure { if (it is CancellationException) throw it }
    }
}

private const val JSON = "application/json"

private fun text(uri: String, json: kotlinx.serialization.json.JsonElement) =
    ReadResourceResult(listOf(TextResourceContents(text = json.toString(), uri = uri, mimeType = JSON)))
