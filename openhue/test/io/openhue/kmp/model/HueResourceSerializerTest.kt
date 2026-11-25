package io.openhue.kmp.model

import io.openhue.kmp.HueJson
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HueResourceSerializerTest {
    private val light =
        """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light",""" +
            """"owner":{"rid":"0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d","rtype":"device"},"on":{"on":true}}"""
    private val clip = """{"type":"clip","id":"y","foo":1}"""
    private val room =
        """{"id":"5d6e7f80-9a0b-4c1d-8e2f-3a4b5c6d7e8f","type":"room",""" +
            """"children":[{"rid":"0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d","rtype":"device"}],""" +
            """"services":[],"metadata":{"name":"Living room","archetype":"living_room"}}"""

    // Catches: the `type` discriminator not mapped to the resource's Get model (spec: `/clip/v2/resource/light`
    // returns `LightGet`), or `HueResource` not wired to its serializer.
    @Test
    fun knownTypeDecodesToModel() {
        val resource = HueJson.decodeFromString<HueResource>(light)

        val decoded = assertIs<LightGet>(resource)
        assertEquals("3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6", decoded.id)
        assertEquals("light", decoded.type)
        assertEquals(true, decoded.on?.on)
    }

    // Catches: a resource type newer than the spec (the bridge already returns `clip`) failing the whole list, or
    // decoding to something that drops its payload.
    @Test
    fun unknownTypeKeepsJsonAndSiblingsDecode() {
        val resources = HueJson.decodeFromString<List<HueResource>>("[$light,$clip,$room]")

        assertEquals(3, resources.size)
        assertIs<LightGet>(resources[0])
        val unknown = assertIs<HueResource.Unknown>(resources[1])
        assertEquals("clip", unknown.type)
        assertEquals("y", unknown.id)
        assertEquals(JsonPrimitive(1), unknown.json["foo"])
        assertEquals(HueJson.parseToJsonElement(clip).jsonObject, unknown.json)
        val decodedRoom = assertIs<RoomGet>(resources[2])
        assertEquals("Living room", decodedRoom.metadata?.name)
    }

    // Catches: one resource of a known type whose field has another shape than the spec says (as firmware 1978688000
    // did with `behavior_instance.dependees`) failing the whole `/clip/v2/resource` list or event batch. Spec: `On.on`
    // is a boolean.
    @Test
    fun knownTypeWithUnexpectedShapeKeepsJsonAndSiblingsDecode() {
        val odd = """{"id":"x","type":"light","on":{"on":"yes"}}"""

        val resources = HueJson.decodeFromString<List<HueResource>>("[$light,$odd,$room]")

        assertIs<LightGet>(resources[0])
        val unknown = assertIs<HueResource.Unknown>(resources[1])
        assertEquals("light", unknown.type)
        assertEquals("x", unknown.id)
        assertEquals(HueJson.parseToJsonElement(odd).jsonObject, unknown.json)
        assertIs<RoomGet>(resources[2])
    }
}
