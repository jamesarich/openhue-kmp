package io.openhue.kmp

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.LightColor
import io.openhue.kmp.model.LightColorGamut
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.ResourceIdentifier
import io.openhue.kmp.model.ResourceIdentifierRtype
import io.openhue.kmp.model.RoomGet
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HueHomeTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val bodies = mutableListOf<String>()

    /** Serves `{"errors":[],"data":[...]}` for each "METHOD path" in [routes]; anything else gets a 404. */
    private fun home(routes: Map<String, String>): HueHome {
        val engine = MockEngine { request ->
            requests += request
            bodies += request.body.toByteArray().decodeToString()
            val data = routes["${request.method.value} ${request.url.encodedPath}"]
            if (data == null) {
                respond(
                    """{"errors":[{"description":"resource not found"}],"data":[]}""",
                    HttpStatusCode.NotFound,
                    json
                )
            } else {
                respond("""{"errors":[],"data":[$data]}""", headers = json)
            }
        }
        return HueHome(HueClient(BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef"), "test-app-key", engine))
    }

    private val json = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    private val written = """{"rid":"x","rtype":"light"}"""

    private fun writes() = requests.indices.filter { requests[it].method != HttpMethod.Get }
        .map { "${requests[it].method.value} ${requests[it].url.encodedPath} ${bodies[it]}" }

    // Catches a toggle that always writes the same value, or writes the light's current state back.
    @Test
    fun toggleWritesInverse() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/light/on" to """{"id":"on","type":"light","on":{"on":true}}""",
                "GET /clip/v2/resource/light/off" to """{"id":"off","type":"light","on":{"on":false}}""",
                "PUT /clip/v2/resource/light/on" to written,
                "PUT /clip/v2/resource/light/off" to written,
            ),
        )

        home.toggle("on")
        home.toggle("off")

        assertEquals(
            listOf(
                """PUT /clip/v2/resource/light/on {"on":{"on":false}}""",
                """PUT /clip/v2/resource/light/off {"on":{"on":true}}""",
            ),
            writes(),
        )
    }

    // Catches treating a light with no `on` state (Get models decode absent fields as null) as off, which would
    // switch it on.
    @Test
    fun toggleOnUnknownStateThrows() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/light/x" to """{"id":"x","type":"light"}""",
                "PUT /clip/v2/resource/light/x" to written,
            ),
        )

        assertFailsWith<IllegalStateException> { home.toggle("x") }
        assertEquals(emptyList(), writes())
    }

    // Catches a range check that is missing, exclusive at the spec's bounds (`Brightness`: minimum 0, maximum 100),
    // or writes something other than `dimming.brightness`.
    @Test
    fun setBrightnessRejectsOutOfRange() = runTest {
        val home = home(mapOf("PUT /clip/v2/resource/light/x" to written))

        for (percent in listOf(-0.1, 100.1)) {
            assertFailsWith<IllegalArgumentException>("$percent") { home.setBrightness("x", percent) }
        }
        assertTrue(requests.isEmpty())

        home.setBrightness("x", 0.0)
        home.setBrightness("x", 100.0)

        assertEquals(
            listOf(
                """PUT /clip/v2/resource/light/x {"dimming":{"brightness":0.0}}""",
                """PUT /clip/v2/resource/light/x {"dimming":{"brightness":100.0}}""",
            ),
            writes(),
        )
    }

    // Catches recalling a scene with the wrong action (`static` or `dynamic_palette`), on the wrong path, or with
    // extra fields that would override the scene's own duration or brightness.
    @Test
    fun activateSceneSendsRecallActive() = runTest {
        val home = home(mapOf("PUT /clip/v2/resource/scene/s" to """{"rid":"s","rtype":"scene"}"""))

        home.activateScene("s")

        assertEquals(listOf("""PUT /clip/v2/resource/scene/s {"recall":{"action":"active"}}"""), writes())
    }

    // Catches `bridge()` failing with a bare NoSuchElementException ("List is empty.") instead of the
    // IllegalStateException its KDoc documents when the bridge lists no bridge resource.
    @Test
    fun bridgeWithNoBridgeResourceThrowsIllegalState() = runTest {
        val home = home(mapOf("GET /clip/v2/resource/bridge" to ""))

        assertFailsWith<IllegalStateException> { home.bridge() }
    }

    // Catches reading a room's children as lights (they are devices), using the room's grouped_light service, or
    // returning lights of devices outside the room.
    @Test
    fun lightsInResolvesDeviceServices() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/device" to listOf(
                    """{"id":"d1","type":"device","services":[{"rid":"l1","rtype":"light"},{"rid":"z1","rtype":"zigbee_connectivity"}]}""",
                    """{"id":"d2","type":"device","services":[{"rid":"l2","rtype":"light"},{"rid":"l3","rtype":"light"}]}""",
                    """{"id":"d3","type":"device","services":[{"rid":"l4","rtype":"light"}]}""",
                ).joinToString(","),
                "GET /clip/v2/resource/light" to listOf("l4", "l3", "l2", "l1", "g1")
                    .joinToString(",") { """{"id":"$it","type":"light","on":{"on":false}}""" },
            ),
        )
        val room = RoomGet(
            type = "room",
            id = "r1",
            children = listOf(
                ResourceIdentifier("d1", ResourceIdentifierRtype.Device),
                ResourceIdentifier("d2", ResourceIdentifierRtype.Device),
            ),
            services = listOf(ResourceIdentifier("g1", ResourceIdentifierRtype.GroupedLight)),
        )

        val lights = home.lightsIn(room)

        assertEquals(listOf("l1", "l2", "l3"), lights.map { it.id })
    }

    // Catches a zone passed to `lightsIn` silently yielding nothing: `zones()` returns `RoomGet` too, but a zone's
    // children are lights, not devices (every child in the recorded fixtures/1978688000/zone.json is a `light`).
    @Test
    fun lightsInResolvesZoneLights() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/device" to "",
                "GET /clip/v2/resource/light" to listOf("l1", "l2", "l3")
                    .joinToString(",") { """{"id":"$it","type":"light","on":{"on":false}}""" },
            ),
        )
        val zone = RoomGet(
            type = "zone",
            id = "z1",
            children = listOf(
                ResourceIdentifier("l3", ResourceIdentifierRtype.Light),
                ResourceIdentifier("l1", ResourceIdentifierRtype.Light),
            ),
            services = listOf(ResourceIdentifier("g1", ResourceIdentifierRtype.GroupedLight)),
        )

        assertEquals(listOf("l3", "l1"), home.lightsIn(zone).map { it.id })
    }

    // Catches turnOn, turnOff, setColor (with and without gamut clamping) or setColorTemperature writing wrong paths
    // or fields.
    @Test
    fun lightConvenienceWritesSendExpectedPayloads() = runTest {
        val home = home(mapOf("PUT /clip/v2/resource/light/l1" to written))
        val gamut = LightColorGamut(
            red = GamutPosition(x = 0.6915, y = 0.3083),
            green = GamutPosition(x = 0.17, y = 0.7),
            blue = GamutPosition(x = 0.1532, y = 0.0475),
        )
        val light = LightGet(type = "light", id = "l1", color = LightColor(gamut = gamut))
        val outside = GamutPosition(x = 0.5, y = 0.6)
        val clamped = HueColor.clampToGamut(outside, gamut)

        home.turnOn("l1")
        home.turnOff("l1")
        home.setColor("l1", outside)
        home.setColor(light, outside)
        home.setColorTemperature("l1", 2700)

        assertEquals(
            listOf(
                """PUT /clip/v2/resource/light/l1 {"on":{"on":true}}""",
                """PUT /clip/v2/resource/light/l1 {"on":{"on":false}}""",
                """PUT /clip/v2/resource/light/l1 {"color":{"xy":{"x":0.5,"y":0.6}}}""",
                """PUT /clip/v2/resource/light/l1 {"color":{"xy":{"x":${clamped.x},"y":${clamped.y}}}}""",
                """PUT /clip/v2/resource/light/l1 {"color_temperature":{"mirek":370}}""",
            ),
            writes(),
        )
    }

    // Catches room helpers resolving the wrong service type, inverting toggleRoom wrongly, or skipping brightness
    // bounds.
    @Test
    fun roomControlHelpersTargetGroupedLightService() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/grouped_light/g1" to """{"id":"g1","type":"grouped_light","on":{"on":true}}""",
                "PUT /clip/v2/resource/grouped_light/g1" to """{"rid":"g1","rtype":"grouped_light"}""",
            ),
        )
        val room = RoomGet(
            type = "room",
            id = "r1",
            services = listOf(ResourceIdentifier("g1", ResourceIdentifierRtype.GroupedLight)),
        )
        val bareRoom = RoomGet(type = "room", id = "r2")

        assertEquals("g1", home.groupedLightId(room))
        assertNull(home.groupedLightId(bareRoom))

        home.setRoomOn(room, true)
        home.toggleRoom(room)
        home.setRoomBrightness(room, 60.0)

        assertFailsWith<IllegalStateException> { home.setRoomOn(bareRoom, false) }
        assertFailsWith<IllegalArgumentException> { home.setRoomBrightness(room, 101.0) }

        assertEquals(
            listOf(
                """PUT /clip/v2/resource/grouped_light/g1 {"on":{"on":true}}""",
                """PUT /clip/v2/resource/grouped_light/g1 {"on":{"on":false}}""",
                """PUT /clip/v2/resource/grouped_light/g1 {"dimming":{"brightness":60.0}}""",
            ),
            writes(),
        )
    }

    // Catches case-sensitive name lookups or lookups reading the wrong resource collection.
    @Test
    fun byNameLookupsMatchIgnoringCase() = runTest {
        val home = home(
            mapOf(
                "GET /clip/v2/resource/light" to """{"id":"l1","type":"light","metadata":{"name":"Desk Lamp"}}""",
                "GET /clip/v2/resource/room" to """{"id":"r1","type":"room","metadata":{"name":"Kitchen"}}""",
                "GET /clip/v2/resource/zone" to """{"id":"z1","type":"zone","metadata":{"name":"Downstairs"}}""",
                "GET /clip/v2/resource/scene" to """{"id":"s1","type":"scene","metadata":{"name":"Relax"}}""",
            ),
        )

        assertEquals("l1", home.lightByName("desk lamp")?.id)
        assertNull(home.lightByName("missing"))
        assertEquals("r1", home.roomByName("KITCHEN")?.id)
        assertEquals("z1", home.zoneByName("downstairs")?.id)
        assertEquals("s1", home.sceneByName("relax")?.id)
    }
}
