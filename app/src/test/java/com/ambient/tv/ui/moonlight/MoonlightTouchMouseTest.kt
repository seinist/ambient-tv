package com.ambient.tv.ui.moonlight

import com.ambient.tv.moonlight.MoonlightStartFailure
import com.ambient.tv.moonlight.MoonlightStreamProfile
import com.ambient.tv.moonlight.moonlightStartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightTouchMouseTest {
    private class Recorder : MoonlightMouseSink {
        val events = mutableListOf<String>()
        override fun position(x: Int, y: Int, width: Int, height: Int) { events += "pos $x,$y" }
        override fun move(dx: Int, dy: Int) { events += "move $dx,$dy" }
        override fun button(button: Int, pressed: Boolean) { events += (if (pressed) "down " else "up ") + button }
        override fun scroll(clicks: Int) { events += "scroll $clicks" }
    }

    private class Timers {
        val pending = mutableListOf<() -> Unit>()
        fun schedule(@Suppress("UNUSED_PARAMETER") delay: Long, action: () -> Unit): () -> Unit {
            pending += action
            return { pending.remove(action) }
        }
        fun fire() = pending.toList().also { pending.clear() }.forEach { it() }
    }

    private fun mouse(trackpad: Boolean = false): Triple<MoonlightTouchMouse, Recorder, Timers> {
        val sink = Recorder()
        val timers = Timers()
        val mouse = MoonlightTouchMouse(sink, slop = 10f, scrollStep = 20f, schedule = timers::schedule)
        mouse.trackpad = trackpad
        return Triple(mouse, sink, timers)
    }

    @Test fun directTapMovesTheCursorAndClicksThere() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 100f, 50f, 0L, 400, 200)
        mouse.up(0, 120L)
        assertEquals(listOf("pos 100,50", "down 1", "up 1"), sink.events)
        assertTrue(timers.pending.isEmpty())
    }

    @Test fun directDragHoldsTheLeftButtonUntilRelease() {
        val (mouse, sink, _) = mouse()
        mouse.down(0, 100f, 50f, 0L, 400, 200)
        mouse.move(mapOf(0 to (104f to 52f)), 400, 200) // inside the slop: nothing yet
        mouse.move(mapOf(0 to (140f to 60f)), 400, 200)
        mouse.move(mapOf(0 to (180f to 70f)), 400, 200)
        mouse.up(0, 600L)
        assertEquals(listOf("pos 100,50", "down 1", "pos 140,60", "pos 180,70", "up 1"), sink.events)
    }

    @Test fun longPressRightClicksWithoutAFollowingLeftClick() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 30f, 30f, 0L, 400, 200)
        timers.fire()
        mouse.up(0, 700L)
        assertEquals(listOf("pos 30,30", "down 3", "up 3"), sink.events)
    }

    @Test fun twoFingerTapRightClicksAndTwoFingerDragScrolls() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 50f, 50f, 0L, 400, 200)
        mouse.pointerDown(1, 90f, 50f, 20L)
        mouse.pointerUp(1, 120L)
        mouse.up(0, 130L)
        assertTrue(timers.pending.isEmpty())
        assertEquals(listOf("pos 50,50", "down 3", "up 3"), sink.events)

        sink.events.clear()
        mouse.down(0, 50f, 50f, 1000L, 400, 200)
        mouse.pointerDown(1, 90f, 50f, 1010L)
        // Fingers move down by 50 px: past the slop, then two 20 px wheel steps upwards.
        mouse.move(mapOf(0 to (50f to 100f), 1 to (90f to 100f)), 400, 200)
        mouse.pointerUp(1, 1500L)
        mouse.up(0, 1510L)
        assertEquals(listOf("pos 50,50", "scroll 2"), sink.events)
    }

    @Test fun trackpadMovesRelativelyScaledAndKeepsSubpixelRemainders() {
        val (mouse, sink, _) = mouse(trackpad = true)
        mouse.scale = 1.5f
        mouse.down(0, 100f, 100f, 0L, 400, 200)
        mouse.move(mapOf(0 to (120f to 100f)), 400, 200) // 20 px past the slop → 30 stream px
        mouse.move(mapOf(0 to (121f to 100f)), 400, 200) // 1.5 px → 2 (rounded), remainder kept
        mouse.move(mapOf(0 to (122f to 100f)), 400, 200) // 1.5 - 0.5 → 1
        mouse.up(0, 900L)
        assertEquals(listOf("move 30,0", "move 2,0", "move 1,0"), sink.events)
    }

    @Test fun trackpadTapClicksAndTapAndAHalfDrags() {
        val (mouse, sink, _) = mouse(trackpad = true)
        mouse.down(0, 100f, 100f, 0L, 400, 200)
        mouse.up(0, 100L)
        mouse.down(0, 102f, 101f, 250L, 400, 200)
        mouse.move(mapOf(0 to (140f to 101f)), 400, 200)
        mouse.up(0, 900L)
        assertEquals(listOf("down 1", "up 1", "down 1", "move 38,0", "up 1"), sink.events)
    }

    @Test fun trackpadDoubleTapIsADoubleClick() {
        val (mouse, sink, _) = mouse(trackpad = true)
        mouse.down(0, 100f, 100f, 0L, 400, 200)
        mouse.up(0, 100L)
        mouse.down(0, 101f, 100f, 200L, 400, 200)
        mouse.up(0, 280L)
        assertEquals(listOf("down 1", "up 1", "down 1", "up 1"), sink.events)
    }

    @Test fun cancelReleasesAHeldButton() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 10f, 10f, 0L, 400, 200)
        mouse.move(mapOf(0 to (60f to 10f)), 400, 200)
        mouse.cancel()
        assertEquals("up 1", sink.events.last())
        assertTrue(timers.pending.isEmpty())
    }

    @Test fun profileKeepsKnownTouchModesAndRepairsUnknownOnes() {
        for (mode in MoonlightStreamProfile.TOUCH_MODES)
            assertEquals(mode, MoonlightStreamProfile(touchMode = mode).validated().touchMode)
        assertEquals(MoonlightStreamProfile.TOUCH_MOUSE, MoonlightStreamProfile(touchMode = "pen").validated().touchMode)
        assertEquals(MoonlightStreamProfile.TOUCH_MOUSE, MoonlightStreamProfile().touchMode)
    }

    @Test fun launchFailuresAreToldApartFromStreamFailures() {
        assertEquals(MoonlightStartFailure.LAUNCH_REJECTED, moonlightStartFailure(true, 0, 503))
        assertEquals(MoonlightStartFailure.LAUNCH_DROPPED, moonlightStartFailure(true, 3, 0))
        assertEquals(MoonlightStartFailure.STREAM, moonlightStartFailure(true, 0, 0))
        assertEquals(MoonlightStartFailure.STREAM, moonlightStartFailure(false, 3, 503))
    }

    @Test fun hostCardShapeFollowsTheServedArtwork() {
        assertNull(moonlightHostCardRatio(emptyList()))
        assertEquals(1f, moonlightHostCardRatio(listOf(1f, 1f, .75f)))
        assertEquals(16f / 9f, moonlightHostCardRatio(listOf(2.14f, 1.78f, 1f)))
        assertEquals(2f / 3f, moonlightHostCardRatio(listOf(.75f, .67f, 1f)))
        assertEquals(1f, moonlightHostCardRatio(listOf(Float.NaN, 1.05f)))
    }

    @Test fun orphanUpAfterCancelCannotClick() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 10f, 10f, 1000L, 400, 200)
        mouse.cancel()
        mouse.up(0, 1100L)
        mouse.up(7, 1150L)
        assertEquals(listOf("pos 10,10"), sink.events)
        assertTrue(timers.pending.isEmpty())
    }

    @Test fun newDownReleasesInterruptedDragBeforeMovingCursor() {
        val (mouse, sink, _) = mouse()
        mouse.down(0, 10f, 10f, 0L, 400, 200)
        mouse.move(mapOf(0 to (60f to 10f)), 400, 200)
        mouse.down(0, 90f, 20f, 300L, 400, 200)
        mouse.up(0, 400L)
        assertEquals(listOf("pos 10,10", "down 1", "pos 60,10", "up 1",
            "pos 90,20", "down 1", "up 1"), sink.events)
    }

    @Test fun lateTimerForPreviousGestureCannotRightClickReusedPointerId() {
        val (mouse, sink, timers) = mouse()
        mouse.down(0, 10f, 10f, 0L, 400, 200)
        val stale = timers.pending.single()
        mouse.cancel()
        mouse.down(0, 20f, 20f, 300L, 400, 200)
        stale()
        mouse.up(0, 400L)
        assertEquals(listOf("pos 10,10", "pos 20,20", "down 1", "up 1"), sink.events)
    }
}
