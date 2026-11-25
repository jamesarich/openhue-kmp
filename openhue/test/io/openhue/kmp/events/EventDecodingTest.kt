package io.openhue.kmp.events

import io.openhue.kmp.model.EventType
import io.openhue.kmp.model.GroupedLightGet
import io.openhue.kmp.model.HueResource
import io.openhue.kmp.model.LightGet
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class EventDecodingTest {
    // Catches update batches decoded with required fields enforced: the bridge sends only the changed fields, so a
    // grouped_light with just `on` and `dimming` (the spec's Event.data example) and a light with just `dimming`
    // (from the spec's eventstream example) must decode with everything else null.
    @Test
    fun updateBatchWithPartialLightDecodes() {
        val data = """
            [{"creationtime":"2026-02-05T20:04:15Z","id":"7c1d96be-cf0d-4c3c-8f13-08df14b3966b","type":"update","data":[
              {"id":"f685b0df-4684-4818-8e06-9127ded032cf","id_v1":"/groups/2","type":"grouped_light","on":{"on":false},"dimming":{"brightness":0},"owner":{"rid":"8e47075a-9cdc-4765-a8e7-8de65371dd93","rtype":"room"}},
              {"dimming":{"brightness":59.68},"id":"639d878e-add1-4dca-89d5-a141ce4bd10b","id_v1":"/lights/12","owner":{"rid":"c6328005-e4dd-4470-8b4d-5408f393d4a6","rtype":"device"},"service_id":0,"type":"light"}
            ]}]
        """.trimIndent()

        val batch = decodeEventData(data).single()

        assertEquals("7c1d96be-cf0d-4c3c-8f13-08df14b3966b", batch.id)
        assertEquals(EventType.Update, batch.type)
        assertEquals("2026-02-05T20:04:15Z", batch.creationTime)
        val group = assertIs<GroupedLightGet>(batch.resources[0])
        assertEquals("f685b0df-4684-4818-8e06-9127ded032cf", group.id)
        assertEquals(false, group.on?.on)
        assertEquals(0.0, group.dimming?.brightness)
        assertNull(group.alert)
        val light = assertIs<LightGet>(batch.resources[1])
        assertEquals("639d878e-add1-4dca-89d5-a141ce4bd10b", light.id)
        assertEquals(59.68, light.dimming?.brightness)
        assertNull(light.on)
        assertNull(light.metadata)
    }

    // Catches an add batch failing as a whole when it carries a resource type the spec does not know
    // (`switch_input_configuration`, which newer bridges send): it must decode to Unknown and keep its siblings.
    @Test
    fun addBatchWithUnknownTypeDecodes() {
        val data = """
            [{"creationtime":"2026-02-06T02:09:13Z","id":"dbcbe13e-5528-4f1e-a174-bd2da08c965d","type":"add","data":[
              {"id":"0f4b3c2a-1d5e-4f60-8a7b-9c0d1e2f3a4b","type":"switch_input_configuration","mode":"toggle"},
              {"id":"1e3d9a73-7069-40ed-a889-051763348737","id_v1":"/lights/20","on":{"on":false},"owner":{"rid":"9dcb0171-4b4f-4c47-874f-6b56bde667a0","rtype":"device"},"service_id":0,"type":"light"}
            ]}]
        """.trimIndent()

        val batch = decodeEventData(data).single()

        assertEquals(EventType.Add, batch.type)
        val unknown = assertIs<HueResource.Unknown>(batch.resources[0])
        assertEquals("switch_input_configuration", unknown.type)
        assertEquals(JsonPrimitive("toggle"), unknown.json["mode"])
        val light = assertIs<LightGet>(batch.resources[1])
        assertEquals(false, light.on?.on)
    }
}
