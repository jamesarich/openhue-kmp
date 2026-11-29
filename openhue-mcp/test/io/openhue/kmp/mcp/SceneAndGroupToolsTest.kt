package io.openhue.kmp.mcp

import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SceneAndGroupToolsTest {
    private val home = McpHarness()

    // Catches a captured scene recording both color and color temperature (the bridge keeps a stale mirek in color
    // mode, spec: LightColorTemperature.mirek_valid), lights outside the room, or the wrong group type.
    @Test
    fun createSceneCapturesEachLightsColorOrTemperature() = realTimeTest {
        home.connect().callTool("create_scene", mapOf("name" to "Evening", "group" to "Office", "capture" to true))
            .assertOk()

        val post = home.writes().single()
        assertEquals(HttpMethod.Post, post.method)
        assertEquals("/clip/v2/resource/scene", post.url.encodedPath)
        assertBody(
            """{"actions":[
                {"target":{"rid":"light-1","rtype":"light"},"action":{"on":{"on":false},"dimming":{"brightness":10.0},"color":{"xy":{"x":0.3,"y":0.3}}}},
                {"target":{"rid":"light-2","rtype":"light"},"action":{"on":{"on":true},"dimming":{"brightness":80.0},"color_temperature":{"mirek":366}}}
            ],"metadata":{"name":"Evening"},"group":{"rid":"room-1","rtype":"room"}}""",
            post,
        )
    }

    // Catches scene actions carrying fields ActionActionPost does not have (spec: deltas, alerts, signals), or a
    // per-light state for a light outside the scene's group.
    @Test
    fun sceneStateIsLimitedToWhatAScenesActionHolds() = realTimeTest {
        val client = home.connect()
        val scene = mapOf("name" to "Party", "group" to "Office")

        client.callTool("create_scene", scene + mapOf("alert" to "breathe")).assertRefused("cannot be set")
        client.callTool("create_scene", scene + mapOf("brightness_delta" to mapOf("action" to "up")))
            .assertRefused("cannot be set")
        client.callTool("create_scene", scene + mapOf("signal" to mapOf("type" to "on_off", "duration_ms" to 1000)))
            .assertRefused("cannot be set")
        client.callTool("create_scene", scene + mapOf("lights" to listOf(mapOf("light" to "light-3", "on" to true))))
            .assertRefused("not in")
        client.callTool("create_scene", scene).assertRefused("at least one light")
        assertTrue(home.writes().isEmpty())

        client.callTool("create_scene", scene + mapOf("color" to mapOf("x" to 0.5, "y" to 0.4), "effect" to "candle"))
            .assertOk()
        val action = """{"color":{"xy":{"x":0.5,"y":0.4}},"effects":{"effect":"candle"}}"""
        assertBody(
            """{"actions":[{"target":{"rid":"light-1","rtype":"light"},"action":$action},
                {"target":{"rid":"light-2","rtype":"light"},"action":$action}],
               "metadata":{"name":"Party"},"group":{"rid":"room-1","rtype":"room"}}""",
            home.writes().single(),
        )
    }

    // Catches recall options sent outside SceneRecall (spec: recall {action, duration, dimming}).
    @Test
    fun activateSceneSendsTheRecall() = realTimeTest {
        home.connect().callTool(
            "activate_scene",
            mapOf("scene" to "focus", "action" to "dynamic_palette", "transition_ms" to 2000, "brightness" to 60.0),
        ).assertOk()

        val put = home.writes().single()
        assertEquals("/clip/v2/resource/scene/scene-1", put.url.encodedPath)
        assertBody("""{"recall":{"action":"dynamic_palette","duration":2000,"dimming":{"brightness":60.0}}}""", put)
    }

    // Catches room children sent as lights (a room holds devices, spec: RoomGet.children) or zone children sent as
    // devices (a zone holds lights).
    @Test
    fun roomsTakeDevicesAndZonesTakeLights() = realTimeTest {
        val client = home.connect()

        client.callTool("create_room", mapOf("name" to "Den", "archetype" to "lounge", "lights" to listOf("Desk")))
            .assertOk()
        client.callTool("create_zone", mapOf("name" to "Reading", "lights" to listOf("Desk", "light-2"))).assertOk()

        val (room, zone) = home.writes()
        assertEquals("/clip/v2/resource/room", room.url.encodedPath)
        assertBody(
            """{"children":[{"rid":"dev-1","rtype":"device"}],"metadata":{"name":"Den","archetype":"lounge"}}""",
            room
        )
        assertEquals("/clip/v2/resource/zone", zone.url.encodedPath)
        assertBody(
            """{"children":[{"rid":"light-1","rtype":"light"},{"rid":"light-2","rtype":"light"}],"metadata":{"name":"Reading","archetype":"other"}}""",
            zone,
        )
    }

    // Catches update_group dropping existing members, adding a light instead of its device to a room (or a device
    // instead of a light to a zone), or writing when a removal changes nothing.
    @Test
    fun updateGroupKeepsOtherMembers() = realTimeTest {
        val client = home.connect()

        client.callTool(
            "update_group",
            mapOf("group" to "Office", "remove_lights" to listOf("Desk"), "add_lights" to listOf("light-3"))
        )
            .assertOk()
        client.callTool("update_group", mapOf("group" to "Upstairs", "add_lights" to listOf("Desk"))).assertOk()
        client.callTool("update_group", mapOf("group" to "Upstairs", "remove_lights" to listOf("light-3")))
            .assertRefused("not in")

        val (room, zone) = home.writes()
        assertEquals("/clip/v2/resource/room/room-1", room.url.encodedPath)
        assertBody("""{"children":[{"rid":"dev-2","rtype":"device"},{"rid":"dev-3","rtype":"device"}]}""", room)
        assertEquals("/clip/v2/resource/zone/zone-1", zone.url.encodedPath)
        assertBody(
            """{"children":[{"rid":"light-2","rtype":"light"},{"rid":"light-5","rtype":"light"},{"rid":"light-1","rtype":"light"}]}""",
            zone,
        )
        assertEquals(2, home.writes().size)
    }

    // Catches a palette speed treated as a light state (refused) and update_scene replacing the actions of lights
    // it was not asked to change, or dropping their effects_v2 (spec: ScenePut actions replace the list, and
    // ActionAction.effects_v2 is part of an action).
    @Test
    fun scenePaletteSpeedAndPartialUpdates() = realTimeTest {
        val client = home.connect()

        client.callTool("create_scene", mapOf("name" to "Slow", "group" to "Office", "on" to true, "speed" to 0.4))
            .assertOk()
        client.callTool(
            "update_scene",
            mapOf(
                "scene" to "Focus",
                "speed" to 0.3,
                "lights" to listOf(mapOf("light" to "Floor lamp", "brightness" to 50.0))
            ),
        ).assertOk()

        val (create, update) = home.writes()
        assertEquals(0.4, create.json().jsonObject.getValue("speed").jsonPrimitive.double)
        assertEquals("/clip/v2/resource/scene/scene-1", update.url.encodedPath)
        assertBody(
            """{"actions":[{"target":{"rid":"light-1","rtype":"light"},"action":{"on":{"on":true},"effects_v2":{"action":{"effect":"candle"}}}},
                {"target":{"rid":"light-2","rtype":"light"},"action":{"dimming":{"brightness":50.0}}}],"speed":0.3}""",
            update,
        )
    }

    // Catches a gradient strip captured as its single average color.xy, which recalls as one flat color.
    @Test
    fun captureRecordsAGradientStripsPoints() = realTimeTest {
        home.connect().callTool("create_scene", mapOf("name" to "Glow", "group" to "Upstairs", "capture" to true))
            .assertOk()

        assertBody(
            """{"actions":[
                {"target":{"rid":"light-2","rtype":"light"},"action":{"on":{"on":true},"dimming":{"brightness":80.0},"color_temperature":{"mirek":366}}},
                {"target":{"rid":"light-5","rtype":"light"},"action":{"on":{"on":true},"dimming":{"brightness":70.0},
                  "gradient":{"points":[{"color":{"xy":{"x":0.6,"y":0.3}}},{"color":{"xy":{"x":0.2,"y":0.6}}}],"mode":"interpolated_palette"}}}
            ],"metadata":{"name":"Glow"},"group":{"rid":"zone-1","rtype":"zone"}}""",
            home.writes().single(),
        )
    }

    // Catches a room without lights (no grouped light yet) being unreachable by name for edits.
    @Test
    fun aRoomWithoutLightsCanBeEditedButNotControlled() = realTimeTest {
        val client = home.connect()

        client.callTool("set_group", mapOf("group" to "Empty", "on" to true)).assertRefused("no lights")
        client.callTool("update_group", mapOf("group" to "Empty", "name" to "Pantry")).assertOk()

        assertBody("""{"metadata":{"name":"Pantry","archetype":"storage"}}""", home.writes().single())
    }

    // Catches a delete running without confirmation, and delete tools not marked destructive for clients that ask.
    @Test
    fun deletesNeedConfirmAndAreMarkedDestructive() = realTimeTest {
        val client = home.connect()

        client.callTool("delete_scene", mapOf("scene" to "Focus")).assertRefused("confirm")
        client.callTool("delete_group", mapOf("group" to "Office")).assertRefused("confirm")
        client.callTool("delete_device", mapOf("device" to "Desk")).assertRefused("confirm")
        assertTrue(home.writes().isEmpty())

        client.callTool("delete_scene", mapOf("scene" to "Focus", "confirm" to true)).assertOk()
        client.callTool("delete_group", mapOf("group" to "Upstairs", "confirm" to true)).assertOk()
        client.callTool("delete_device", mapOf("device" to "Lamp", "confirm" to true)).assertRefused("dev-3, dev-4")
        client.callTool("delete_device", mapOf("device" to "Desk", "confirm" to true)).assertOk()
        client.callTool("delete_resource", mapOf("type" to "smart_scene", "id" to "ss-1", "confirm" to true)).assertOk()
        assertTrue(home.writes().all { it.method == HttpMethod.Delete })
        assertEquals(
            listOf(
                "/clip/v2/resource/scene/scene-1", "/clip/v2/resource/zone/zone-1", "/clip/v2/resource/device/dev-1",
                "/clip/v2/resource/smart_scene/ss-1",
            ),
            home.writes().map { it.url.encodedPath },
        )
        val tools = client.listTools().tools.associateBy { it.name }
        for (name in listOf("delete_scene", "delete_group", "delete_device", "delete_resource", "update_resource")) {
            assertEquals(true, tools.getValue(name).annotations?.destructiveHint, name)
        }
    }
}
