package io.openhue.kmp.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SanitizeTest {
    // Stands in for a real bridge id; never a real one.
    private val bridgeId = "0017880000a1b2c3"
    private val deviceId = "3f1c5a2e-8b4d-4e6f-9a1b-2c3d4e5f6a7b"
    private val lightId = "a1b2c3d4-e5f6-4789-8abc-def012345678"
    private val zigbeeId = "0d9e8f7a-6b5c-4d3e-8f2a-1b0c9d8e7f6a"

    // Shapes follow CLIP v2 `GET /clip/v2/resource/device` and `/light` responses in spec/openhue.yaml.
    private val deviceFile = parse(
        """
        {"errors":[],"data":[{"id":"$deviceId","id_v1":"/lights/3","type":"device",
          "product_data":{"model_id":"LCA001","manufacturer_name":"Signify Netherlands B.V.","product_name":"Hue color lamp",
            "software_version":"1.122.2","certified":true,"product_archetype":"sultan_bulb"},
          "metadata":{"name":"Hallway lamp","archetype":"sultan_bulb"},
          "services":[{"rid":"$lightId","rtype":"light"},{"rid":"$zigbeeId","rtype":"zigbee_connectivity"}]}]}
        """,
    )
    private val lightFile = parse(
        """
        {"errors":[],"data":[{"id":"$lightId","id_v1":"/lights/3","type":"light",
          "owner":{"rid":"$deviceId","rtype":"device"},
          "metadata":{"name":"Hallway lamp","archetype":"sultan_bulb","function":"mixed"},
          "on":{"on":false},"dimming":{"brightness":42.0,"min_dim_level":0.2},
          "color":{"xy":{"x":0.4573,"y":0.41},"gamut_type":"C"},
          "dynamics":{"status":"none","status_values":["none","dynamic_palette"],"speed":0,"speed_valid":false},
          "mode":"normal"}]}
        """,
    )
    private val zigbeeFile = parse(
        """
        {"errors":[],"data":[{"id":"$zigbeeId","type":"zigbee_connectivity","owner":{"rid":"$deviceId","rtype":"device"},
          "status":"connected","mac_address":"00:17:88:01:0b:aa:bb:cc"}]}
        """,
    )
    private val bridgeFile = parse(
        """
        {"errors":[],"data":[{"id":"7c6b5a49-3827-4615-8a4b-3c2d1e0f9a8b","type":"bridge",
          "owner":{"rid":"$deviceId","rtype":"device"},"bridge_id":"$bridgeId",
          "time_zone":{"time_zone":"Europe/Amsterdam"},"ip_address":"192.168.1.23","serial_number":"ECB5FA000001",
          "unique_id":"00:17:88:01:00:bd:c7:b9-0b","note":"bridge ${bridgeId.uppercase()} ready"}]}
        """,
    )

    // Catches: a fresh map per file (or random fakes), which breaks every cross-file reference in the fixtures.
    @Test
    fun uuidsMappedConsistentlyAcrossFiles() {
        val ids = IdMap(bridgeId)
        val light = item(sanitize(lightFile, ids))
        val device = item(sanitize(deviceFile, ids))

        val fakeLightId = light.string("id")
        val services = device["services"]!!.jsonArray.map { it.jsonObject.string("rid") }
        assertEquals(fakeLightId, services[0])
        assertNotEquals(lightId, fakeLightId)
        assertTrue(UUID.matches(fakeLightId), "fake id is not UUID-shaped: $fakeLightId")
        assertNotEquals(services[0], services[1], "two real ids collapsed into one fake")
    }

    // Catches: mapping only `id` keys (or only `rid` keys), so `owner.rid` no longer points at its device.
    @Test
    fun ownerRidMatchesMappedId() {
        val ids = IdMap(bridgeId)
        val device = item(sanitize(deviceFile, ids))
        val zigbee = item(sanitize(zigbeeFile, ids))

        val ownerRid = zigbee["owner"]!!.jsonObject.string("rid")
        assertEquals(device.string("id"), ownerRid)
        assertNotEquals(deviceId, ownerRid)
    }

    // Catches: a personal field (names, MAC, IP, serial, unique id, bridge id) surviving into a committed fixture.
    @Test
    fun namesMacAndBridgeIdReplaced() {
        val ids = IdMap(bridgeId)
        val device = sanitize(deviceFile, ids)
        val zigbee = sanitize(zigbeeFile, ids)
        val bridge = sanitize(bridgeFile, ids)
        val text = listOf(device, zigbee, bridge).joinToString("\n") { it.toString() }

        for (secret in listOf("Hallway lamp", "00:17:88", "192.168.1.23", "ECB5FA000001", "bd:c7:b9")) {
            assertFalse(secret in text, "$secret survived sanitizing")
        }
        assertFalse(text.contains(bridgeId, ignoreCase = true), "real bridge id survived sanitizing")
        val bridgeItem = item(bridge)
        assertEquals("0017880000abcdef", bridgeItem.string("bridge_id"))
        assertEquals("bridge 0017880000ABCDEF ready", bridgeItem.string("note"))
    }

    // Catches: the Zigbee network id, the home's time zone and sunset, or the household's scene and fabric timestamps
    // surviving into a committed fixture. Shapes: `ZigbeeConnectivityGet.channel.extended_pan_id` and
    // `MatterFabricGet.creation_time` in spec/openhue.yaml; `last_recall` and `sunset_time` as the bridge sends them.
    @Test
    fun networkIdTimeZoneAndTimesReplaced() {
        val zigbee = item(
            sanitize(
                parse(
                    """{"errors":[],"data":[{"id":"$zigbeeId","type":"zigbee_connectivity",
                      "channel":{"status":"set","value":"channel_15"},"extended_pan_id":"a1b2c3d4e5f60718"}]}""",
                ),
                IdMap(bridgeId),
            ),
        )
        val bridge = item(sanitize(bridgeFile, IdMap(bridgeId)))
        val geolocation = item(
            sanitize(
                parse(
                    """{"errors":[],"data":[{"id":"$lightId","type":"geolocation","is_configured":true,
                      "sun_today":{"sunset_time":"17:23:00","day_type":"normal_day"}}]}""",
                ),
                IdMap(bridgeId),
            ),
        )
        val scene = item(
            sanitize(
                parse("""{"errors":[],"data":[{"id":"$lightId","type":"scene","status":{"active":"inactive","last_recall":"2025-03-14T15:09:26.535Z"}}]}"""),
                IdMap(bridgeId),
            ),
        )
        val fabric = item(
            sanitize(
                parse("""{"errors":[],"data":[{"id":"$lightId","type":"matter_fabric","creation_time":"2024-07-04T18:30:05Z"}]}"""),
                IdMap(bridgeId),
            ),
        )

        assertEquals("0000000000000001", zigbee.string("extended_pan_id"))
        assertEquals("channel_15", zigbee["channel"]!!.jsonObject.string("value"))
        assertEquals("Etc/UTC", bridge["time_zone"]!!.jsonObject.string("time_zone"))
        assertEquals("18:00:00", geolocation["sun_today"]!!.jsonObject.string("sunset_time"))
        assertEquals("normal_day", geolocation["sun_today"]!!.jsonObject.string("day_type"))
        assertEquals("2026-01-01T00:00:00.000Z", scene["status"]!!.jsonObject.string("last_recall"))
        assertEquals("inactive", scene["status"]!!.jsonObject.string("active"))
        assertEquals("2026-01-01T00:00:00Z", fabric.string("creation_time"))
    }

    // Catches a household's automation schedule (wake-up or go-to-sleep time) and a user-chosen fabric label
    // surviving into a committed fixture. Shapes as recorded in behavior_instance and matter_fabric fixtures.
    @Test
    fun scheduleTimesAndFabricLabelReplaced() {
        val instance = item(
            sanitize(
                parse(
                    """{"errors":[],"data":[{"id":"$lightId","type":"behavior_instance",
                      "configuration":{"when":{"time_point":{"type":"time","time":{"hour":6,"minute":44}}}}}]}""",
                ),
                IdMap(bridgeId),
            ),
        )
        val fabric = item(
            sanitize(
                parse("""{"errors":[],"data":[{"id":"$lightId","type":"matter_fabric","fabric_data":{"label":"Our home"}}]}"""),
                IdMap(bridgeId),
            ),
        )

        val time = instance["configuration"]!!.jsonObject["when"]!!.jsonObject["time_point"]!!.jsonObject["time"]!!
            .jsonObject
        assertEquals(0, time["hour"]!!.jsonPrimitive.int)
        assertEquals(0, time["minute"]!!.jsonPrimitive.int)
        assertEquals("label-1", fabric["fabric_data"]!!.jsonObject.string("label"))
    }

    // Catches: sanitizing that rewrites anything else (numbers re-rendered, key order, enums, arrays), which would
    // make the fixtures stop representing what the bridge sends.
    @Test
    fun structureOtherwiseUnchanged() {
        val before = item(lightFile)
        val after = item(sanitize(lightFile, IdMap(bridgeId)))

        assertEquals(before.keys.toList(), after.keys.toList())
        for (key in listOf("id_v1", "type", "on", "dimming", "color", "dynamics", "mode")) {
            assertEquals(before[key], after[key], "field $key changed")
        }
        assertEquals("42.0", after["dimming"]!!.jsonObject["brightness"]!!.jsonPrimitive.content)
        assertEquals(before["owner"]!!.jsonObject.string("rtype"), after["owner"]!!.jsonObject.string("rtype"))
        val metadata = after["metadata"]!!.jsonObject
        assertEquals(listOf("name", "archetype", "function"), metadata.keys.toList())
        assertEquals("sultan_bulb", metadata.string("archetype"))
        assertEquals("mixed", metadata.string("function"))
        assertEquals(parse("""[]"""), sanitize(lightFile, IdMap(bridgeId)).jsonObject["errors"])
    }

    private fun parse(text: String): JsonElement = Json.parseToJsonElement(text.trimIndent())

    private fun item(file: JsonElement): JsonObject = file.jsonObject["data"]!!.jsonArray.single().jsonObject

    private fun JsonObject.string(key: String): String = this[key]!!.jsonPrimitive.content

    private companion object {
        val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
