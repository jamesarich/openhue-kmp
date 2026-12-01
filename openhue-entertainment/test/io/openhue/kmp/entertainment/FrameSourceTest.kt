package io.openhue.kmp.entertainment

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FrameSourceTest {
    private class RecordingSink(ids: List<Int>, xs: List<Double> = ids.map { 0.0 }) : FrameSink {
        override val channels = ids.mapIndexed { i, id -> EntertainmentChannel(id, xs[i], 0.0, 0.0) }
        val colors = HashMap<Int, Triple<Double, Double, Double>>()

        override fun set(channel: Int, red: Double, green: Double, blue: Double) {
            colors[channel] = Triple(red, green, blue)
        }

        override fun setAll(red: Double, green: Double, blue: Double) =
            channels.forEach { set(it.id, red, green, blue) }
    }

    // Catches the player skipping the first frame, drifting from the interval, or passing the wrong elapsed time:
    // a 20 ms interval renders at 0, 20 and 40 ms, so five source calls fit in 0..80 ms.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playRendersOnTheIntervalWithElapsedTime() = runTest {
        val seen = mutableListOf<Long>()
        val source = FrameSource { _, elapsed -> seen += elapsed.inWholeMilliseconds }
        val job = launch { playFrames(RecordingSink(listOf(0)), source, 20.milliseconds, testScheduler.timeSource) }
        runCurrent()
        advanceTimeBy(85.milliseconds)
        runCurrent()
        job.cancel()
        assertEquals(listOf(0L, 20L, 40L, 60L, 80L), seen)
    }

    // Catches a source that takes longer than the interval making the player render a burst to catch up.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playSkipsMissedTicksInsteadOfCatchingUp() = runTest {
        val seen = mutableListOf<Long>()
        val source = FrameSource { _, elapsed ->
            seen += elapsed.inWholeMilliseconds
            kotlinx.coroutines.delay(50.milliseconds)
        }
        val job = launch { playFrames(RecordingSink(listOf(0)), source, 20.milliseconds, testScheduler.timeSource) }
        runCurrent()
        advanceTimeBy(160.milliseconds)
        runCurrent()
        job.cancel()
        assertEquals(listOf(0L, 50L, 100L, 150L), seen)
    }

    // Catches a zero or negative interval spinning the loop without ever suspending.
    @Test
    fun playRejectsANonPositiveInterval() = runTest {
        assertFailsWith<IllegalArgumentException> {
            val source = FrameSources.solid(Rgb(0.0, 0.0, 0.0))
            playFrames(RecordingSink(listOf(0)), source, 0.milliseconds, kotlin.time.TimeSource.Monotonic)
        }
    }

    // Catches solid skipping channels. Every channel gets the color, whatever its id.
    @Test
    fun solidColorsEveryChannel() = runTest {
        val sink = RecordingSink(listOf(0, 3, 7))
        FrameSources.solid(Rgb(1.0, 0.5, 0.0)).render(sink, 0.seconds)
        assertEquals(setOf(0, 3, 7), sink.colors.keys)
        assertEquals(Triple(1.0, 0.5, 0.0), sink.colors.getValue(3))
    }

    // Catches perChannel touching channels it was not given a color for.
    @Test
    fun perChannelLeavesOtherChannelsAlone() = runTest {
        val sink = RecordingSink(listOf(0, 1))
        FrameSources.perChannel(mapOf(1 to Rgb(0.0, 1.0, 0.0))).render(sink, 0.seconds)
        assertEquals(mapOf(1 to Triple(0.0, 1.0, 0.0)), sink.colors)
    }

    // Catches a wrong hue sector. The primaries and secondaries of the HSV model: red at 0, yellow at 1/6, green at
    // 1/3, cyan at 1/2, blue at 2/3, magenta at 5/6, and a full lap back to red.
    @Test
    fun hsvConvertsThePrimariesAndSecondaries() {
        assertEquals(Rgb(1.0, 0.0, 0.0), hsvToRgb(0.0, 1.0, 1.0))
        assertEquals(Rgb(1.0, 1.0, 0.0), hsvToRgb(1.0 / 6, 1.0, 1.0))
        assertEquals(Rgb(0.0, 1.0, 0.0), hsvToRgb(1.0 / 3, 1.0, 1.0))
        assertEquals(Rgb(0.0, 1.0, 1.0), hsvToRgb(0.5, 1.0, 1.0))
        assertEquals(Rgb(0.0, 0.0, 1.0), hsvToRgb(2.0 / 3, 1.0, 1.0))
        assertEquals(Rgb(1.0, 0.0, 1.0), hsvToRgb(5.0 / 6, 1.0, 1.0))
        assertEquals(Rgb(1.0, 0.0, 0.0), hsvToRgb(1.0, 1.0, 1.0))
        assertEquals(Rgb(0.0, 0.0, 1.0), hsvToRgb(-1.0 / 3, 1.0, 1.0))
        assertEquals(Rgb(0.5, 0.5, 0.5), hsvToRgb(0.4, 0.0, 0.5))
    }

    // Catches the spread being applied to the wrong axis or sign. At a quarter lap with a spread of 1/3, the leftmost
    // channel (x = -1) is at hue 1/4 and the rightmost (x = 1) at hue 1/4 + 1/3, so they differ by a third of a lap.
    @Test
    fun colorCycleShiftsHueAcrossTheRoom() = runTest {
        val sink = RecordingSink(listOf(0, 1), listOf(-1.0, 1.0))
        FrameSources.colorCycle(4.seconds, spread = 1.0 / 3).render(sink, 1.seconds)
        assertEquals(hsvToRgb(0.25, 1.0, 1.0).let { Triple(it.red, it.green, it.blue) }, sink.colors.getValue(0))
        val right = hsvToRgb(0.25 + 1.0 / 3, 1.0, 1.0)
        assertEquals(Triple(right.red, right.green, right.blue), sink.colors.getValue(1))
    }

    // Catches the breathing curve starting bright, peaking at the wrong time or ignoring the floor. A cosine fade is
    // at the floor at 0 and one period, and at full brightness at half a period.
    @Test
    fun breatheStartsDarkAndPeaksAtHalfAPeriod() = runTest {
        val sink = RecordingSink(listOf(0))
        val source = FrameSources.breathe(Rgb(1.0, 0.5, 0.0), 4.seconds, floor = 0.2)
        source.render(sink, 0.seconds)
        assertEquals(Triple(0.2, 0.1, 0.0), rounded(sink.colors.getValue(0)))
        source.render(sink, 2.seconds)
        assertEquals(Triple(1.0, 0.5, 0.0), rounded(sink.colors.getValue(0)))
    }

    // Catches effects that allow fast flashing: the photosensitivity guard of the built-in effects.
    @Test
    fun effectsRefuseAPeriodUnderOneSecond() {
        assertFailsWith<IllegalArgumentException> { FrameSources.colorCycle(500.milliseconds) }
        assertFailsWith<IllegalArgumentException> { FrameSources.breathe(Rgb(1.0, 1.0, 1.0), 999.milliseconds) }
    }

    // Catches an out-of-range color slipping into the stream unchecked.
    @Test
    fun rgbRejectsComponentsOutsideZeroToOne() {
        assertFailsWith<IllegalArgumentException> { Rgb(1.1, 0.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { Rgb(0.0, -0.1, 0.0) }
    }

    private fun round(v: Double) = kotlin.math.round(v * 1_000_000) / 1_000_000

    private fun rounded(c: Triple<Double, Double, Double>) = Triple(round(c.first), round(c.second), c.third)
}
