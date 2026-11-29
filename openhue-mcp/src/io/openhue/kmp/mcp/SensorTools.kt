package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.model.BehaviorInstancePut
import io.openhue.kmp.model.EntertainmentConfigurationAction
import io.openhue.kmp.model.EntertainmentConfigurationPut
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Sensor types whose request model takes `enabled` (spec: MotionPut, CameraMotionPut, TemperaturePut,
// LightLevelPut, ContactPut, ConvenienceAreaMotionPut, SecurityAreaMotionPut). TamperPut has no fields.
private val SENSOR_TYPES = listOf(
    "motion", "camera_motion", "temperature", "light_level", "contact", "convenience_area_motion",
    "security_area_motion",
)

internal fun registerSensorTools(server: Server, client: HueClient) {
    server.tool(
        "list_sensors",
        "List sensor readings: motion, temperature (°C), light level (lux), contact, buttons and batteries, each " +
            "with its device's name.",
        READ_ONLY,
    ) { _ ->
        val names = client.devices.list().associate { it.id to it.metadata?.name }
        result(sensorSummary(client, names))
    }
    server.tool(
        "set_sensor",
        "Turn a sensor on or off, or set a motion sensor's sensitivity. Turning one off requires confirm: true.",
        SETTING,
        properties = mapOf(
            "sensor" to stringProp("The sensor's id from list_sensors."),
            "enabled" to boolProp("false stops the sensor reporting; it also needs confirm: true."),
            confirmProp("a sensor is turned off, which can disable the automations and alarms that use it."),
            "sensitivity" to intProp("Motion sensitivity, from 0 to the sensor's sensitivity_max.", 0),
        ),
        required = listOf("sensor"),
    ) { args ->
        val id = args.string("sensor")
        val type = client.resources.list().firstOrNull { it.id == id }?.type
            ?: return@tool error("no resource has the id \"$id\"")
        require(type in SENSOR_TYPES) { "\"$id\" is a $type, not a sensor" }
        if (args.optBoolean("enabled") == false) {
            args.requireConfirm("set_sensor enabled: false stops the sensor reporting")
        }
        val body = buildJsonObject {
            args.optBoolean("enabled")?.let { put("enabled", it) }
            args.optInt("sensitivity", 0..Int.MAX_VALUE)?.let { s ->
                // Only MotionPut has sensitivity in the spec.
                require(type == "motion") { "only motion sensors have a sensitivity" }
                put("sensitivity", buildJsonObject { put("sensitivity", s) })
            }
        }
        if (body.isEmpty()) return@tool error("give enabled or sensitivity")
        written(client.resourceTypes.update(type, id, body))
    }
}

internal fun registerAutomationTools(server: Server, client: HueClient) {
    server.tool(
        "list_automations",
        "List the bridge's automations (wake-ups, timers, go-to-sleep, switch and sensor behaviors) and whether each " +
            "is enabled.",
        READ_ONLY,
    ) { _ ->
        val scripts = client.behaviorScripts.list().associate { it.id to it.metadata?.name }
        listResult("automations", client.behaviorInstances.list().map { it.summary(scripts[it.scriptId]) })
    }
    server.tool(
        "set_automation_enabled",
        "Enable or disable an automation. Automations are created in the Hue app. Disabling one requires " +
            "confirm: true.",
        SETTING,
        properties = mapOf(
            "automation" to stringProp("The automation's id or name."),
            "enabled" to boolProp("true to enable, false to disable; disabling also needs confirm: true."),
            confirmProp("an automation is disabled, so what it does (alarms, schedules) stops happening."),
        ),
        required = listOf("automation", "enabled"),
    ) { args ->
        val ref = args.string("automation")
        val all = client.behaviorInstances.list()
        val match = all.firstOrNull { it.id == ref } ?: all.filter { it.metadata?.name.equals(ref, ignoreCase = true) }
            .let { if (it.size == 1) it.single() else null }
        ?: return@tool error("no single automation has the id or name \"$ref\"")
        val enabled = args.optBoolean("enabled") ?: throw IllegalArgumentException("enabled is required")
        if (!enabled) args.requireConfirm("set_automation_enabled enabled: false stops the automation")
        written(client.behaviorInstances.update(match.id, BehaviorInstancePut(enabled = enabled)))
    }
    server.tool(
        "list_entertainment_areas",
        "List entertainment areas (for syncing lights with screens or music) and whether one is streaming.",
        READ_ONLY,
    ) { _ ->
        listResult("entertainment_areas", client.entertainmentConfigurations.list().map { it.summary() })
    }
    server.tool(
        "stop_entertainment",
        "Stop an entertainment area streaming, giving its lights back to normal control.",
        SETTING,
        properties = mapOf("area" to stringProp("The entertainment area's id or name.")),
        required = listOf("area"),
    ) { args ->
        val ref = args.string("area")
        val areas = client.entertainmentConfigurations.list()
        val area = areas.firstOrNull { it.id == ref }
            ?: areas.filter { it.metadata?.name.equals(ref, ignoreCase = true) }
                .let { if (it.size == 1) it.single() else null }
            ?: return@tool error("no single entertainment area has the id or name \"$ref\"")
        written(
            client.entertainmentConfigurations.update(
                area.id,
                EntertainmentConfigurationPut(action = EntertainmentConfigurationAction.Stop),
            ),
        )
    }
}

private suspend fun sensorSummary(client: HueClient, names: Map<String, String?>): JsonObject = buildJsonObject {
    fun device(owner: String?) = names[owner]
    put("motion", JsonArray(client.motions.list().map { it.summary(device(it.owner?.rid)) }))
    put("temperature", JsonArray(client.temperatures.list().map { it.summary(device(it.owner?.rid)) }))
    put("light_level", JsonArray(client.lightLevels.list().map { it.summary(device(it.owner?.rid)) }))
    put("contact", JsonArray(client.contacts.list().map { it.summary(device(it.owner?.rid)) }))
    put("buttons", JsonArray(client.buttons.list().map { it.summary(device(it.owner?.rid)) }))
    put("batteries", JsonArray(client.devicePowers.list().map { it.summary(device(it.owner?.rid)) }))
}
