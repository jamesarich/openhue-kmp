package io.openhue.kmp

import io.openhue.kmp.model.BehaviorInstanceGet
import io.openhue.kmp.model.BehaviorScriptGet
import io.openhue.kmp.model.BellButtonGet
import io.openhue.kmp.model.BridgeGet
import io.openhue.kmp.model.BridgeHomeGet
import io.openhue.kmp.model.ButtonGet
import io.openhue.kmp.model.CameraMotionGet
import io.openhue.kmp.model.ContactGet
import io.openhue.kmp.model.DeviceGet
import io.openhue.kmp.model.DevicePowerGet
import io.openhue.kmp.model.DeviceSoftwareUpdateGet
import io.openhue.kmp.model.EntertainmentConfigurationGet
import io.openhue.kmp.model.EntertainmentGet
import io.openhue.kmp.model.GeofenceClientGet
import io.openhue.kmp.model.GeolocationGet
import io.openhue.kmp.model.GroupedLightGet
import io.openhue.kmp.model.GroupedLightLevelGet
import io.openhue.kmp.model.GroupedMotionGet
import io.openhue.kmp.model.HomekitGet
import io.openhue.kmp.model.HueResource
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightLevelGet
import io.openhue.kmp.model.MatterFabricGet
import io.openhue.kmp.model.MatterGet
import io.openhue.kmp.model.MotionAreaCandidateGet
import io.openhue.kmp.model.MotionGet
import io.openhue.kmp.model.RelativeRotaryGet
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.SceneGet
import io.openhue.kmp.model.ServiceGroupGet
import io.openhue.kmp.model.SmartSceneGet
import io.openhue.kmp.model.SpeakerGet
import io.openhue.kmp.model.TamperGet
import io.openhue.kmp.model.TemperatureGet
import io.openhue.kmp.model.ZgpConnectivityGet
import io.openhue.kmp.model.ZigbeeConnectivityGet
import io.openhue.kmp.model.ZigbeeDeviceDiscoveryGet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FixtureRoundTripTest {
    private class Fixture<T>(val type: String, val schema: String, val serializer: KSerializer<T>) {
        fun decode(resource: JsonElement): T = HueJson.decodeFromJsonElement(serializer, resource)

        fun roundTrip(resource: JsonElement): JsonElement = HueJson.encodeToJsonElement(serializer, decode(resource))
    }

    private class Defect(val schema: String, val path: String)

    // Grouped by fixture, schema and index-free path, so one missing field reads as one line, not one per resource.
    private class Failures {
        private val counts = linkedMapOf<String, Int>()

        fun add(failure: String) {
            counts[failure] = (counts[failure] ?: 0) + 1
        }

        fun assertNone() {
            assertTrue(
                counts.isEmpty(),
                "round trip lost data:\n" + counts.entries.joinToString("\n") { (f, n) -> "$f (x$n)" }
            )
        }
    }

    // Bridge firmware versions with a recorded fixture set under `fixtures/<firmware>/`.
    private val firmwares = listOf("1978688000", "1978827000")

    // One fixture file per resource type, named `<type>.json`; `room` and `zone` share `RoomGet`.
    private val fixtures: List<Fixture<*>> = listOf(
        Fixture("behavior_instance", "BehaviorInstanceGet", BehaviorInstanceGet.serializer()),
        Fixture("behavior_script", "BehaviorScriptGet", BehaviorScriptGet.serializer()),
        Fixture("bell_button", "BellButtonGet", BellButtonGet.serializer()),
        Fixture("bridge", "BridgeGet", BridgeGet.serializer()),
        Fixture("bridge_home", "BridgeHomeGet", BridgeHomeGet.serializer()),
        Fixture("button", "ButtonGet", ButtonGet.serializer()),
        Fixture("camera_motion", "CameraMotionGet", CameraMotionGet.serializer()),
        Fixture("contact", "ContactGet", ContactGet.serializer()),
        Fixture("device", "DeviceGet", DeviceGet.serializer()),
        Fixture("device_power", "DevicePowerGet", DevicePowerGet.serializer()),
        Fixture("device_software_update", "DeviceSoftwareUpdateGet", DeviceSoftwareUpdateGet.serializer()),
        Fixture("entertainment", "EntertainmentGet", EntertainmentGet.serializer()),
        Fixture(
            "entertainment_configuration",
            "EntertainmentConfigurationGet",
            EntertainmentConfigurationGet.serializer()
        ),
        Fixture("geofence_client", "GeofenceClientGet", GeofenceClientGet.serializer()),
        Fixture("geolocation", "GeolocationGet", GeolocationGet.serializer()),
        Fixture("grouped_light", "GroupedLightGet", GroupedLightGet.serializer()),
        Fixture("grouped_light_level", "GroupedLightLevelGet", GroupedLightLevelGet.serializer()),
        Fixture("grouped_motion", "GroupedMotionGet", GroupedMotionGet.serializer()),
        Fixture("homekit", "HomekitGet", HomekitGet.serializer()),
        Fixture("light", "LightGet", LightGet.serializer()),
        Fixture("light_level", "LightLevelGet", LightLevelGet.serializer()),
        Fixture("matter", "MatterGet", MatterGet.serializer()),
        Fixture("matter_fabric", "MatterFabricGet", MatterFabricGet.serializer()),
        Fixture("motion", "MotionGet", MotionGet.serializer()),
        Fixture("motion_area_candidate", "MotionAreaCandidateGet", MotionAreaCandidateGet.serializer()),
        Fixture("relative_rotary", "RelativeRotaryGet", RelativeRotaryGet.serializer()),
        Fixture("room", "RoomGet", RoomGet.serializer()),
        Fixture("scene", "SceneGet", SceneGet.serializer()),
        Fixture("service_group", "ServiceGroupGet", ServiceGroupGet.serializer()),
        Fixture("smart_scene", "SmartSceneGet", SmartSceneGet.serializer()),
        Fixture("speaker", "SpeakerGet", SpeakerGet.serializer()),
        Fixture("tamper", "TamperGet", TamperGet.serializer()),
        Fixture("temperature", "TemperatureGet", TemperatureGet.serializer()),
        Fixture("zgp_connectivity", "ZgpConnectivityGet", ZgpConnectivityGet.serializer()),
        Fixture("zigbee_connectivity", "ZigbeeConnectivityGet", ZigbeeConnectivityGet.serializer()),
        Fixture("zigbee_device_discovery", "ZigbeeDeviceDiscoveryGet", ZigbeeDeviceDiscoveryGet.serializer()),
        Fixture("zone", "RoomGet", RoomGet.serializer()),
    )

    private val defects: List<Defect> = TestData.text("spec-defects.txt").lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val parts = line.split(" | ")
            require(parts.size == 3) { "spec-defects.txt line needs 'schema | path | what the bridge sends': $line" }
            Defect(parts[0], parts[1])
        }

    private fun data(firmware: String, type: String): JsonArray =
        HueJson.parseToJsonElement(TestData.text("fixtures/$firmware/$type.json")).jsonObject.getValue("data").jsonArray

    // Catches: a generated Get model dropping or changing a field a real bridge (any recorded firmware) sends, such
    // as a wrong JSON name, a field typed so its value cannot survive, or a nested object missing properties.
    @Test
    fun everyFixtureRoundTripsThroughItsGetModel() {
        val failures = Failures()
        val used = mutableSetOf<Defect>()
        for (firmware in firmwares) for (fixture in fixtures) {
            val where = "$firmware/${fixture.type}.json (${fixture.schema})"
            data(firmware, fixture.type).forEach { recorded ->
                val encoded = try {
                    fixture.roundTrip(recorded)
                } catch (e: SerializationException) {
                    failures.add("$where does not decode: ${e.message}")
                    return@forEach
                }
                diff(recorded, encoded, "$").forEach { (path, what) ->
                    val defect = defects.firstOrNull { it.schema == fixture.schema && path.isUnder(it.path) }
                    if (defect == null) failures.add("$where ${path.normalized()}: $what") else used += defect
                }
            }
        }
        defects.filter { it !in used }
            .forEach { failures.add("spec-defects.txt entry no fixture needs: ${it.schema} | ${it.path}") }
        failures.assertNone()
    }

    // Catches: `HueResourceSerializer` choosing the wrong model for a recorded `type` or losing fields when decoding the
    // mixed `/clip/v2/resource` list; also a recorded type with no fixture file and no Get model going unchecked.
    @Test
    fun resourceListRoundTripsThroughHueResource() {
        val failures = Failures()
        for (firmware in firmwares) {
            val recorded = data(firmware, "resource")
            val serializer = ListSerializer(HueResource.serializer())
            val decoded = HueJson.decodeFromJsonElement(serializer, recorded)
            val encoded = HueJson.encodeToJsonElement(serializer, decoded).jsonArray

            assertEquals(recorded.size, encoded.size)
            val where = "$firmware/resource.json"
            recorded.forEachIndexed { i, element ->
                val type = element.jsonObject.getValue("type").jsonPrimitive.content
                if (type == UNKNOWN_TYPE) {
                    if (element != encoded[i]) failures.add("$where ($type) changed")
                    return@forEachIndexed
                }
                val fixture = fixtures.firstOrNull { it.type == type }
                if (fixture == null) {
                    failures.add("$where: type '$type' has no fixture file")
                    return@forEachIndexed
                }
                val schema = fixture.schema
                if (decoded[i] != fixture.decode(element)) failures.add("$where ($type) did not decode to $schema")
                diff(element, encoded[i], "$").forEach { (path, what) ->
                    if (defects.none { it.schema == schema && path.isUnder(it.path) }) {
                        failures.add("$where ($schema) ${path.normalized()}: $what")
                    }
                }
            }
        }
        failures.assertNone()
    }

    // Catches: the `clip` resource the real bridge lists (no path in spec 1.3) failing the list, decoding to a known
    // model, or losing any of its JSON.
    @Test
    fun recordedClipResourceDecodesAsUnknownWithIdenticalJson() {
        for (firmware in firmwares) {
            val all = data(firmware, "resource")
            val recorded =
                all.map { it.jsonObject }.filter { it.getValue("type").jsonPrimitive.content == UNKNOWN_TYPE }
            assertEquals(1, recorded.size, firmware)

            val decoded = HueJson.decodeFromJsonElement(ListSerializer(HueResource.serializer()), all)
                .filter { it.type == UNKNOWN_TYPE }

            val unknown = assertIs<HueResource.Unknown>(decoded.single())
            assertEquals(recorded.single().getValue("id").jsonPrimitive.content, unknown.id)
            assertEquals(recorded.single(), unknown.json)
            assertEquals<JsonElement>(recorded.single(), HueJson.encodeToJsonElement(HueResource.serializer(), unknown))
        }
    }

    private fun String.isUnder(prefix: String): Boolean =
        normalized() == prefix || normalized().startsWith("$prefix.") || normalized().startsWith("$prefix[")

    private fun String.normalized(): String = replace(INDEX, "[]")

    // Paths only, no values: fixtures are sanitized, but a failure message has no reason to quote payloads.
    // A recorded `null` may come back absent: HueJson's `explicitNulls = false` never writes nulls, and both decode alike.
    private fun diff(recorded: JsonElement, encoded: JsonElement?, path: String): List<Pair<String, String>> = when {
        encoded == null -> if (recorded is JsonNull) emptyList() else listOf(path to "dropped")
        recorded is JsonObject && encoded is JsonObject ->
            recorded.flatMap { (key, value) -> diff(value, encoded[key], "$path.$key") } +
                (encoded.keys - recorded.keys).map { "$path.$it" to "added" }

        recorded is JsonArray && encoded is JsonArray ->
            if (recorded.size != encoded.size) {
                listOf(path to "size ${recorded.size} became ${encoded.size}")
            } else {
                recorded.indices.flatMap { diff(recorded[it], encoded[it], "$path[$it]") }
            }

        recorded is JsonPrimitive && encoded is JsonPrimitive ->
            if (primitivesEqual(recorded, encoded)) emptyList() else listOf(path to "value changed")

        else -> listOf(path to "shape changed")
    }

    private fun primitivesEqual(a: JsonPrimitive, b: JsonPrimitive): Boolean = when {
        a is JsonNull || b is JsonNull -> a == b
        a.isString != b.isString -> false
        a.isString || a.content == b.content -> a.content == b.content
        a.longOrNull != null && b.longOrNull != null -> a.longOrNull == b.longOrNull
        else -> a.doubleOrNull != null && a.doubleOrNull == b.doubleOrNull
    }

    private companion object {
        const val UNKNOWN_TYPE = "clip"
        val INDEX = Regex("""\[\d+]""")
    }
}
