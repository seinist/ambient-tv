package com.ambient.tv.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class DiagnosticWatchdogWorkerTest {
    @Test fun disabledStartsNothingAndRetiredWorkerCannotReportAfterReenable() {
        val starts = AtomicInteger()
        val reports = AtomicInteger()
        val firstStarted = CountDownLatch(1)
        val firstInterrupted = CountDownLatch(1)
        val letOldFinish = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val threads = mutableListOf<Thread>()
        lateinit var worker: DiagnosticWatchdogWorker
        worker = DiagnosticWatchdogWorker {
            val number = starts.incrementAndGet()
            Thread {
                if (number == 1) {
                    firstStarted.countDown()
                    try { Thread.sleep(60_000) } catch (_: InterruptedException) {
                        firstInterrupted.countDown()
                        letOldFinish.await(3, TimeUnit.SECONDS)
                        worker.ifCurrent { reports.incrementAndGet() }
                    }
                } else {
                    worker.ifCurrent { reports.incrementAndGet() }
                    secondStarted.countDown()
                    try { Thread.sleep(60_000) } catch (_: InterruptedException) { }
                }
            }.apply { isDaemon = true; threads += this }
        }
        try {
            worker.refresh { false }
            assertEquals(0, starts.get())
            worker.refresh { true }
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
            worker.refresh { true }
            assertEquals(1, starts.get())
            worker.refresh { false }
            assertTrue(firstInterrupted.await(3, TimeUnit.SECONDS))
            worker.refresh { true }
            assertTrue(secondStarted.await(3, TimeUnit.SECONDS))
            letOldFinish.countDown()
            threads.first().join(3_000)
            assertFalse(threads.first().isAlive)
            assertEquals(2, starts.get())
            assertEquals(1, reports.get())
        } finally {
            letOldFinish.countDown()
            worker.refresh { false }
            threads.forEach { it.join(3_000) }
        }
        assertTrue(threads.none { it.isAlive })
    }
}
