package io.openhue.kmp.entertainment

import io.openhue.kmp.HueConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Where a [FrameSource] writes colors. [EntertainmentStream] is one; tests can supply their own. */
public interface FrameSink {
    /** The channels to color, in the order the bridge lists them. */
    public val channels: List<EntertainmentChannel>

    /** Sets [channel] (an [EntertainmentChannel.id]) to the RGB color [red], [green], [blue], each clamped to 0..1. */
    public fun set(channel: Int, red: Double, green: Double, blue: Double)

    /** Sets every channel to the RGB color [red], [green], [blue], each clamped to 0..1. */
    public fun setAll(red: Double, green: Double, blue: Double)
}

/**
 * Produces the colors of a stream, one frame at a time. A source decides what the lights show: a fixed color, an
 * effect, or input the app captures itself (screen regions, audio bands). The library captures nothing.
 *
 * Run one with [EntertainmentStream.play]. Sources may keep state, so use one source for one stream at a time.
 */
public fun interface FrameSource {
    /**
     * Writes the colors for the moment [elapsed] after the source started playing into [frame]. Channels left
     * untouched keep their last color. May suspend to wait for input, which delays the next frame; the stream keeps
     * sending the previous colors meanwhile.
     */
    public suspend fun render(frame: FrameSink, elapsed: Duration)
}

/**
 * Runs [source] on this stream until the caller is cancelled, calling it every [interval] (50 frames a second by
 * default, the rate at which the stream sends). A source slower than [interval] skips the missed ticks instead of
 * catching up.
 */
public suspend fun EntertainmentStream.play(source: FrameSource, interval: Duration = DEFAULT_FRAME_INTERVAL): Nothing =
    playFrames(this, source, interval, TimeSource.Monotonic)

internal val DEFAULT_FRAME_INTERVAL: Duration = 20.milliseconds

internal suspend fun playFrames(frame: FrameSink, source: FrameSource, interval: Duration, clock: TimeSource): Nothing {
    require(interval.isPositive()) { "interval must be positive" }
    val start = clock.markNow()
    var next = start
    while (true) {
        currentCoroutineContext().ensureActive()
        source.render(frame, start.elapsedNow())
        next += interval
        val wait = -next.elapsedNow()
        if (wait.isPositive()) delay(wait) else next = clock.markNow()
    }
}

/**
 * Streams [source] to entertainment configuration [configurationId] until the caller is cancelled (wrap it in
 * `withTimeout` for a fixed length) or the stream fails with a [io.openhue.kmp.HueStreamException]. A shorthand for
 * [streamEntertainment] with [play]; see it for how the area is started and stopped.
 */
public suspend fun HueConnection.streamFrames(
    configurationId: String,
    source: FrameSource,
    interval: Duration = DEFAULT_FRAME_INTERVAL,
): Nothing {
    streamEntertainment(configurationId) { play(source, interval) }
}
