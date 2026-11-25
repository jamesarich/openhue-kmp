package io.openhue.kmp.model

import io.openhue.kmp.HueJson
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenEnumTest {
    // Catches: a closed enum for `LightGet.mode` (spec: normal, streaming), so a newer firmware value fails the whole light.
    @Test
    fun unknownRequiredEnumDecodes() {
        val light = HueJson.decodeFromString<LightGet>(
            """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":true},"mode":"future_mode"}""",
        )
        assertEquals("future_mode", light.mode?.value)
    }

    // Catches: an unknown `SupportedEffects` value inside `effects.status_values` failing to decode or re-encoding
    // as something other than the original string.
    @Test
    fun unknownValueInListRoundTrips() {
        val light = HueJson.decodeFromString<LightGet>(
            """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":true},""" +
                """"effects":{"status_values":["no_effect","aurora_2027"]}}""",
        )
        assertEquals(listOf("no_effect", "aurora_2027"), light.effects?.statusValues?.map { it.value })
        assertEquals(
            Json.parseToJsonElement("""{"status_values":["no_effect","aurora_2027"]}"""),
            HueJson.encodeToJsonElement(LightEffects.serializer(), light.effects!!),
        )
    }
}
