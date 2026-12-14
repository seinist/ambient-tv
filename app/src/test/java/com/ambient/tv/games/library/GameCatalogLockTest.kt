package com.ambient.tv.games.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.junit.Assert.*
import org.junit.Test

class GameCatalogLockTest {
    @Test fun obsoleteReadLeavesQueueWithoutAcquiringWriterLock() {
        val lock = ReentrantLock()
        val entered = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val read = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            try {
                entered.countDown()
                lock.withCatalogReadLock { read.set(true) }
            } catch (error: Throwable) {
                failure.set(error)
            } finally { finished.countDown() }
        }
        lock.withLock {
            worker.start()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                worker.interrupt()
                assertTrue("cancelled read still waits for writer", finished.await(5, TimeUnit.SECONDS))
                assertFalse(read.get())
                assertTrue(failure.get() is InterruptedException)
                assertTrue(lock.isHeldByCurrentThread)
            } finally { worker.interrupt() }
        }
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertEquals(42, lock.withCatalogReadLock { 42 })
    }

    @Test fun nestedReadDoesNotReleaseMutationOwnerAndExceptionsReleaseStandaloneLock() {
        val lock = ReentrantLock()
        lock.withLock {
            assertEquals(1, lock.holdCount)
            assertEquals(7, lock.withCatalogReadLock { 7 })
            assertEquals(1, lock.holdCount)
            assertTrue(lock.isHeldByCurrentThread)
        }
        assertFalse(lock.isLocked)
        try {
            lock.withCatalogReadLock { error("failed read") }
            fail("expected read failure")
        } catch (_: IllegalStateException) {}
        assertFalse(lock.isLocked)
    }

    @Test fun interruptedNestedReadDoesNotAlterMutationLockOwnership() {
        val lock = ReentrantLock()
        lock.withLock {
            try {
                Thread.currentThread().interrupt()
                assertTrue(lock.withCatalogReadLock { Thread.currentThread().isInterrupted })
                assertEquals(1, lock.holdCount)
            } finally { Thread.interrupted() }
        }
        assertFalse(lock.isLocked)
    }
}
