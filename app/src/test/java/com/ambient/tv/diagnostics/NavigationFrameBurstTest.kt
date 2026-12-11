package com.ambient.tv.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationFrameBurstTest {
    private fun frame(total: Float, layout: Float = 0f, sync: Float = 0f) = NavigationFrame(
        totalMs = total, budgetMs = 16.7f, delayMs = 0f, inputMs = 0f, animationMs = 0f, layoutMs = layout,
        drawMs = 0f, syncMs = sync, commandsMs = 0f, swapMs = 0f, gpuMs = 0f,
    )

    @Test fun aFewFramesSayNothing() {
        val burst = NavigationFrameBurst()
        repeat(3) { burst.add(frame(40f)) }
        assertNull(burst.summary())
    }

    @Test fun smoothNavigationReportsNoSlowFrames() {
        val burst = NavigationFrameBurst()
        repeat(20) { burst.add(frame(9f)) }
        assertEquals("frames=20 slow=0 (0 %) frozen=0", burst.summary())
    }

    @Test fun aFrameJustOverItsDeadlineIsSlow() {
        val burst = NavigationFrameBurst()
        repeat(9) { burst.add(frame(16.7f)) }
        burst.add(frame(17f))
        assertTrue(burst.summary()!!.startsWith("frames=10 slow=1 (10 %)"))
    }

    @Test fun slowFramesAreAveragedByPhaseAndTheWorstIsNamed() {
        val burst = NavigationFrameBurst()
        repeat(8) { burst.add(frame(10f)) }
        burst.add(frame(30f, layout = 20f, sync = 4f))
        burst.add(frame(120f, layout = 40f, sync = 60f))
        val summary = burst.summary()!!
        assertTrue(summary, summary.startsWith("frames=10 slow=2 (20 %) frozen=1 budget=16.7 ms"))
        assertTrue(summary, "layout=30.0" in summary && "sync=32.0" in summary)
        assertTrue(summary, "worst 120.0 ms" in summary && "sync=60.0" in summary)
    }
}
