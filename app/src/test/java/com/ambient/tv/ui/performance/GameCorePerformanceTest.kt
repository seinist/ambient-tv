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
    @Test fun rejectsResetAndChangedTarget() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0)
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, frames = 2)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, target = 50.0)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 4000)))
    }
}
