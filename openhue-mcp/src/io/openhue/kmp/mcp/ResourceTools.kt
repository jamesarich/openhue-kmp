package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueJson
import io.openhue.kmp.model.HueResource
import kotlinx.serialization.json.JsonObject

/**
 * Resource types whose writes can reset, re-key or move the bridge or its network (Matter and HomeKit resets, Zigbee
 * channel changes, firmware installs): [HueMcpOptions.allowAdministration] must be set to write them.
 */
internal val ADMINISTRATION_TYPES = setOf(
    "bridge", "device_software_update", "homekit", "matter", "matter_fabric", "wifi_connectivity",
    "zgp_connectivity", "zigbee_connectivity",
)

private val typeProp = { ops: Set<String> -> "type" to enumProp("The resource type.", ops.sorted()) }

private val idProp = "id" to stringProp("The resource's id.")

internal fun registerResourceTools(server: Server, client: HueClient, options: HueMcpOptions) {
    val types = client.resourceTypes
    server.tool(
        "list_resources",
        "List every resource of a type, as the bridge reports it. For anything the other tools do not cover.",
        READ_ONLY,
        properties = mapOf(typeProp(types.all)),
        required = listOf("type"),
    ) { args ->
        listResult("resources", types.list(args.string("type")).map(::encode))
    }
    server.tool(
        "get_resource",
        "Get one resource as the bridge reports it.",
        READ_ONLY,
        properties = mapOf(typeProp(types.all), idProp),
        required = listOf("type", "id"),
    ) { args ->
        result(encode(types.get(args.string("type"), args.string("id"))))
    }
    registerResourceWrites(server, client, options)
}

private fun registerResourceWrites(server: Server, client: HueClient, options: HueMcpOptions) {
    val types = client.resourceTypes
    server.tool(
        "update_resource",
        "Change any resource with a PUT body in the CLIP v2 field names (get_resource shows them). Fields the spec " +
            "does not define are refused. Prefer the specific tools; this can change anything. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(
            typeProp(types.updatable),
            idProp,
            "body" to objectProp("The fields to change, e.g. {\"on\": {\"on\": true}}.", emptyMap(), emptyList()),
            confirmProp("this writes directly to the bridge."),
        ),
        required = listOf("type", "id", "body", "confirm"),
    ) { args ->
        args.requireConfirm("update_resource writes directly to the bridge")
        val type = args.string("type")
        checkAdministration(type, options)
        val body = args.optObject("body") ?: throw IllegalArgumentException("body is required")
        written(types.update(type, args.string("id"), body))
    }
    server.tool(
        "create_resource",
        "Create a resource with a POST body in the CLIP v2 field names, e.g. a smart scene. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(
            typeProp(types.creatable),
            "body" to objectProp("The new resource's fields.", emptyMap(), emptyList()),
            confirmProp("this writes directly to the bridge."),
        ),
        required = listOf("type", "body", "confirm"),
    ) { args ->
        args.requireConfirm("create_resource writes directly to the bridge")
        val body = args.optObject("body") ?: throw IllegalArgumentException("body is required")
        written(types.create(args.string("type"), body))
    }
    server.tool(
        "delete_resource",
        "Delete a resource. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(typeProp(types.deletable), idProp, confirmProp("the resource is deleted.")),
        required = listOf("type", "id", "confirm"),
    ) { args ->
        args.requireConfirm("delete_resource deletes the resource")
        written(types.delete(args.string("type"), args.string("id")))
    }
}

private fun checkAdministration(type: String, options: HueMcpOptions) {
    require(type !in ADMINISTRATION_TYPES || options.allowAdministration) {
        "writing $type can reset or disconnect the bridge or its devices; the server must be started with " +
            "administration allowed"
    }
}

private fun encode(resource: HueResource): JsonObject =
    HueJson.encodeToJsonElement(HueResource.serializer(), resource) as JsonObject
