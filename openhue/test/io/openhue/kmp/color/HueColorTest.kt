package io.openhue.kmp.color

import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.LightColorGamut
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Gamut C, from Philips' "Color conversion formulas RGB to XY and back" for current color bulbs.
private val GAMUT_C = LightColorGamut(
    red = GamutPosition(x = 0.6915, y = 0.3083),
    green = GamutPosition(x = 0.17, y = 0.7),
    blue = GamutPosition(x = 0.1532, y = 0.0475),
)

private fun assertXy(expectedX: Double, expectedY: Double, actual: GamutPosition, tolerance: Double = 1e-3) {
    val x = actual.x ?: error("no x")
    val y = actual.y ?: error("no y")
    assertTrue(abs(x - expectedX) < tolerance && abs(y - expectedY) < tolerance, "got $actual")
}

class HueColorTest {
    // Catches a wrong matrix, companding or normalisation: the sRGB primaries and white point are defined by
    // IEC 61966-2-1 as these chromaticities.
    @Test
    fun srgbPrimariesAndWhiteHaveTheirStandardChromaticities() {
        assertXy(0.64, 0.33, HueColor.fromHex("#ff0000"))
        assertXy(0.30, 0.60, HueColor.fromHex("#00ff00"))
        assertXy(0.15, 0.06, HueColor.fromHex("#0000ff"))
        assertXy(0.3127, 0.3290, HueColor.fromHex("#ffffff"))
    }

    // Catches brightness leaking into chromaticity, or the short form expanding wrongly.
    @Test
    fun darkerAndShortFormsOfAColorShareItsXy() {
        assertEquals(HueColor.fromHex("#ff0000"), HueColor.fromHex("#800000"))
        assertEquals(HueColor.fromHex("#ff00ff"), HueColor.fromHex("f0f"))
        assertEquals(HueColor.fromHex("#ffffff"), HueColor.named("White")!!)
    }

    // Catches black or malformed input reaching the bridge as NaN or a wrong color.
    @Test
    fun blackAndMalformedColorsAreRefused() {
        assertFailsWith<IllegalArgumentException> { HueColor.fromHex("#000000") }
        assertFailsWith<IllegalArgumentException> { HueColor.fromHex("#12345") }
        assertFailsWith<IllegalArgumentException> { HueColor.fromHex("#gggggg") }
        // A sign parses as a number, and its masked bits would become some other color.
        assertFailsWith<IllegalArgumentException> { HueColor.fromHex("#-ff000") }
        assertFailsWith<IllegalArgumentException> { HueColor.fromHex("#+ff000") }
        assertFailsWith<IllegalArgumentException> { HueColor.fromRgb(256, 0, 0) }
        assertNull(HueColor.named("ultraviolet"))
    }

    // Catches a clamp that moves colors a light can already show.
    @Test
    fun aColorInsideTheGamutIsUnchanged() {
        val inside = GamutPosition(x = 0.4, y = 0.4)

        assertEquals(inside, HueColor.clampToGamut(inside, GAMUT_C))
    }

    // Catches a clamp that lands off the triangle or not at the nearest edge point: (0.5, 0.6) lies outside Gamut C
    // beyond its green-red edge (y 0.452 at x 0.5), so the result is its perpendicular foot on that edge.
    @Test
    fun aColorOutsideTheGamutMovesToTheNearestEdgePoint() {
        val outside = GamutPosition(x = 0.5, y = 0.6)
        val clamped = HueColor.clampToGamut(outside, GAMUT_C)
        val cx = clamped.x ?: error("no x")
        val cy = clamped.y ?: error("no y")

        // On the green-red edge: collinear with its ends.
        val (rx, ry) = 0.6915 to 0.3083
        val (gx, gy) = 0.17 to 0.7
        val cross = (gx - rx) * (cy - ry) - (gy - ry) * (cx - rx)
        assertTrue(abs(cross) < 1e-4, "not on the edge: $clamped")
        // Perpendicular: the move is orthogonal to the edge.
        val dot = (cx - 0.5) * (gx - rx) + (cy - 0.6) * (gy - ry)
        assertTrue(abs(dot) < 1e-4, "not the nearest point: $clamped")
    }

    // Catches kelvin and mirek swapped or truncated: mirek is one million over kelvin.
    @Test
    fun kelvinAndMirekConvert() {
        assertEquals(370, HueColor.kelvinToMirek(2700))
        assertEquals(154, HueColor.kelvinToMirek(6500))
        assertEquals(2000, HueColor.mirekToKelvin(500))
    }
}
