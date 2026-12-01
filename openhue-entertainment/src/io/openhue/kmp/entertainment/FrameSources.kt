package io.openhue.kmp.entertainment

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** An RGB color, each component in 0..1. */
public data class Rgb(public val red: Double, public val green: Double, public val blue: Double) {
    init {
        require(red in 0.0..1.0 && green in 0.0..1.0 && blue in 0.0..1.0) { "RGB components must be in 0..1" }
    }
}

/**
 * Built-in [FrameSource]s. None flashes: the effects need a period of at least [MIN_PERIOD], because fast flashing
 * can trigger seizures.
 */
public object FrameSources {
    /** The shortest period an effect accepts. */
    public val MIN_PERIOD: Duration = 1.seconds

    /** Every channel shows [color] for as long as the source plays. */
    public fun solid(color: Rgb): FrameSource =
        FrameSource { frame, _ -> frame.setAll(color.red, color.green, color.blue) }

    /** Each channel shows its own color from [colors], keyed by [EntertainmentChannel.id]; others stay as they were. */
    public fun perChannel(colors: Map<Int, Rgb>): FrameSource {
        val fixed = colors.toMap()
        return FrameSource { frame, _ -> fixed.forEach { (id, c) -> frame.set(id, c.red, c.green, c.blue) } }
    }

    /**
     * Cycles through the hues, one lap per [period]. With [spread] above 0 the hue also shifts with a channel's
     * left-to-right position, so a rainbow travels across the room: [spread] is the fraction of a lap between the
     * leftmost (x = -1) and the rightmost (x = 1) channel. [saturation] and [brightness] are in 0..1.
     */
    public fun colorCycle(
        period: Duration,
        spread: Double = 0.0,
        saturation: Double = 1.0,
        brightness: Double = 1.0,
    ): FrameSource {
        requirePeriod(period)
        require(saturation in 0.0..1.0 && brightness in 0.0..1.0) { "saturation and brightness must be in 0..1" }
        require(spread.isFinite()) { "spread must be finite" }
        return FrameSource { frame, elapsed ->
            val lap = elapsed / period
            for (channel in frame.channels) {
                val rgb = hsvToRgb(lap + spread * (channel.x + 1.0) / 2.0, saturation, brightness)
                frame.set(channel.id, rgb.red, rgb.green, rgb.blue)
            }
        }
    }

    /**
     * Fades every channel's [color] in and out smoothly, one breath per [period]. It starts dark, is brightest at half
     * a period, and never drops below [floor] (0..1) of full brightness.
     */
    public fun breathe(color: Rgb, period: Duration, floor: Double = 0.0): FrameSource {
        requirePeriod(period)
        require(floor in 0.0..1.0) { "floor must be in 0..1" }
        return FrameSource { frame, elapsed ->
            val level = floor + (1.0 - floor) * (1.0 - cos(TWO_PI * (elapsed / period))) / 2.0
            frame.setAll(color.red * level, color.green * level, color.blue * level)
        }
    }

    private fun requirePeriod(period: Duration) =
        require(period >= MIN_PERIOD) { "period must be at least $MIN_PERIOD to avoid flashing" }
}

private const val HUE_SECTORS = 6.0
private const val TWO_PI = 2.0 * PI

/** [hue] in laps (any value, wrapped into 0..1), so 0 is red, 1/3 green and 2/3 blue. */
@Suppress("MagicNumber") // The six sectors of the hue wheel.
internal fun hsvToRgb(hue: Double, saturation: Double, value: Double): Rgb {
    val h = (hue - floor(hue)) * HUE_SECTORS
    val chroma = value * saturation
    val x = chroma * (1.0 - abs(h % 2.0 - 1.0))
    val m = value - chroma
    val (r, g, b) = when (h.toInt()) {
        0 -> Triple(chroma, x, 0.0)
        1 -> Triple(x, chroma, 0.0)
        2 -> Triple(0.0, chroma, x)
        3 -> Triple(0.0, x, chroma)
        4 -> Triple(x, 0.0, chroma)
        else -> Triple(chroma, 0.0, x)
    }
    return Rgb((r + m).coerceIn(0.0, 1.0), (g + m).coerceIn(0.0, 1.0), (b + m).coerceIn(0.0, 1.0))
}
