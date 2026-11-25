package io.openhue.kmp.mcp

import io.openhue.kmp.model.ButtonGet
import io.openhue.kmp.model.ContactGet
import io.openhue.kmp.model.DevicePowerGet
import io.openhue.kmp.model.LightLevelGet
import io.openhue.kmp.model.MotionGet
import io.openhue.kmp.model.TemperatureGet
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.pow
import kotlin.math.roundToInt

private fun JsonObjectBuilder.sensorBase(id: String, device: String?, enabled: Boolean?) {
    put("id", id)
    put("device", device)
    enabled?.let { put("enabled", it) }
}

internal fun MotionGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, enabled)
    put("motion", motion?.motion)
    put("sensitivity", sensitivity?.sensitivity)
    put("sensitivity_max", sensitivity?.sensitivityMax)
}

internal fun TemperatureGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, enabled)
    put("celsius", temperature?.temperature)
}

private const val LUX_SCALE = 10_000.0
private const val LUX_PRECISION = 10.0

internal fun LightLevelGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, enabled)
    // spec: light_level is 10000 * log10(lux) + 1.
    light?.lightLevel?.let { put("lux", (10.0.pow((it - 1) / LUX_SCALE) * LUX_PRECISION).roundToInt() / LUX_PRECISION) }
}

internal fun ContactGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, enabled)
    put("state", contactReport?.state?.value)
    put("changed", contactReport?.changed)
}

internal fun ButtonGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, null)
    put("control_id", metadata?.controlId)
    put("last_event", button?.lastEvent?.value)
}

internal fun DevicePowerGet.summary(device: String?) = buildJsonObject {
    sensorBase(id, device, null)
    put("battery_level", powerState?.batteryLevel)
    put("battery_state", powerState?.batteryState?.value)
}
