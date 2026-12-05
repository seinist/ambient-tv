package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NextUpCountdownClockTest {
    private val frameNanos = 16_666_667L

    /** Runs [frames] display frames from [start]; returns the shown values and the next frame time. */
    private fun NextUpCountdownClock.run(start: Long, frames: Int, every: Long = frameNanos): Pair<List<Double>, Long> {
        var time = start
        val shown = (0 until frames).map { frame(time).also { time += every } }
        return shown to time
    }

    private fun List<Double>.largestStepMs() = zipWithNext { a, b -> a - b }.maxOrNull() ?: 0.0

    @Test fun runsDownInRealTimeWhenSamplesAgree() {
        val clock = NextUpCountdownClock(10_000)
        val (shown, _) = clock.run(0L, 61)
        assertEquals(10_000.0 - 1_000.0, shown.last(), 1.0)
        assertTrue(shown.zipWithNext().all { (a, b) -> b <= a })
    }

    @Test fun lateOrUnevenSamplesNeverMoveTheBarInASingleStep() {
        val clock = NextUpCountdownClock(10_000)
        var (shown, time) = clock.run(0L, 30)
        // The next sample says 900 ms less than expected (it was late or the clock was quantized).
        clock.sample(9_500 - 900)
        val (after, _) = clock.run(time, 180)
        // At most one capped frame at 1.5 times speed per frame, never a jump.
        assertTrue(after.largestStepMs() <= NextUpCountdownClock.MAX_STEP_MS * NextUpCountdownClock.MAX_RATE + 0.001)
        assertTrue((shown + after).zipWithNext().all { (a, b) -> b <= a })
        // ... and it does catch up: within 0.1 s of the transport after three seconds.
        val expected = 9_500 - 900 - 179 * 16.666667
        assertEquals(expected, after.last(), 100.0)
    }

    @Test fun aSampleBehindTheBarSlowsItInsteadOfMovingItBack() {
        val clock = NextUpCountdownClock(10_000)
        val (_, time) = clock.run(0L, 30)
        val before = clock.displayedMs
        clock.sample(10_000)          // position did not advance (short buffering)
        val (after, _) = clock.run(time, 30)
        assertTrue(after.all { it <= before })
        assertTrue(after.zipWithNext().all { (a, b) -> b <= a })
    }

    @Test fun aStalledFrameIsCaughtUpGraduallyNotAtOnce() {
        val clock = NextUpCountdownClock(10_000)
        val (_, time) = clock.run(0L, 10)
        val before = clock.displayedMs
        // The UI thread stalled for 400 ms.
        val afterStall = clock.frame(time + 400_000_000L)
        assertTrue(before - afterStall <= NextUpCountdownClock.MAX_STEP_MS * NextUpCountdownClock.MAX_RATE + 0.001)
    }

    @Test fun aLargeUnexplainedGapIsShownAtOnce() {
        val clock = NextUpCountdownClock(20_000)
        val (_, time) = clock.run(0L, 10)
        clock.sample(5_000)
        clock.frame(time)
        clock.frame(time + frameNanos)
        assertEquals(5_000.0, clock.displayedMs, 50.0)
    }

    @Test fun pauseHoldsTheBarAndResumeContinuesWithoutAJump() {
        val clock = NextUpCountdownClock(10_000)
        val (_, time) = clock.run(0L, 60)
        val held = clock.displayedMs
        clock.sample(9_000)
        clock.hold()
        assertEquals(held, clock.displayedMs, 0.0)
        clock.restart()
        val (after, _) = clock.run(time + 5_000_000_000L, 5)
        assertTrue(held - after.first() < 0.001)
        assertTrue(after.largestStepMs() <= NextUpCountdownClock.MAX_STEP_MS * NextUpCountdownClock.MAX_RATE + 0.001)
    }

    @Test fun theEndIsShownWhilePaused() {
        val clock = NextUpCountdownClock(1_000)
        clock.sample(0)
        clock.hold()
        assertEquals(0.0, clock.displayedMs, 0.0)
    }

    @Test fun neverBelowZero() {
        val clock = NextUpCountdownClock(100)
        val (shown, _) = clock.run(0L, 60)
        assertEquals(0.0, shown.last(), 0.0)
        assertTrue(shown.all { it >= 0.0 })
    }

    @Test fun aStalledSampleHoldsTheBarAfterTheExtrapolationLimit() {
        // Seek bar use: remaining time of a 20 s video, samples stop changing (paused, no signal).
        val clock = NextUpCountdownClock(10_000, snapMs = 1_500.0, maxExtrapolationMs = 1_500.0)
        val (shown, _) = clock.run(0L, 600)            // 10 s of frames, no new sample
        assertEquals(10_000.0 - 1_500.0, shown.last(), 20.0)
        assertTrue(shown.zipWithNext().all { (a, b) -> b <= a })
    }

    @Test fun theSeekBarSnapsOnARealJump() {
        val clock = NextUpCountdownClock(10_000, snapMs = 1_500.0, maxExtrapolationMs = 1_500.0)
        val (_, time) = clock.run(0L, 10)
        clock.sample(3_000)                              // 7 s forward seek
        clock.frame(time)
        clock.frame(time + frameNanos)
        assertEquals(3_000.0, clock.displayedMs, 40.0)
    }
}
