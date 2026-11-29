package com.ambient.tv.ui.performance
import org.junit.Assert.*
import org.junit.Test

class HardwarePerformanceCountersTest {
    @Test fun procStatExcludesGuestAndIncludesIoWaitAsIdle() {
        val result = parseCpuTicks("cpu 10 20 30 40 5 6 7 8 99 99\ncpu0 1 2 3 4\nnotcpu 1 2 3 4")
        assertEquals(CpuTicks(126, 45), result["cpu"])
        assertEquals(CpuTicks(10, 4), result["cpu0"])
        assertEquals(2, result.size)
    }
    @Test fun rejectsCounterResetAndInvalidIntervals() {
        assertNull(cpuTickPercent(CpuTicks(100, 50), CpuTicks(80, 40)))
        assertNull(cpuTickPercent(CpuTicks(100, 50), CpuTicks(110, 70)))
        assertEquals(75.0, cpuTickPercent(CpuTicks(100, 50), CpuTicks(200, 75))!!, 0.001)
    }
    @Test fun threadNameAndReuse() {
        val stat = "12 (render ) worker) S " + (1..19).joinToString(" ")
        val thread = parseThreadTicks(stat)!!
        assertEquals("render ) worker", thread.name)
        assertEquals(23L, thread.ticks)
        assertEquals(19L, thread.start)
        assertNull(threadCpuPercent(thread, thread.copy(start = 100), 1000, 100))
        assertEquals(50.0, threadCpuPercent(thread, thread.copy(ticks = thread.ticks + 50), 1000, 100)!!, 0.001)
    }
}
