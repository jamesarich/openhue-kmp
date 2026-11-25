package io.openhue.kmp.color

import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.LightColorGamut
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Converts the colors people name into the CIE 1931 `xy` the bridge takes. Only chromaticity is converted: how bright
 * a light shines is its `dimming`, so `#800000` and `#ff0000` are the same `xy`.
 */
public object HueColor {
    /** Color names [named] knows, each a fully saturated hue as a light renders it, plus `white`. */
    public val names: Set<String> get() = NAMED.keys

    /** The `xy` of a color [name] from [names], ignoring case, spaces, `-` and `_`; `null` for an unknown name. */
    public fun named(name: String): GamutPosition? =
        NAMED[name.lowercase().filterNot { it == ' ' || it == '-' || it == '_' }]?.let(::fromHex)

    /** The `xy` of an sRGB hex color: `#rrggbb` or `#rgb`, the `#` optional. Black has no chromaticity: refused. */
    public fun fromHex(hex: String): GamutPosition {
        val digits = hex.removePrefix("#")
        val full = when (digits.length) {
            SHORT_HEX -> digits.map { "$it$it" }.joinToString("")
            LONG_HEX -> digits
            else -> throw IllegalArgumentException("a hex color is #rrggbb or #rgb, not \"$hex\"")
        }
        val value = full.takeIf { it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
            ?.toIntOrNull(HEX_RADIX)
            ?: throw IllegalArgumentException("\"$hex\" is not a hex color")
        return fromRgb(value shr RED_SHIFT and BYTE, value shr GREEN_SHIFT and BYTE, value and BYTE)
    }

    /** The `xy` of an sRGB color, each channel from 0 to 255. Black has no chromaticity: refused. */
    public fun fromRgb(red: Int, green: Int, blue: Int): GamutPosition {
        require(red in 0..BYTE && green in 0..BYTE && blue in 0..BYTE) { "RGB channels are from 0 to 255" }
        val r = linear(red)
        val g = linear(green)
        val b = linear(blue)
        // IEC 61966-2-1 sRGB to CIE XYZ, D65.
        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b
        val sum = x + y + z
        require(sum > 0.0) { "black has no color: turn the light off or lower its brightness instead" }
        return GamutPosition(x = round(x / sum), y = round(y / sum))
    }

    /**
     * [xy] moved into [gamut], the triangle of colors a light can show: unchanged when inside, else the closest point
     * on the triangle's edge. A gamut missing a corner leaves [xy] unchanged.
     */
    public fun clampToGamut(xy: GamutPosition, gamut: LightColorGamut): GamutPosition {
        val red = gamut.red?.point() ?: return xy
        val green = gamut.green?.point() ?: return xy
        val blue = gamut.blue?.point() ?: return xy
        val p = xy.point() ?: return xy
        if (inside(p, red, green, blue)) return xy
        val closest =
            listOf(closestOnSegment(p, red, green), closestOnSegment(p, green, blue), closestOnSegment(p, blue, red))
                .minBy { distanceSquared(it, p) }
        return GamutPosition(x = round(closest.x), y = round(closest.y))
    }

    /** Mirek, the bridge's color temperature unit, for [kelvin]. */
    public fun kelvinToMirek(kelvin: Int): Int {
        require(kelvin > 0) { "kelvin must be positive" }
        return (MIREK_PER_KELVIN / kelvin).roundToInt()
    }

    /** Kelvin for [mirek]. */
    public fun mirekToKelvin(mirek: Int): Int {
        require(mirek > 0) { "mirek must be positive" }
        return (MIREK_PER_KELVIN / mirek).roundToInt()
    }

    private fun linear(channel: Int): Double {
        val c = channel / BYTE.toDouble()
        return if (c <= SRGB_LINEAR_LIMIT) c / SRGB_LINEAR_SLOPE else ((c + SRGB_OFFSET) / (1 + SRGB_OFFSET)).pow(
            SRGB_GAMMA
        )
    }

    private fun round(value: Double): Double = (value * PRECISION).roundToLong() / PRECISION

    private class Point(val x: Double, val y: Double)

    private fun GamutPosition.point(): Point? {
        val px = x ?: return null
        val py = y ?: return null
        return Point(px, py)
    }

    private fun cross(o: Point, a: Point, b: Point) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    private fun inside(p: Point, a: Point, b: Point, c: Point): Boolean {
        val d1 = cross(a, b, p)
        val d2 = cross(b, c, p)
        val d3 = cross(c, a, p)
        val hasNegative = d1 < 0 || d2 < 0 || d3 < 0
        val hasPositive = d1 > 0 || d2 > 0 || d3 > 0
        return !(hasNegative && hasPositive)
    }

    private fun closestOnSegment(p: Point, a: Point, b: Point): Point {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0.0) return a
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquared).coerceIn(0.0, 1.0)
        return Point(a.x + t * dx, a.y + t * dy)
    }

    private fun distanceSquared(a: Point, b: Point): Double = (a.x - b.x).pow(2) + (a.y - b.y).pow(2)

    private val NAMED = mapOf(
        "red" to "#ff0000",
        "orange" to "#ff7f00",
        "amber" to "#ffbf00",
        "yellow" to "#ffff00",
        "lime" to "#bfff00",
        "green" to "#00ff00",
        "mint" to "#00ff7f",
        "cyan" to "#00ffff",
        "sky" to "#007fff",
        "blue" to "#0000ff",
        "indigo" to "#4000ff",
        "violet" to "#7f00ff",
        "purple" to "#a000ff",
        "magenta" to "#ff00ff",
        "pink" to "#ff60c0",
        "rose" to "#ff0060",
        "white" to "#ffffff",
    )

    private const val SHORT_HEX = 3
    private const val LONG_HEX = 6
    private const val HEX_RADIX = 16
    private const val BYTE = 0xff
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val SRGB_LINEAR_LIMIT = 0.04045
    private const val SRGB_LINEAR_SLOPE = 12.92
    private const val SRGB_OFFSET = 0.055
    private const val SRGB_GAMMA = 2.4
    private const val PRECISION = 10_000.0
    private const val MIREK_PER_KELVIN = 1_000_000.0
}
