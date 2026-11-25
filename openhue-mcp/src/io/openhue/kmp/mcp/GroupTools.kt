package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.model.GroupedLightGet
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.ResourceIdentifier
import io.openhue.kmp.model.ResourceIdentifierRtype
import io.openhue.kmp.model.RoomArchetype
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.RoomMetadata
import io.openhue.kmp.model.RoomPut
import kotlinx.serialization.json.JsonObject

// RoomArchetype in spec/openhue.yaml.
private val ARCHETYPES = listOf(
    "living_room", "kitchen", "dining", "bedroom", "kids_bedroom", "bathroom", "nursery", "recreation", "office",
    "gym", "hallway", "toilet", "front_door", "garage", "terrace", "garden", "driveway", "carport", "home",
    "downstairs", "upstairs", "top_floor", "attic", "guest_room", "staircase", "lounge", "man_cave", "computer",
    "studio", "music", "tv", "reading", "closet", "storage", "laundry_room", "balcony", "porch", "barbecue", "pool",
    "other",
)

internal fun registerGroupTools(server: Server, client: HueClient, targets: Targets) {
    registerGroupReads(server, client, targets)
    registerGroupEdits(server, client, targets)
}

private fun registerGroupReads(server: Server, client: HueClient, targets: Targets) {
    suspend fun summaries(groups: List<RoomGet>): List<JsonObject> {
        val grouped = client.groupedLights.list().associateBy { it.id }
        return groups.map { group -> group.summary(targets.lightIds(group), group.groupedLight(grouped)) }
    }
    server.tool("list_rooms", "List rooms with their lights and whether they are on.", READ_ONLY) { _ ->
        listResult("rooms", summaries(client.rooms.list()))
    }
    server.tool(
        "list_zones",
        "List zones (groups of lights that can span rooms) with their lights and whether they are on.",
        READ_ONLY,
    ) { _ ->
        listResult("zones", summaries(client.zones.list()))
    }
}

private fun RoomGet.groupedLight(grouped: Map<String, GroupedLightGet>): GroupedLightGet? =
    services.orEmpty().firstOrNull { it.rtype.value == "grouped_light" }?.let { grouped[it.rid] }

private val archetype = "archetype" to enumProp("What kind of space it is (default other).", ARCHETYPES)

private fun registerGroupEdits(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "create_room",
        "Create a room. A light belongs to at most one room: the bridge refuses a light already in another room.",
        CREATE,
        properties = mapOf(
            "name" to stringProp("The room's name."),
            archetype,
            "lights" to arrayProp("Lights (ids or names) to put in it.", stringProp("A light's id or name.")),
        ),
        required = listOf("name"),
    ) { args ->
        val devices = args.optStrings("lights").orEmpty().map { deviceOf(targets.light(it).owner, it) }.distinct()
        written(client.rooms.create(RoomPut(children = devices.map(::device), metadata = metadata(args))))
    }
    server.tool(
        "create_zone",
        "Create a zone: a group of lights that can span rooms. A light can be in several zones.",
        CREATE,
        properties = mapOf(
            "name" to stringProp("The zone's name."),
            archetype,
            "lights" to arrayProp("Lights (ids or names) to put in it.", stringProp("A light's id or name."), 1),
        ),
        required = listOf("name", "lights"),
    ) { args ->
        val lights = args.optStrings("lights").orEmpty().map { targets.light(it).id }.distinct()
        require(lights.isNotEmpty()) { "a zone needs at least one light" }
        written(client.zones.create(RoomPut(children = lights.map(::light), metadata = metadata(args))))
    }
    registerGroupUpdate(server, client, targets)
    registerGroupDelete(server, client, targets)
}

private fun registerGroupUpdate(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "update_group",
        "Rename a room or zone, change its kind, or add and remove lights. Lights in a room move with their device.",
        SETTING,
        properties = mapOf(
            "group" to stringProp("The room or zone's id or name."),
            "name" to stringProp("A new name."),
            archetype,
            "add_lights" to arrayProp("Lights (ids or names) to add.", stringProp("A light's id or name.")),
            "remove_lights" to arrayProp("Lights (ids or names) to remove.", stringProp("A light's id or name.")),
        ),
        required = listOf("group"),
    ) { args ->
        val ref = targets.group(args.string("group"))
        val group = targets.roomOrZone(ref.id)
        val add = args.optStrings("add_lights").orEmpty().map { targets.light(it) }
        val remove = args.optStrings("remove_lights").orEmpty().map { targets.light(it) }
        val children = if (add.isEmpty() && remove.isEmpty()) {
            null
        } else {
            // Read, modify, write: a change made elsewhere between the read and the write is overwritten.
            val current = group.children.orEmpty()
            if (ref.kind == "room") {
                val adding = add.map { deviceOf(it.owner, it.id) }
                val removing = remove.map { deviceOf(it.owner, it.id) }.toSet()
                requireMembers(remove.filter { deviceOf(it.owner, it.id) !in current.map { c -> c.rid } }, ref.name)
                (current.filterNot { it.rid in removing } + adding.map(::device)).distinctBy { it.rid }
            } else {
                val removing = remove.map { it.id }.toSet()
                requireMembers(remove.filter { it.id !in current.map { c -> c.rid } }, ref.name)
                (current.filterNot { it.rid in removing } + add.map { light(it.id) }).distinctBy { it.rid }
            }
        }
        val name = args.optString("name")
        val kind = args.optEnum("archetype", ARCHETYPES)
        val meta = if (name != null || kind != null) {
            RoomMetadata(
                name = name ?: group.metadata?.name,
                archetype = RoomArchetype(kind ?: group.metadata?.archetype?.value ?: "other")
            )
        } else {
            null
        }
        if (children == null && meta == null) return@tool error("give name, archetype, add_lights or remove_lights")
        val put = RoomPut(children = children, metadata = meta)
        written(if (ref.kind == "room") client.rooms.update(ref.id, put) else client.zones.update(ref.id, put))
    }
}

private fun registerGroupDelete(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "delete_group",
        "Delete a room or zone and the scenes that belong to it. Its lights are kept. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(
            "group" to stringProp("The room or zone's id or name."),
            confirmProp("the room or zone and its scenes are deleted."),
        ),
        required = listOf("group", "confirm"),
    ) { args ->
        args.requireConfirm("delete_group deletes the room or zone and its scenes")
        val ref = targets.group(args.string("group"))
        written(if (ref.kind == "room") client.rooms.delete(ref.id) else client.zones.delete(ref.id))
    }
}

private fun requireMembers(missing: List<LightGet>, group: String) {
    require(missing.isEmpty()) {
        "${missing.joinToString { it.metadata?.name ?: it.id }} not in $group: nothing to remove"
    }
}

private fun deviceOf(owner: ResourceIdentifier?, light: String): String =
    owner?.takeIf { it.rtype.value == "device" }?.rid ?: throw IllegalArgumentException("$light has no device")

private fun device(id: String) = ResourceIdentifier(rid = id, rtype = ResourceIdentifierRtype("device"))

private fun light(id: String) = ResourceIdentifier(rid = id, rtype = ResourceIdentifierRtype("light"))

private fun metadata(args: JsonObject) = RoomMetadata(
    name = args.string("name"),
    archetype = RoomArchetype(args.optEnum("archetype", ARCHETYPES) ?: "other"),
)
