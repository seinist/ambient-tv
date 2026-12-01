package com.ambient.tv.ui.performance
import org.junit.Assert.*
import org.junit.Test
class GameCorePerformanceTest {
    @Test fun measuredCoreRateAndWork() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0)
        val c = GameCoreCounter(2000, 64, 118000000, 60.0)
        val s = gameCoreSample(p, c)!!
        assertEquals(54.0, s.fps, 0.01)
        assertEquals(10.0, s.deficit, 0.01)
        assertEquals(2.0, s.workMs!!, 0.01)
    }
    @Test fun distinguishesCoreCadenceFromRendererSubmission() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0, 10, 160000000, 20, 10, 1, 2)
        val c = GameCoreCounter(2000, 70, 130000000, 60.0, 70, 1160000000, 50, 40, 3, 5)
        val s = gameCoreSample(p, c)!!
        assertEquals(60.0, s.fps, 0.01)
        assertEquals(16.6667, s.intervalMs!!, 0.01)
        assertEquals(30.0, s.glesDrawsPerSecond!!, 0.01)
        assertEquals(30.0, s.wsiAcceptedPerSecond!!, 0.01)
        assertEquals(2L, s.wsiRejected!!)
        assertEquals(3L, s.wsiAcquireUnavailable!!)
        assertEquals(6.25, s.wsiFailurePercent!!, 0.0001)
        assertEquals(100.0, s.emulationSpeedPercent, 0.001)
    }
    @Test fun rendererFailureRateDoesNotCountUnavailableImagesAsDrops() {
        assertNull(wsiSubmissionFailurePercent(0, 0))
        assertNull(wsiSubmissionFailurePercent(2, 3))
        assertEquals(0.0, wsiSubmissionFailurePercent(30, 0)!!, 0.001)
        assertEquals(10.0, wsiSubmissionFailurePercent(10, 1)!!, 0.001)
    }
    @Test fun latePacingChecksAreSeparateFromCoreAndWsiDrops() {
        val p = GameCoreCounter(1000, 100, 10000000, 60.0,
            pacingChecks = 50, pacingLateChecks = 4, pacingElapsedDeadlines = 5)
        val c = p.copy(timeMs = 2000, frames = 160, workNs = 120000000,
            pacingChecks = 100, pacingLateChecks = 9, pacingElapsedDeadlines = 13)
        val s = gameCoreSample(p, c)!!
        assertEquals(0.0, s.deficit, 0.001)
        assertEquals(10.0, s.pacingLatePercent!!, 0.001)
        assertEquals(8L, s.pacingElapsedDeadlines!!)
        assertNull(s.wsiFailurePercent)
        assertNull(gameCoreSample(p, c.copy(pacingLateChecks = 0))!!.pacingLatePercent)
    }
    @Test fun rejectsResetAndChangedTarget() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0)
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, frames = 2)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, target = 50.0)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 4000)))
    }
}
