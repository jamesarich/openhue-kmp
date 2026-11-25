package io.openhue.kmp.mcp

import io.openhue.kmp.HueClient
import io.openhue.kmp.model.DeviceGet
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.SceneGet

/** A room, a zone or the whole home, with the grouped light that controls its lights together. */
internal data class GroupRef(val kind: String, val id: String, val name: String, val groupedLightId: String?) {
    /** The grouped light, which a room or zone without lights may not have yet. */
    fun requireGroupedLight(): String =
        groupedLightId ?: throw IllegalArgumentException("$name has no lights to control yet")
}

/**
 * Finds things by id or by name. A name matches when it equals the thing's name ignoring case; two matches are
 * refused with both listed, so a tool never acts on a guess.
 */
internal class Targets(private val client: HueClient) {
    suspend fun light(ref: String): LightGet = pick("light", ref, client.lights.list(), { it.id }) { it.metadata?.name }

    suspend fun device(ref: String): DeviceGet {
        val devices = client.devices.list()
        devices.firstOrNull { it.id == ref }?.let { return it }
        // A light's name is its device's name, so either works; a light id resolves to the device that owns it.
        val light = client.lights.list().firstOrNull { it.id == ref }
        light?.owner?.rid?.let { owner -> devices.firstOrNull { it.id == owner } }?.let { return it }
        return pick("device", ref, devices, { it.id }) { it.metadata?.name }
    }

    suspend fun group(ref: String): GroupRef {
        val groups = client.rooms.list().map { it.toRef("room") } + client.zones.list().map { it.toRef("zone") }
        groups.firstOrNull { it.id == ref || it.groupedLightId == ref }?.let { return it }
        return pick("room or zone", ref, groups, { it.id }) { it.name }
    }

    suspend fun roomOrZone(ref: String): RoomGet {
        val group = group(ref)
        return if (group.kind == "room") client.rooms.get(group.id) else client.zones.get(group.id)
    }

    suspend fun scene(ref: String, groupRef: String?): SceneGet {
        val groupId = groupRef?.let { group(it).id }
        val scenes = client.scenes.list().filter { groupId == null || it.group?.rid == groupId }
        return pick("scene", ref, scenes, { it.id }) { it.metadata?.name }
    }

    /** The light ids a room (children are devices) or zone (children are lights) holds. */
    suspend fun lightIds(group: RoomGet): List<String> {
        val children = group.children.orEmpty()
        val devices = children.filter { it.rtype.value == "device" }.map { it.rid }.toSet()
        val owned = if (devices.isEmpty()) {
            emptyList()
        } else {
            client.devices.list().filter { it.id in devices }
                .flatMap { d -> d.services.orEmpty().filter { it.rtype.value == "light" }.map { it.rid } }
        }
        return children.filter { it.rtype.value == "light" }.map { it.rid } + owned
    }

    private fun RoomGet.toRef(kind: String): GroupRef {
        val grouped = services.orEmpty().firstOrNull { it.rtype.value == "grouped_light" }?.rid
        return GroupRef(kind, id, metadata?.name.orEmpty(), grouped)
    }
}

private fun <T> pick(kind: String, ref: String, items: List<T>, id: (T) -> String, name: (T) -> String?): T {
    items.firstOrNull { id(it) == ref }?.let { return it }
    val matches = items.filter { name(it).equals(ref, ignoreCase = true) }
    return when (matches.size) {
        1 -> matches.single()
        0 -> throw IllegalArgumentException(
            "no $kind has the id or name \"$ref\"; known: ${items.mapNotNull(name).sorted().joinToString()}",
        )

        else -> throw IllegalArgumentException(
            "\"$ref\" names ${matches.size} ${kind}s (${matches.joinToString { id(it) }}): pass an id instead",
        )
    }
}
