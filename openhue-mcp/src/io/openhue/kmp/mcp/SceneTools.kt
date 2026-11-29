package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.model.ActionActionColorTemperature
import io.openhue.kmp.model.ActionActionEffects
import io.openhue.kmp.model.ActionActionPost
import io.openhue.kmp.model.ActionPost
import io.openhue.kmp.model.Color
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.Gradient
import io.openhue.kmp.model.GradientPoints
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.ResourceIdentifier
import io.openhue.kmp.model.ResourceIdentifierRtype
import io.openhue.kmp.model.SceneGet
import io.openhue.kmp.model.SceneMetadata
import io.openhue.kmp.model.ScenePost
import io.openhue.kmp.model.ScenePut
import io.openhue.kmp.model.SceneRecall
import io.openhue.kmp.model.SceneRecallAction
import io.openhue.kmp.model.SmartSceneOptionalRecall
import io.openhue.kmp.model.SmartSceneOptionalRecallAction
import io.openhue.kmp.model.SmartScenePut
import io.openhue.kmp.model.SupportedEffects
import kotlinx.serialization.json.JsonObject

private val RECALL_ACTIONS = listOf("active", "dynamic_palette", "static")
private const val MAX_SCENE_NAME = 32
private const val MAX_PERCENT = 100.0

internal fun registerSceneTools(server: Server, client: HueClient, targets: Targets) {
    registerSceneReads(server, client)
    registerSceneRecall(server, client, targets)
    registerSceneEdits(server, client, targets)
}

private fun registerSceneReads(server: Server, client: HueClient) {
    server.tool("list_scenes", "List scenes with their room or zone and whether each is active.", READ_ONLY) { _ ->
        listResult("scenes", client.scenes.list().map { it.summary() })
    }
    server.tool(
        "list_smart_scenes",
        "List smart scenes (scenes that follow a daily timetable) and their state.",
        READ_ONLY
    ) { _ ->
        listResult("smart_scenes", client.smartScenes.list().map { it.summary() })
    }
}

private fun registerSceneRecall(server: Server, client: HueClient, targets: Targets) {
    val sceneRef = mapOf(
        "scene" to stringProp("The scene's id or name."),
        "group" to stringProp("The scene's room or zone, to tell apart scenes that share a name."),
    )
    server.tool(
        "activate_scene",
        "Activate a scene. dynamic_palette cycles through the scene's palette; static holds it still.",
        ACTION,
        properties = sceneRef + mapOf(
            "action" to enumProp("How to recall it (default active).", RECALL_ACTIONS),
            "transition_ms" to intProp("How long the change takes, in milliseconds.", 0),
            "brightness" to numberProp("Override the scene's brightness, in percent.", 0.0, MAX_PERCENT),
        ),
        required = listOf("scene"),
    ) { args ->
        val scene = targets.scene(args.string("scene"), args.optString("group"))
        val recall = SceneRecall(
            action = SceneRecallAction(args.optEnum("action", RECALL_ACTIONS) ?: "active"),
            duration = args.optInt("transition_ms", 0..Int.MAX_VALUE),
            dimming = args.optDouble("brightness", 0.0..100.0)?.let { Dimming(brightness = it) },
        )
        written(client.scenes.update(scene.id, ScenePut(recall = recall)))
    }
    server.tool(
        "set_smart_scene",
        "Activate or deactivate a smart scene.",
        ACTION,
        properties = mapOf(
            "smart_scene" to stringProp("The smart scene's id or name."),
            "action" to enumProp("activate or deactivate", listOf("activate", "deactivate")),
        ),
        required = listOf("smart_scene", "action"),
    ) { args ->
        val ref = args.string("smart_scene")
        val scenes = client.smartScenes.list()
        val scene = scenes.firstOrNull { it.id == ref }
            ?: scenes.singleOrNull { it.metadata?.name.equals(ref, ignoreCase = true) }
            ?: return@tool error("no single smart scene has the id or name \"$ref\"")
        val action = SmartSceneOptionalRecallAction(
            args.optEnum("action", listOf("activate", "deactivate"))
                ?: throw IllegalArgumentException("action is required"),
        )
        written(client.smartScenes.update(scene.id, SmartScenePut(recall = SmartSceneOptionalRecall(action = action))))
    }
}

private val perLight = objectProp(
    "One light's state in the scene.",
    mapOf("light" to stringProp("The light's id or name.")) + stateProperties(StateTarget.SCENE),
    listOf("light"),
)

private fun registerSceneEdits(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "create_scene",
        "Create a scene for a room or zone. capture: true records how its lights look now; otherwise the state " +
            "fields apply to every light, and lights sets single lights. Lights left out keep their current look.",
        CREATE,
        properties = mapOf(
            "name" to stringProp("The scene's name, up to $MAX_SCENE_NAME characters."),
            "group" to stringProp("The room or zone's id or name."),
            "capture" to boolProp("true to record each light's current state."),
            "lights" to arrayProp("Per-light states, overriding the rest.", perLight),
            "speed" to numberProp("Palette speed, 0 to 1.", 0.0, 1.0),
        ) + stateProperties(StateTarget.SCENE),
        required = listOf("name", "group"),
    ) { args ->
        val name = sceneName(args.string("name"))
        val ref = targets.group(args.string("group"))
        val actions = sceneActions(client, targets, targets.lightIds(targets.roomOrZone(ref.id)), args)
        written(
            client.scenes.create(
                ScenePost(
                    actions = actions,
                    metadata = SceneMetadata(name = name),
                    group = ResourceIdentifier(rid = ref.id, rtype = ResourceIdentifierRtype(ref.kind)),
                    speed = args.optDouble("speed", 0.0..1.0),
                ),
            ),
        )
    }
    registerSceneUpdate(server, client, targets)
}

private fun registerSceneUpdate(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "update_scene",
        "Rename a scene, change its palette speed or auto-dynamic flag, re-record it from how its lights look now " +
            "(capture: true), or change its lights.",
        SETTING,
        properties = mapOf(
            "scene" to stringProp("The scene's id or name."),
            "group" to stringProp("The scene's room or zone, to tell apart scenes that share a name."),
            "name" to stringProp("A new name, up to $MAX_SCENE_NAME characters."),
            "speed" to numberProp("Palette speed, 0 to 1.", 0.0, 1.0),
            "auto_dynamic" to boolProp("Start the palette cycling whenever the scene is recalled."),
            "capture" to boolProp("true to re-record every light from its current state."),
            "lights" to arrayProp("Per-light states to change.", perLight),
        ),
        required = listOf("scene"),
    ) { args ->
        val scene = targets.scene(args.string("scene"), args.optString("group"))
        val group = scene.group ?: return@tool error("the scene has no room or zone")
        val lightIds =
            targets.lightIds(targets.roomOrZone(group.rid))
        val changesLights = args.optBoolean("capture") == true || "lights" in args
        val put = ScenePut(
            metadata = args.optString("name")?.let { SceneMetadata(name = sceneName(it)) },
            speed = args.optDouble("speed", 0.0..1.0),
            autoDynamic = args.optBoolean("auto_dynamic"),
            actions = if (changesLights) sceneActions(client, targets, lightIds, args, keep = scene) else null,
        )
        if (put == ScenePut()) return@tool error("give name, speed, auto_dynamic, capture or lights to change")
        written(client.scenes.update(scene.id, put))
    }
    server.tool(
        "delete_scene",
        "Delete a scene. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(
            "scene" to stringProp("The scene's id or name."),
            "group" to stringProp("The scene's room or zone, to tell apart scenes that share a name."),
            confirmProp("the scene is deleted for everyone."),
        ),
        required = listOf("scene", "confirm"),
    ) { args ->
        args.requireConfirm("delete_scene deletes the scene for everyone")
        written(client.scenes.delete(targets.scene(args.string("scene"), args.optString("group")).id))
    }
}

private fun sceneName(name: String): String {
    require(name.length <= MAX_SCENE_NAME) { "a scene name is at most $MAX_SCENE_NAME characters" }
    return name
}

/**
 * The actions for a scene over [lightIds]: captured, uniform or per light, in that order of precedence (later wins).
 * With [keep], lights nothing sets keep the scene's existing action.
 */
private suspend fun sceneActions(
    client: HueClient,
    targets: Targets,
    lightIds: List<String>,
    args: JsonObject,
    keep: SceneGet? = null,
): List<ActionPost> {
    require(lightIds.isNotEmpty()) { "the room or zone has no lights" }
    val actions = linkedMapOf<String, ActionActionPost>()
    keep?.actions.orEmpty().forEach { existing ->
        val action = existing.action ?: return@forEach
        actions[existing.target?.rid ?: return@forEach] = ActionActionPost(
            on = action.on,
            dimming = action.dimming,
            color = action.color,
            colorTemperature = action.colorTemperature?.mirek?.let { ActionActionColorTemperature(mirek = it) },
            gradient = action.gradient,
            effects = action.effects?.effect?.let { ActionActionEffects(effect = it) },
            effectsV2 = action.effectsV2,
        )
    }
    if (args.optBoolean("capture") == true) {
        client.lights.list().filter { it.id in lightIds }.forEach { actions[it.id] = it.captured() }
    }
    // `speed` at the top level is the palette speed, a scene field rather than a light state.
    val uniform = LightState.of(JsonObject(args - "speed"), StateTarget.SCENE)
    if (!uniform.isEmpty) lightIds.forEach { actions[it] = uniform.toSceneAction() }
    args.optArray("lights").orEmpty().forEachIndexed { i, item ->
        val entry = item as? JsonObject ?: throw IllegalArgumentException("lights[$i] must be an object")
        val light = targets.light(entry.string("light"))
        require(light.id in lightIds) { "lights[$i]: ${light.metadata?.name} is not in the scene's room or zone" }
        val state = LightState.of(entry, StateTarget.SCENE)
        require(!state.isEmpty) { "lights[$i] sets nothing" }
        actions[light.id] = state.toSceneAction()
    }
    require(actions.isNotEmpty()) { "give capture: true, state fields or lights: a scene needs at least one light" }
    return actions.map { (id, action) ->
        ActionPost(
            target = ResourceIdentifier(id, ResourceIdentifierRtype("light")),
            action = action
        )
    }
}

/** A light's current look as a scene action: its color or its color temperature, never both. */
private fun LightGet.captured(): ActionActionPost {
    val inWhiteMode = colorTemperature?.mirekValid == true
    // A gradient strip showing several colors is recorded as its gradient; its color.xy is only an average.
    val hasGradient = !inWhiteMode && !gradient?.points.isNullOrEmpty()
    return ActionActionPost(
        on = on,
        dimming = dimming?.brightness?.let { Dimming(brightness = it) },
        color = if (inWhiteMode || hasGradient) null else color?.xy?.let { Color(xy = it) },
        colorTemperature = colorTemperature?.mirek?.takeIf { inWhiteMode }
            ?.let { ActionActionColorTemperature(mirek = it) },
        gradient = gradient?.takeIf { hasGradient }?.let { g ->
            Gradient(points = g.points?.map { GradientPoints(color = it.color) }, mode = g.mode)
        },
        effects = effects?.status?.takeIf { it != SupportedEffects.NoEffect }?.let { ActionActionEffects(effect = it) },
    )
}
