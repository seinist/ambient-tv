package com.ambient.tv.ui.performance
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class HardwarePerformanceCountersTest {
    @Test fun gpuProvidersUseExplicitUnitsAndRejectInvalidData() {
        assertEquals(25.0, parseKgslBusy("100 400")!!, 0.001)
        assertEquals(0.0, parseKgslBusy("0 400")!!, 0.001)
        assertNull(parseKgslBusy("400 100"))
        assertNull(parseKgslBusy("1 0"))
        assertEquals(25.0, parseTegraLoad("250")!!, 0.001)
        assertEquals(0.0, parseTegraLoad("0")!!, 0.001)
        assertNull(parseTegraLoad("1001"))
        assertTrue(gpuDevfreqName("57000000.gpu"))
        assertTrue(gpuDevfreqName("17000000.gp10b"))
        assertTrue(gpuDevfreqName("mali0"))
        assertFalse(gpuDevfreqName("memory"))
    }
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

    @Test fun procParserRetainsWhitespaceMalformedFieldsAndGuestPolicy() {
        val text = "\u2003cpu\t1 2\u000B3\u000C4 5 6 7 8 ignored ignored\u00A0\n" +
            "cpu1 1 2 3\ncpu2 1 2 3 4 invalid\ncpu3 1 2 3 4 -1\n" +
            "cpu4 1 2 3 4 5 6 7 8 invalid\ncpu4 2 3 4 5\ncpu\u0661 1 2 3 4"
        assertEquals(
            listOf("cpu" to CpuTicks(36, 9), "cpu4" to CpuTicks(14, 5)),
            parseCpuTicks(text).entries.map { it.key to it.value },
        )
        assertEquals(25.0, parseKgslBusy("\u2003100\t400 ignored\u00A0")!!, 0.001)
        assertNull(parseKgslBusy("100\u00A0400"))
        assertNull(parseKgslBusy("9223372036854775808 1"))

        val thread = "12 (render ) worker) S\t" + (1..19).joinToString("\u000B") + " ignored"
        assertEquals(ThreadTicks(12, "render ) worker", 23L, 19L), parseThreadTicks(thread))
        assertNull(parseThreadTicks("12 (worker) S 1 2"))
        val bad = (1..19).map { if (it == 11) "-1" else it.toString() }
        assertNull(parseThreadTicks("12 (worker) S " + bad.joinToString(" ")))
    }

    @Test fun boundedRankingMatchesStableFullSort() {
        val random = Random(642)
        repeat(2_000) {
            val current = List(random.nextInt(0, 100)) { id ->
                ThreadTicks(id, "worker-$id", random.nextLong(0, 50), random.nextLong(0, 3))
            }
            val previous = current.filter { random.nextInt(10) != 0 }.associate { thread ->
                thread.id to thread.copy(
                    ticks = random.nextLong(0, 50),
                    start = if (random.nextInt(10) == 0) thread.start + 1 else thread.start,
                )
            }
            val elapsed = random.nextLong(-1, 5_000)
            val ticksPerSecond = random.nextLong(1, 1_000)
            val expected = current.mapNotNull { thread ->
                threadCpuPercent(previous[thread.id], thread, elapsed, ticksPerSecond)
                    ?.let { ThreadMetric(thread.name, it, thread.id, thread.start) }
            }.sortedByDescending { it.busy }
            assertEquals(expected, rankThreadMetrics(current, previous, elapsed, ticksPerSecond, true))
            assertEquals(expected.take(6), rankThreadMetrics(current, previous, elapsed, ticksPerSecond, false))
        }
        val tied = List(100) { ThreadTicks(it, "thread-$it", 100, 1) }
        assertEquals((0..5).toList(), rankThreadMetrics(tied, tied.associateBy { it.id }, 1000, 100, false).map { it.id })
    }
}
