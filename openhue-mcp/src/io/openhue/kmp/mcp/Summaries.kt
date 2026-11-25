package io.openhue.kmp.mcp

import io.openhue.kmp.model.BehaviorInstanceGet
import io.openhue.kmp.model.ButtonGet
import io.openhue.kmp.model.ContactGet
import io.openhue.kmp.model.DeviceGet
import io.openhue.kmp.model.DevicePowerGet
import io.openhue.kmp.model.DevicePowerPowerState
import io.openhue.kmp.model.EntertainmentConfigurationGet
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.GroupedLightGet
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightLevelGet
import io.openhue.kmp.model.MotionGet
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.SceneGet
import io.openhue.kmp.model.SmartSceneGet
import io.openhue.kmp.model.TemperatureGet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.pow
import kotlin.math.roundToInt

// Short views for list tools: what an assistant needs to pick and describe things, with every id it acts on.

private fun JsonObjectBuilder.putXy(name: String, xy: GamutPosition?) {
    if (xy?.x == null || xy.y == null) return
    put(
        name,
        buildJsonObject {
            put("x", xy.x)
            put("y", xy.y)
        },
    )
}

internal fun LightGet.summary() = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("on", on?.on)
    put("brightness", dimming?.brightness)
    // The bridge keeps the last mirek while in color mode; only a valid one describes what the light shows.
    if (colorTemperature?.mirekValid == true) {
        put("color_temperature_mirek", colorTemperature?.mirek)
    } else {
        putXy("color_xy", color?.xy)
    }
    put("effect", effects?.status?.value)
    put("has_color", color != null)
    put("has_gradient", gradient != null)
}

internal fun RoomGet.summary(lightIds: List<String>, grouped: GroupedLightGet?) = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("archetype", metadata?.archetype?.value)
    put("light_ids", JsonArray(lightIds.map { JsonPrimitive(it) }))
    put("grouped_light_id", grouped?.id)
    put("any_on", grouped?.on?.on)
    put("brightness", grouped?.dimming?.brightness)
}

internal fun SceneGet.summary() = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("group_id", group?.rid)
    put("group_type", group?.rtype?.value)
    put("status", status?.active?.value)
    put("speed", speed)
    put("auto_dynamic", autoDynamic)
    put("light_ids", JsonArray(actions.orEmpty().mapNotNull { it.target?.rid }.map { JsonPrimitive(it) }))
}

internal fun SmartSceneGet.summary() = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("group_id", group?.rid)
    put("state", state?.value)
}

internal fun DeviceGet.summary(power: DevicePowerPowerState?, connectivity: String?) = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("product", productData?.productName)
    put("model", productData?.modelId)
    put("manufacturer", productData?.manufacturerName)
    put("archetype", metadata?.archetype?.value)
    put("software_version", productData?.softwareVersion)
    put("battery_level", power?.batteryLevel)
    put("connectivity", connectivity)
    val services = services.orEmpty().groupBy({ it.rtype.value }, { JsonPrimitive(it.rid) })
    put("light_ids", JsonArray(services["light"].orEmpty()))
    put("services", JsonObject(services.mapValues { JsonArray(it.value) }))
}

internal fun BehaviorInstanceGet.summary(script: String?) = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("kind", script)
    put("enabled", enabled)
    put("status", status?.value)
    put("last_error", lastError?.takeIf { it.isNotEmpty() })
}

internal fun EntertainmentConfigurationGet.summary() = buildJsonObject {
    put("id", id)
    put("name", metadata?.name)
    put("kind", configurationType?.value)
    put("status", status?.value)
}
