package io.openhue.kmp.testing

import io.ktor.http.HttpMethod
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueClient
import io.openhue.kmp.applicationId
import io.openhue.kmp.events.HueEvent
import io.openhue.kmp.events.events
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.EntertainmentConfigurationAction
import io.openhue.kmp.model.EntertainmentConfigurationGet
import io.openhue.kmp.model.EntertainmentConfigurationPut
import io.openhue.kmp.model.EntertainmentConfigurationStatus
import io.openhue.kmp.model.EventType
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.ResourceIdentifier
import io.openhue.kmp.model.ResourceIdentifierRtype
import io.openhue.kmp.model.ScenePost
import io.openhue.kmp.model.SceneMetadata
import io.openhue.kmp.pair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds

class FakeHueBridgeTest {
    // No kotlinx-coroutines-test in this module; the fake engine never delays, so wall-clock time is fine.
    private fun fake(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10.seconds, block) }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    // The shape of a recorded light (fixtures 1978688000/light.json), trimmed to the fields under test.
    private val light = json(
        """{"id":"00000000-0000-4000-8000-0000000000a0","type":"light","id_v1":"/lights/31",
           "owner":{"rid":"00000000-0000-4000-8000-00000000009e","rtype":"device"},
           "on":{"on":false},"dimming":{"brightness":20.16,"min_dim_level":0.2}}""",
    )

    private fun scene(id: String, name: String) = json(
        """{"id":"$id","type":"scene","metadata":{"name":"$name"},
           "group":{"rid":"00000000-0000-4000-8000-0000000000b0","rtype":"room"},"actions":[]}""",
    )

    // Catches a PUT that replaces the stored resource or merges only top-level keys, losing `min_dim_level`.
    @Test
    fun putMergesIntoStoredResource() = fake {
        val bridge = FakeHueBridge(listOf(light))
        bridge.client().use { client ->
            val result = client.lights.update(light.id, LightPut(dimming = Dimming(brightness = 50.0)))
            assertEquals(listOf(ResourceIdentifier(light.id, ResourceIdentifierRtype.Light)), result.data)

            val stored = client.lights.get(light.id)
            assertEquals(50.0, stored.dimming?.brightness)
            assertEquals(0.2, stored.dimming?.minDimLevel)
            assertEquals(false, stored.on?.on)
            assertEquals("/lights/31", stored.idV1)
        }
        assertEquals(listOf(HttpMethod.Put, HttpMethod.Get), bridge.requests.map { it.method })
    }

    // Catches a DELETE that answers success but leaves the resource in the store.
    @Test
    fun deleteRemoves() = fake {
        val kept = "00000000-0000-4000-8000-0000000000c1"
        val gone = "00000000-0000-4000-8000-0000000000c2"
        val bridge = FakeHueBridge(listOf(scene(kept, "Read"), scene(gone, "Relax")))
        bridge.client().use { client ->
            val result = client.scenes.delete(gone)
            assertEquals(listOf(ResourceIdentifier(gone, ResourceIdentifierRtype("scene"))), result.data)

            assertEquals(listOf(kept), client.scenes.list().map { it.id })
            assertEquals(404, assertFailsWith<HueApiException> { client.scenes.get(gone) }.status)
        }
    }

    // Catches a POST that reuses an id (or the body's) instead of minting one, or that drops the posted fields.
    @Test
    fun postCreatesWithFreshId() = fake {
        val existing = "00000000-0000-4000-8000-0000000000c1"
        val bridge = FakeHueBridge(listOf(scene(existing, "Read")))
        bridge.client().use { client ->
            val body = ScenePost(
                metadata = SceneMetadata(name = "Night"),
                group = ResourceIdentifier("00000000-0000-4000-8000-0000000000b0", ResourceIdentifierRtype.Room),
                actions = emptyList(),
            )
            val first = client.scenes.create(body).data.single()
            val second = client.scenes.create(body).data.single()
            assertEquals(ResourceIdentifierRtype("scene"), first.rtype)
            assertNotEquals(first.rid, second.rid)
            assertNotEquals(existing, first.rid)

            val created = client.scenes.get(first.rid)
            assertEquals("Night", created.metadata?.name)
            assertEquals(3, client.scenes.list().size)
        }
    }

    // Catches an eventstream served to a revoked key: the class promises 403 for it, so a test of revoked-key handling
    // in `events()` would pass against the fake and fail against a real bridge.
    @Test
    fun revokedKeyIsRefusedByTheEventstream() = fake {
        val bridge = FakeHueBridge(listOf(light))
        bridge.client().use { client ->
            bridge.revokeKeys()

            val error = assertFailsWith<HueApiException> { client.events().first() }

            assertEquals(403, error.status)
        }
    }

    // Catches a fake that does not serve the eventstream, or frames a batch other than as a one-element `data:` array.
    @Test
    fun emittedBatchReachesEvents() = fake {
        val bridge = FakeHueBridge(listOf(light))
        bridge.client().use { client ->
            val received = async { client.events().first() }
            bridge.emit(
                json(
                    """{"creationtime":"2023-09-27T08:04:31Z","id":"00000000-0000-4000-8000-0000000000e1",
                       "type":"update","data":[{"id":"${light.id}","id_v1":"/lights/31","on":{"on":true},
                       "owner":{"rid":"00000000-0000-4000-8000-00000000009e","rtype":"device"},"type":"light"}]}""",
                ),
            )

            val batch = assertIs<HueEvent.Batch>(received.await())
            assertEquals("00000000-0000-4000-8000-0000000000e1", batch.id)
            assertEquals(EventType.Update, batch.type)
            val resource = assertIs<LightGet>(batch.resources.single())
            assertEquals(light.id, resource.id)
            assertEquals(true, resource.on?.on)
        }
    }

    private val areaId = "00000000-0000-4000-8000-000000000193"

    // The shape of a recorded area (fixtures 1978688000/entertainment_configuration.json), trimmed.
    private fun area(status: String, streamer: String? = null) = json(
        """{"id":"$areaId","type":"entertainment_configuration","status":"$status",
           "configuration_type":"monitor","channels":[]""" +
            (streamer?.let { ""","active_streamer":{"rid":"$it","rtype":"auth_v1"}""" } ?: "") + "}",
    )

    private val JsonObject.streamer: String?
        get() = (get("active_streamer") as? JsonObject)?.getValue("rid")?.jsonPrimitive?.content

    private fun action(action: EntertainmentConfigurationAction) = EntertainmentConfigurationPut(action = action)

    // Catches a fake that stores `action` as a field instead of starting the stream, or names someone else the owner.
    // Expected: the CLIP v2 reference's `status` and `active_streamer` (an auth_v1 rid) semantics.
    @Test
    fun startMakesCallerTheStreamerAndStopEndsIt() = fake {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        bridge.client().use { client ->
            client.entertainmentConfigurations.update(areaId, action(EntertainmentConfigurationAction.Start))
            assertEquals(EntertainmentConfigurationStatus.Active, client.entertainmentConfigurations.get(areaId).status)
            assertEquals(client.applicationId(), bridge.resource(areaId)?.streamer)
            assertEquals(null, bridge.resource(areaId)?.get("action"))

            client.entertainmentConfigurations.update(areaId, action(EntertainmentConfigurationAction.Stop))
            assertEquals(
                EntertainmentConfigurationStatus.Inactive,
                client.entertainmentConfigurations.get(areaId).status
            )
            assertEquals(null, bridge.resource(areaId)?.streamer)
        }
    }

    // Catches a fake that lets `start` steal an active stream. The reference: writing start when it is already active
    // "does not change the ownership".
    @Test
    fun startOnActiveAreaKeepsOwner() = fake {
        val other = "00000000-0000-4000-8000-0000000000f1"
        val bridge = FakeHueBridge(listOf(area("active", other)))
        bridge.client().use { client ->
            client.entertainmentConfigurations.update(areaId, action(EntertainmentConfigurationAction.Start))
            assertEquals(other, bridge.resource(areaId)?.streamer)
        }
    }

    // Catches a fake whose `endStream` changes the store but tells no event stream, so a session never learns of it.
    @Test
    fun endStreamEmitsInactiveUpdate() = fake {
        val bridge = FakeHueBridge(listOf(area("active", "00000000-0000-4000-8000-0000000000f1")))
        bridge.client().use { client ->
            val received = async { client.events().take(2).toList() }
            // emit waits for the stream to open; endStream only tells streams already open.
            bridge.emit(json("""{"creationtime":"2026-01-01T00:00:00Z","id":"e0","type":"update","data":[]}"""))
            bridge.endStream(areaId)

            val batch = assertIs<HueEvent.Batch>(received.await().last())
            val update = assertIs<EntertainmentConfigurationGet>(batch.resources.single())
            assertEquals(areaId, update.id)
            assertEquals(EntertainmentConfigurationStatus.Inactive, update.status)
        }
    }

    // Catches pairing keys that cannot work as a DTLS PSK (a client key must be 32 hex digits), and one application id
    // shared by every key.
    @Test
    fun pairedKeysHaveHexClientKeyAndOwnApplicationId() = fake {
        val bridge = FakeHueBridge()
        bridge.pressLinkButton()
        val address = BridgeAddress(bridge.host, bridgeId = bridge.bridgeId)
        val credentials = pair(address, "test#fake") { engine = bridge.engine }

        assertEquals(true, credentials.clientKey?.matches(Regex("[0-9a-f]{32}")))
        val pairedId = HueClient(address, credentials.appKey, bridge.engine).use { it.applicationId() }
        assertNotEquals(bridge.applicationId, pairedId)
        assertEquals(bridge.applicationId, bridge.client().use { it.applicationId() })
    }

    private val JsonObject.id: String get() = getValue("id").jsonPrimitive.content
}
