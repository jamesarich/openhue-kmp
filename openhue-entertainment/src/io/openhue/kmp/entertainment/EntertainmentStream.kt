@file:OptIn(ExperimentalAtomicApi::class)

package io.openhue.kmp.entertainment

import kotlin.concurrent.atomics.AtomicIntArray
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.roundToInt

/**
 * A channel of an entertainment configuration: the bridge-assigned [id] and its position, each axis in -1..1, where
 * [x] runs from left to right and [y] from the back of the room to the front (toward the screen).
 */
public data class EntertainmentChannel(
    public val id: Int,
    public val x: Double,
    public val y: Double,
    public val z: Double,
)

/**
 * An open Entertainment API stream. The library sends every channel's latest color 50 times a second, so a channel
 * keeps its color until it is set again. Every channel starts black. [set] is safe to call from any thread.
 */
public class EntertainmentStream internal constructor(
    /** The configuration's channels, in the order the bridge lists them. */
    override val channels: List<EntertainmentChannel>,
) : FrameSink {
    private val index = channels.withIndex().associate { (i, channel) -> channel.id to i }
    private val rgb = AtomicIntArray(channels.size * 3)

    /**
     * Sets [channel] (an [EntertainmentChannel.id]) to the RGB color [red], [green], [blue], each clamped to 0..1.
     * The bridge maps the color to each light's gamut.
     */
    override fun set(channel: Int, red: Double, green: Double, blue: Double) {
        val i = requireNotNull(index[channel]) { "no channel $channel in this entertainment configuration" }
        store(i, red, green, blue)
    }

    /** Sets every channel to the RGB color [red], [green], [blue], each clamped to 0..1. */
    override fun setAll(red: Double, green: Double, blue: Double) {
        for (i in channels.indices) store(i, red, green, blue)
    }

    /** Component [i] (channel `i / 3`, then red, green, blue) as 0..65535. */
    internal fun component(i: Int): Int = rgb.loadAt(i)

    @Suppress("MagicNumber") // Three components per channel: red, green, blue.
    private fun store(channelIndex: Int, red: Double, green: Double, blue: Double) {
        rgb.storeAt(channelIndex * 3, red.to16Bit())
        rgb.storeAt(channelIndex * 3 + 1, green.to16Bit())
        rgb.storeAt(channelIndex * 3 + 2, blue.to16Bit())
    }
}

private const val MAX_16_BIT = 0xFFFF

private fun Double.to16Bit(): Int {
    require(!isNaN()) { "color component is NaN" }
    return (coerceIn(0.0, 1.0) * MAX_16_BIT).roundToInt()
}
