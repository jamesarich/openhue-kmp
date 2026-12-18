package io.openhue.kmp

import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.GroupedLightPut
import io.openhue.kmp.model.LightColorGamut
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.SupportedEffects
import kotlinx.serialization.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val TEST_GAMUT_C = LightColorGamut(
    red = GamutPosition(x = 0.6915, y = 0.3083),
    green = GamutPosition(x = 0.17, y = 0.7),
    blue = GamutPosition(x = 0.1532, y = 0.0475),
)

class LightStateBuildersTest {
    // Catches an empty lightPut populating fields by default, which would overwrite unrelated bridge state.
    @Test
    fun emptyLightPutSerializesNoFields() {
        val put = lightPut {}

        assertNull(put.on)
        assertNull(put.dimming)
        assertNull(put.color)
        assertNull(put.colorTemperature)
        assertNull(put.dynamics)
        assertNull(put.effects)
        assertEquals("{}", HueJson.encodeToString(serializer<LightPut>(), put))
    }

    // Catches lightPut mapping DSL fields onto the wrong LightPut properties or dropping gamut clamping.
    @Test
    fun lightPutSetsOnlyAssignedFieldsAndClampsColor() {
        val put = lightPut {
            on = true
            brightness = 42.5
            colorHex("#00ff00", gamut = TEST_GAMUT_C)
            colorTemperatureKelvin(2700)
            transitionDuration = 1.5.seconds
            effect = SupportedEffects.Candle
        }

        assertEquals(true, put.on?.on)
        assertEquals(42.5, put.dimming?.brightness)
        assertEquals(HueColor.clampToGamut(HueColor.fromHex("#00ff00"), TEST_GAMUT_C), put.color?.xy)
        assertEquals(370, put.colorTemperature?.mirek)
        assertEquals(1500, put.dynamics?.duration)
        assertEquals(SupportedEffects.Candle, put.effects?.effect)
    }

    // Catches colorName or colorRgb ignoring the supplied gamut or resolving the wrong xy.
    @Test
    fun lightPutSupportsColorNameAndRgbHelpers() {
        val named = lightPut { colorName("Sky") }
        val rgb = lightPut { colorRgb(0, 255, 0, gamut = TEST_GAMUT_C) }

        assertEquals(HueColor.named("sky"), named.color?.xy)
        assertEquals(HueColor.clampToGamut(HueColor.fromRgb(0, 255, 0), TEST_GAMUT_C), rgb.color?.xy)
    }

    // Catches groupedLightPut sending wrong keys or dropping dynamics duration on group updates.
    @Test
    fun groupedLightPutSerializesExpectedFields() {
        val put = groupedLightPut {
            on = false
            brightness = 20.0
            color = GamutPosition(x = 0.5, y = 0.4)
            colorTemperatureMirek = 250
            transitionDuration = 500.milliseconds
        }

        assertEquals(
            """{"on":{"on":false},"dimming":{"brightness":20.0},""" +
                """"color_temperature":{"mirek":250},"color":{"xy":{"x":0.5,"y":0.4}},""" +
                """"dynamics":{"duration":500}}""",
            HueJson.encodeToString(serializer<GroupedLightPut>(), put),
        )
    }

    // Catches invalid brightness, unknown color names, non-positive mirek/kelvin, or negative transitions escaping
    // to the bridge instead of failing fast.
    @Test
    fun buildersRejectOutOfRangeInputs() {
        assertFailsWith<IllegalArgumentException> { lightPut { brightness = -0.1 } }
        assertFailsWith<IllegalArgumentException> { lightPut { brightness = 100.1 } }
        assertFailsWith<IllegalArgumentException> { lightPut { colorName("ultraviolet") } }
        assertFailsWith<IllegalArgumentException> { lightPut { colorTemperatureMirek = 0 } }
        assertFailsWith<IllegalArgumentException> { lightPut { colorTemperatureKelvin(0) } }
        assertFailsWith<IllegalArgumentException> { lightPut { transitionDuration = (-1).seconds } }
        assertFailsWith<IllegalArgumentException> { groupedLightPut { brightness = 101.0 } }
        assertFailsWith<IllegalArgumentException> { groupedLightPut { colorTemperatureMirek = -5 } }
    }
}
