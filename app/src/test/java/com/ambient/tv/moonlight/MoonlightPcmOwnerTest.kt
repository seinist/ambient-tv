package com.ambient.tv.moonlight

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.junit.Assert.*
import org.junit.Test

class MoonlightPcmOwnerTest {
    @Test fun packetProducerDoesNotWaitBehindLifecycleOwner() {
        val lock = ReentrantLock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val dropped = AtomicInteger()
        val writes = AtomicInteger()
        val lifecycle = Thread {
            lock.withLock {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        val producer = Thread {
            repeat(1000) {
                lock.withMoonlightPcmOwner(onBusy = { dropped.incrementAndGet() }) {
                    writes.incrementAndGet()
                }
            }
            finished.countDown()
        }
        try {
            lifecycle.start()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            producer.start()
            assertTrue("PCM producer waited on lifecycle lock", finished.await(2, TimeUnit.SECONDS))
            assertEquals(1000, dropped.get())
            assertEquals(0, writes.get())
        } finally {
            release.countDown()
            lifecycle.join(5000)
            producer.join(5000)
        }
        lock.withMoonlightPcmOwner(onBusy = { fail("Owner still locked") }) { writes.incrementAndGet() }
        assertEquals(1, writes.get())
    }

    @Test fun exceptionsAndEarlyReturnsAlwaysReleaseOwnership() {
        val lock = ReentrantLock()
        fun earlyReturn() {
            lock.withMoonlightPcmOwner(onBusy = { fail("Unexpected contention") }) { return }
        }
        earlyReturn()
        assertFalse(lock.isLocked)
        try {
            lock.withMoonlightPcmOwner(onBusy = { fail("Unexpected contention") }) {
                error("write failed")
            }
            fail("Write exception not propagated")
        } catch (_: IllegalStateException) {
            assertFalse(lock.isLocked)
        }
    }
}
