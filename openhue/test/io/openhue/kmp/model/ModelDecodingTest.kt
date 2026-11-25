package io.openhue.kmp.model

import io.openhue.kmp.HueJson
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ModelDecodingTest {
    // Catches: the free-form `identify` object (spec: `type: object`, no properties) typed so that `{}` fails or is dropped.
    @Test
    fun identifyEmptyObjectDecodes() {
        val light = HueJson.decodeFromString<LightGet>(
            """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":false},"identify":{}}""",
        )
        assertEquals(JsonObject(emptyMap()), light.identify)
    }

    // Catches: trusting the spec's `required` list, so a light without `on` or `metadata` fails to decode.
    @Test
    fun missingRequiredFieldDecodes() {
        val light = HueJson.decodeFromString<LightGet>(
            """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light",""" +
                """"owner":{"rid":"0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d","rtype":"device"}}""",
        )
        assertNull(light.on)
        assertNull(light.metadata)
    }

    // Catches: `DeviceGet.type` (spec: `enum: [device]`) emitted as an enum type instead of a plain `String`.
    @Test
    fun deviceTypeIsPlainString() {
        val device =
            HueJson.decodeFromString<DeviceGet>("""{"id":"0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d","type":"device"}""")
        assertEquals("device", device.type)
    }
}
