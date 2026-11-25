package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueJson
import io.openhue.kmp.model.LightGet
import kotlinx.serialization.json.jsonObject

internal fun registerLightTools(server: Server, client: HueClient, targets: Targets) {
    server.tool("list_lights", "List every light with its name, state and color.", READ_ONLY) { _ ->
        listResult("lights", client.lights.list().map { it.summary() })
    }
    server.tool(
        "get_light",
        "Get everything about one light: state, color gamut, supported effects, power-on behavior.",
        READ_ONLY,
        properties = mapOf("light" to stringProp("The light's id or name.")),
        required = listOf("light"),
    ) { args ->
        result(HueJson.encodeToJsonElement(LightGet.serializer(), targets.light(args.string("light"))).jsonObject)
    }
    server.tool(
        "set_light",
        "Change one light. Only the given fields change. Colors are names, hex or {x, y}; brightness is separate.",
        ACTION,
        properties = mapOf("light" to stringProp("The light's id or name.")) + stateProperties(StateTarget.LIGHT),
        required = listOf("light"),
    ) { args ->
        val state = LightState.of(args, StateTarget.LIGHT)
        if (state.isEmpty) return@tool error("give at least one state field to change")
        val light = targets.light(args.string("light"))
        val notes = offNote(state, light.on?.on, light.metadata?.name ?: light.id)
        written(client.lights.update(light.id, state.toLightPut()), notes)
    }
    server.tool(
        "set_group",
        "Change every light in a room or zone together. Only the given fields change.",
        ACTION,
        properties = mapOf("group" to stringProp("The room or zone's id or name, or its grouped light id.")) +
            stateProperties(StateTarget.GROUP),
        required = listOf("group"),
    ) { args ->
        val state = LightState.of(args, StateTarget.GROUP)
        if (state.isEmpty) return@tool error("give at least one state field to change")
        val group = targets.group(args.string("group"))
        val grouped = group.requireGroupedLight()
        val notes = offNote(state, client.groupedLights.get(grouped).on?.on, group.name)
        written(client.groupedLights.update(grouped, state.toGroupedLightPut()), notes)
    }
    server.tool(
        "set_all_lights",
        "Change every light in the home together. Requires confirm: true.",
        ACTION,
        properties = stateProperties(StateTarget.GROUP) + confirmProp("this changes every light in the home."),
        required = listOf("confirm"),
    ) { args ->
        args.requireConfirm("set_all_lights changes every light in the home")
        val state = LightState.of(args, StateTarget.GROUP)
        if (state.isEmpty) return@tool error("give at least one state field to change")
        val home = client.bridgeHomes.list().firstOrNull() ?: return@tool error("the bridge returned no home")
        val grouped = home.services?.firstOrNull { it.rtype.value == "grouped_light" }
            ?: return@tool error("the home has no grouped light")
        val notes = offNote(state, client.groupedLights.get(grouped.rid).on?.on, "every light")
        written(client.groupedLights.update(grouped.rid, state.toGroupedLightPut()), notes)
    }
}

/** A warning when [state] would be dropped because its target is off; a group counts as off when all its lights are. */
private fun offNote(state: LightState, isOn: Boolean?, name: String): List<String> =
    if (state.needsOn && isOn == false) {
        listOf(
            "$name is off, and the bridge ignores brightness, color and effects for lights that are off: " +
                "send on: true with them to apply",
        )
    } else {
        emptyList()
    }
