package com.ambient.tv.games.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GameCatalogReadsTest {
    /** Cold start: a pooled IO thread still carries an interrupt nobody issued for this read. */
    @Test fun staleFlagAlreadyOnThreadIsClearedForTheRetry() = runBlocking {
        val calls = AtomicInteger()
        val result = interruptibleCatalogRead {
            calls.incrementAndGet()
            // Same check as the catalog cursor loop; the first attempt sees the planted flag.
            if (calls.get() == 1) Thread.currentThread().interrupt()
            if (Thread.interrupted()) throw InterruptedException()
            42
        }
        assertEquals(42, result)
        assertEquals(2, calls.get())
    }

    @Test fun realCancellationStillStopsTheReadWithoutRetry() = runBlocking {
        val calls = AtomicInteger()
        val started = CountDownLatch(1)
        val read = async(Dispatchers.Default) {
            interruptibleCatalogRead {
                calls.incrementAndGet()
                started.countDown()
                while (!Thread.interrupted()) Thread.sleep(1)
                throw InterruptedException()
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        read.cancel()
        try {
            read.await()
            fail("cancelled read returned")
        } catch (_: CancellationException) { }
        assertEquals(1, calls.get())
    }
}
