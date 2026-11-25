package io.openhue.kmp.mcp

import kotlin.test.Test
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LightToolsTest {
    private val home = McpHarness()

    // Catches any state argument written to the wrong spec field or shape. Expected bodies use the LightPut field
    // names and nesting from spec/openhue.yaml (dimming_delta, color_temperature_delta, dynamics, signaling,
    // timed_effects, gradient points as {color: {xy}}, powerup).
    @Test
    fun eachStateArgumentMapsToItsSpecField() = realTimeTest {
        val client = home.connect()
        val cases = listOf(
            mapOf("on" to true, "brightness" to 40.0) to """{"on":{"on":true},"dimming":{"brightness":40.0}}""",
            mapOf("brightness_delta" to mapOf("action" to "up", "value" to 10.0)) to
                """{"dimming_delta":{"action":"up","brightness_delta":10.0}}""",
            mapOf("color_temperature_delta" to mapOf("action" to "down", "value" to 50)) to
                """{"color_temperature_delta":{"action":"down","mirek_delta":50}}""",
            mapOf("color_temperature_kelvin" to 2700) to """{"color_temperature":{"mirek":370}}""",
            mapOf("color" to mapOf("x" to 0.27, "y" to 0.11)) to """{"color":{"xy":{"x":0.27,"y":0.11}}}""",
            mapOf("transition_ms" to 400, "speed" to 0.5) to """{"dynamics":{"duration":400,"speed":0.5}}""",
            mapOf("alert" to "breathe") to """{"alert":{"action":"breathe"}}""",
            mapOf(
                "signal" to mapOf(
                    "type" to "alternating",
                    "duration_ms" to 5000,
                    "colors" to listOf(mapOf("x" to 0.6, "y" to 0.3), mapOf("x" to 0.2, "y" to 0.7)),
                ),
            ) to """{"signaling":{"signal":"alternating","duration":5000,"color":[{"xy":{"x":0.6,"y":0.3}},{"xy":{"x":0.2,"y":0.7}}]}}""",
            mapOf("effect" to "sparkle") to """{"effects":{"effect":"sparkle"}}""",
            mapOf("timed_effect" to mapOf("effect" to "sunrise", "duration_ms" to 600000)) to
                """{"timed_effects":{"effect":"sunrise","duration":600000}}""",
            mapOf(
                "gradient" to mapOf(
                    "colors" to listOf(mapOf("x" to 0.6, "y" to 0.3), mapOf("x" to 0.2, "y" to 0.7)),
                    "mode" to "random_pixelated",
                ),
            ) to """{"gradient":{"points":[{"color":{"xy":{"x":0.6,"y":0.3}}},{"color":{"xy":{"x":0.2,"y":0.7}}}],"mode":"random_pixelated"}}""",
            mapOf("powerup" to "last_on_state") to """{"powerup":{"preset":"last_on_state"}}""",
        )

        for ((args, expected) in cases) {
            client.callTool("set_light", mapOf("light" to "light-1") + args).assertOk()
            assertBody(expected, home.writes().last())
        }
        assertEquals(cases.size, home.writes().size)
    }

    // Catches a hex color converted wrongly or sent outside color.xy: #ff0000 is the sRGB red primary, (0.64, 0.33)
    // by IEC 61966-2-1, and a named color must reach the bridge as a different xy.
    @Test
    fun namedAndHexColorsAreSentAsXy() = realTimeTest {
        val client = home.connect()

        client.callTool("set_light", mapOf("light" to "Desk", "color" to "#ff0000")).assertOk()
        client.callTool("set_light", mapOf("light" to "Desk", "color" to "purple")).assertOk()

        val (red, purple) = home.writes()
            .map { it.json().jsonObject.getValue("color").jsonObject.getValue("xy").jsonObject }
        assertEquals(0.64, red.getValue("x").jsonPrimitive.double, 1e-3)
        assertEquals(0.33, red.getValue("y").jsonPrimitive.double, 1e-3)
        assertNotEquals(red, purple)
    }

    // Characterization: the bridge accepts brightness for an off light with no error and drops it (seen twice on
    // firmware 1978688000), so the tool must not report that as a plain success. Catches the warning missing, or
    // shown when on: true is sent or the group is already on.
    @Test
    fun writesThatAnOffLightDropsWarn() = realTimeTest {
        val client = home.connect()
        fun warnings(result: io.modelcontextprotocol.kotlin.sdk.types.CallToolResult) =
            result.also { it.assertOk() }.structuredContent?.get("warnings").toString()

        assertTrue(
            "Desk is off" in warnings(
                client.callTool(
                    "set_light",
                    mapOf("light" to "Desk", "brightness" to 30.0)
                )
            )
        )
        assertEquals("[]", warnings(client.callTool("set_group", mapOf("group" to "Office", "brightness" to 30.0))))
        assertTrue(
            "every light is off" in
                warnings(client.callTool("set_all_lights", mapOf("brightness" to 10.0, "confirm" to true))),
        )
        assertEquals(
            "[]",
            warnings(client.callTool("set_light", mapOf("light" to "Desk", "on" to true, "brightness" to 30.0)))
        )
    }

    // Catches combinations the bridge cannot apply, or light-only fields sent to a group, reaching the bridge.
    @Test
    fun conflictingOrMisplacedStateIsRefused() = realTimeTest {
        val client = home.connect()
        val light = mapOf("light" to "light-1")

        client.callTool("set_light", light + mapOf("color" to "red", "color_temperature_kelvin" to 3000))
            .assertRefused("one of")
        client.callTool("set_light", light + mapOf("signal" to mapOf("type" to "on_off_color", "duration_ms" to 1000)))
            .assertRefused()
        client.callTool("set_light", light + mapOf("timed_effect" to mapOf("effect" to "sunrise")))
            .assertRefused("duration_ms")
        client.callTool("set_light", light + mapOf("gradient" to mapOf("colors" to listOf("red")))).assertRefused()
        client.callTool("set_light", light + mapOf("color" to "ultraviolet")).assertRefused("known color name")
        client.callTool("set_light", light + mapOf("color_temperature_kelvin" to 1500)).assertRefused()
        client.callTool("set_light", light).assertRefused()
        client.callTool("set_group", mapOf("group" to "Office", "effect" to "candle")).assertRefused("cannot be set")
        assertTrue(home.writes().isEmpty())
    }

    // Catches names resolved loosely: a case-insensitive exact name resolves, two lights sharing a name are refused
    // with their ids, and an unknown name lists the known ones.
    @Test
    fun lightNamesResolveOnlyWhenUnambiguous() = realTimeTest {
        val client = home.connect()

        client.callTool("set_light", mapOf("light" to "desk", "on" to true)).assertOk()
        assertEquals("/clip/v2/resource/light/light-1", home.writes().single().url.encodedPath)

        client.callTool("set_light", mapOf("light" to "LAMP", "on" to true)).assertRefused("light-3, light-4")
        client.callTool("set_light", mapOf("light" to "Kitchen", "on" to true)).assertRefused("Floor lamp")
        assertEquals(1, home.writes().size)
    }

    // Catches set_group writing to the room instead of the grouped light that controls its lights.
    @Test
    fun setGroupWritesTheRoomsGroupedLight() = realTimeTest {
        home.connect().callTool("set_group", mapOf("group" to "office", "brightness" to 30.0, "transition_ms" to 1000))
            .assertOk()

        val put = home.writes().single()
        assertEquals("/clip/v2/resource/grouped_light/gl-1", put.url.encodedPath)
        assertBody("""{"dimming":{"brightness":30.0},"dynamics":{"duration":1000}}""", put)
    }

    // Catches a change to every light running without the explicit confirmation the tool promises.
    @Test
    fun setAllLightsNeedsConfirm() = realTimeTest {
        val client = home.connect()

        client.callTool("set_all_lights", mapOf("on" to false)).assertRefused("confirm")
        client.callTool("set_all_lights", mapOf("on" to false, "confirm" to "true")).assertRefused()
        assertTrue(home.writes().isEmpty())

        client.callTool("set_all_lights", mapOf("on" to false, "confirm" to true)).assertOk()
        assertEquals("/clip/v2/resource/grouped_light/gl-all", home.writes().single().url.encodedPath)
    }
}
