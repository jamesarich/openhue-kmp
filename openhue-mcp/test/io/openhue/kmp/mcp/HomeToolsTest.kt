package io.openhue.kmp.mcp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeToolsTest {
    private val home = McpHarness()

    // Catches device actions addressed to the light instead of its device (identify and names live on the device,
    // spec: DevicePut), and the discovery search sent in the wrong shape (spec: ZigbeeDeviceDiscoveryPut).
    @Test
    fun deviceActionsGoToTheDevice() = realTimeTest {
        val client = home.connect()

        client.callTool("identify_device", mapOf("device" to "light-1")).assertOk()
        client.callTool("rename_device", mapOf("device" to "Desk", "name" to "Desk lamp")).assertOk()
        client.callTool("search_new_devices", mapOf("confirm" to true)).assertOk()

        val (identify, rename, search) = home.writes()
        assertEquals("/clip/v2/resource/device/dev-1", identify.url.encodedPath)
        assertBody("""{"identify":{"action":"identify"}}""", identify)
        assertBody("""{"metadata":{"name":"Desk lamp","archetype":"desk_lamp"}}""", rename)
        assertEquals("/clip/v2/resource/zigbee_device_discovery/zdd-1", search.url.encodedPath)
        assertBody("""{"action":{"action_type":"search"}}""", search)
    }

    // Catches tools that change the home's security posture running on a guess, for example after a prompt injection:
    // opening the Zigbee network, turning a sensor off and disabling an automation each need confirm: true.
    @Test
    fun securityRelevantChangesNeedConfirmation() = realTimeTest {
        val client = home.connect()

        client.callTool("search_new_devices", emptyMap()).assertRefused("confirm")
        client.callTool("set_sensor", mapOf("sensor" to "motion-1", "enabled" to false)).assertRefused("confirm")
        val disable = mapOf("automation" to "wake up", "enabled" to false)
        client.callTool("set_automation_enabled", disable).assertRefused("confirm")
        client.callTool("set_automation_enabled", mapOf("automation" to "wake up", "enabled" to true)).assertOk()

        assertEquals(1, home.writes().size)
    }

    // Catches the light level reported raw instead of in lux (spec: light_level = 10000 * log10(lux) + 1, so 30001
    // is 1000 lux) and sensors listed without their device's name.
    @Test
    fun sensorsReportLuxAndTheirDevice() = realTimeTest {
        val sensors = home.connect().callTool("list_sensors", emptyMap()).structuredContent.toString()

        assertTrue(""""lux":1000.0""" in sensors, sensors)
        assertTrue(""""device":"Hall sensor"""" in sensors, sensors)
        assertTrue(""""battery_level":80""" in sensors, sensors)
    }

    // Catches sensor, automation and entertainment writes sent to the wrong type or field (spec: MotionPut
    // sensitivity {sensitivity}, BehaviorInstancePut enabled, EntertainmentConfigurationPut action).
    @Test
    fun sensorAutomationAndEntertainmentWrites() = realTimeTest {
        val client = home.connect()

        client.callTool("set_sensor", mapOf("sensor" to "motion-1", "sensitivity" to 3)).assertOk()
        client.callTool("set_sensor", mapOf("sensor" to "ll-1", "sensitivity" to 3)).assertRefused("only motion")
        client.callTool("set_sensor", mapOf("sensor" to "light-1", "enabled" to false)).assertRefused("not a sensor")
        val disableConfirmed = mapOf("automation" to "wake up", "enabled" to false, "confirm" to true)
        client.callTool("set_automation_enabled", disableConfirmed).assertOk()
        client.callTool("stop_entertainment", mapOf("area" to "TV")).assertOk()

        val (sensor, automation, entertainment) = home.writes()
        assertEquals("/clip/v2/resource/motion/motion-1", sensor.url.encodedPath)
        assertBody("""{"sensitivity":{"sensitivity":3}}""", sensor)
        assertEquals("/clip/v2/resource/behavior_instance/bi-1", automation.url.encodedPath)
        assertBody("""{"enabled":false}""", automation)
        assertBody("""{"action":"stop"}""", entertainment)
    }

    // Catches the generic update forwarding misspelt fields (dropped by lenient decoding, so nothing changes) or
    // writing administration types without the server's opt-in.
    @Test
    fun genericUpdateIsCheckedAndGated() = realTimeTest {
        val client = home.connect()
        val confirm = mapOf("confirm" to true)

        client.callTool(
            "update_resource",
            mapOf("type" to "light", "id" to "light-1", "body" to mapOf("brightnes" to 1)) + confirm
        )
            .assertRefused("brightnes")
        client.callTool(
            "update_resource",
            mapOf(
                "type" to "zigbee_connectivity",
                "id" to "zc-1",
                "body" to mapOf("channel" to mapOf("value" to "channel_25"))
            ) + confirm
        )
            .assertRefused("administration")
        client.callTool(
            "update_resource",
            mapOf("type" to "light", "id" to "light-1", "body" to mapOf("on" to mapOf("on" to true)))
        )
            .assertRefused("confirm")
        assertTrue(home.writes().isEmpty())

        client.callTool(
            "update_resource",
            mapOf("type" to "light", "id" to "light-1", "body" to mapOf("on" to mapOf("on" to true))) + confirm
        )
            .assertOk()
        assertBody("""{"on":{"on":true}}""", home.writes().single())
    }

    // Catches create_resource skipping the strict body check or posting to the wrong collection (spec: SmartScenePost).
    @Test
    fun createResourcePostsCheckedBodies() = realTimeTest {
        val client = home.connect()

        client.callTool(
            "create_resource",
            mapOf("type" to "smart_scene", "body" to mapOf("metadata" to mapOf("name" to "Day")), "confirm" to true)
        )
            .assertOk()
        client.callTool(
            "create_resource",
            mapOf("type" to "smart_scene", "body" to mapOf("nmae" to "Day"), "confirm" to true)
        )
            .assertRefused("nmae")
        client.callTool(
            "create_resource",
            mapOf("type" to "light", "body" to mapOf("on" to mapOf("on" to true)), "confirm" to true)
        )
            .assertRefused()

        val post = home.writes().single()
        assertEquals("/clip/v2/resource/smart_scene", post.url.encodedPath)
        assertBody("""{"metadata":{"name":"Day"}}""", post)
    }

    // Catches the administration opt-in not reaching the generic update.
    @Test
    fun administrationTypesAreWritableWhenAllowed() = realTimeTest {
        val admin = McpHarness(HueMcpOptions(allowAdministration = true))

        admin.connect().callTool(
            "update_resource",
            mapOf(
                "type" to "zigbee_connectivity",
                "id" to "zc-1",
                "body" to mapOf("channel" to mapOf("value" to "channel_25")),
                "confirm" to true
            ),
        ).assertOk()
        assertEquals("/clip/v2/resource/zigbee_connectivity/zc-1", admin.writes().single().url.encodedPath)
    }
}
