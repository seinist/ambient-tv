package com.ambient.tv.ui.gamepad.retro

import org.junit.Assert.*
import org.junit.Test

class RetroPadTimersTest {
    private class Scheduler {
        data class Task(val action: () -> Unit, var cancelled: Boolean = false)
        val tasks = mutableListOf<Task>()
        fun schedule(delay: Long, action: () -> Unit): () -> Unit {
            require(delay >= 0)
            val task = Task(action)
            tasks += task
            return { task.cancelled = true }
        }
        // Deliberately deliver even cancelled tasks, simulating a queued stale callback.
        fun fire(index: Int) = tasks[index].action()
    }

    @Test fun supersededPulseCannotClearNewPulse() {
        val scheduler = Scheduler()
        val timers = RetroPadTimers<Int>(scheduler::schedule)
        var calls = 0
        repeat(1000) { timers.arm(1, 80) { calls++ } }
        for (i in 0 until 999) {
            assertTrue(scheduler.tasks[i].cancelled)
            scheduler.fire(i)
            assertEquals(0, calls)
            assertTrue(timers.contains(1))
        }
        scheduler.fire(999)
        scheduler.fire(999)
        assertEquals(1, calls)
        assertFalse(timers.contains(1))
    }

    @Test fun cancellationIsScopedAndSessionReuseIsSafe() {
        val scheduler = Scheduler()
        val timers = RetroPadTimers<Pair<Int, Int>>(scheduler::schedule)
        val calls = mutableListOf<Int>()
        for (port in 0..3) for (button in 0..15)
            timers.arm(port to button, 80) { calls += port }
        timers.cancelWhere { it.first == 2 }
        repeat(16) { timers.arm(2 to it, 80) { calls += 12 } }
        repeat(64) { scheduler.fire(it) }
        assertEquals(List(16) { 0 } + List(16) { 1 } + List(16) { 3 }, calls)
        repeat(16) { scheduler.fire(64 + it) }
        assertEquals(List(16) { 12 }, calls.takeLast(16))
        assertTrue(timers.keys().isEmpty())
    }

    @Test fun clearInvalidatesEveryTokenBeforeCancellationAndSupportsReentry() {
        val callbacks = mutableListOf<() -> Unit>()
        var count = 0
        val timers = RetroPadTimers<Int> { _, action ->
            callbacks += action
            ({ callbacks.forEach { it() } })
        }
        timers.arm(1, 10) { count++ }
        timers.arm(2, 10) { count++ }
        timers.clear()
        assertEquals(0, count)
        assertTrue(timers.keys().isEmpty())
        val immediate = RetroPadTimers<Int> { _, action -> action(); ({}) }
        immediate.arm(1, 0) { count++ }
        assertEquals(1, count)
        assertFalse(immediate.contains(1))
    }
}
