package com.ambient.tv.romm

import com.ambient.tv.network.withBlockingHttpCancellation
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class RommCallCancellationTest {
    @Test fun cancelReachesAnAlreadyBlockedCallAndIsNotReportedAsIoFailure() = runBlocking {
        repeat(20) {
            val entered = CountDownLatch(1)
            val released = CountDownLatch(1)
            val cancels = AtomicInteger()
            val call = async<Unit>(Dispatchers.IO) {
                withBlockingHttpCancellation({
                    cancels.incrementAndGet()
                    released.countDown()
                }) {
                    entered.countDown()
                    check(released.await(5, TimeUnit.SECONDS))
                    throw IOException("Socket canceled")
                }
            }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                call.cancel()
                try {
                    withTimeout(5_000) { call.await() }
                    fail("Cancellation must not publish a result")
                } catch (_: CancellationException) {
                    // Verify completion separately so a timeout cannot pass the test.
                    assertTrue(call.isCompleted)
                }
                assertEquals(1, cancels.get())
            } finally {
                released.countDown()
                call.join()
            }
        }
    }

    @Test fun normalAndFailedCallsRetireWatcherWithoutCancelingTransport() = runBlocking {
        val cancels = AtomicInteger()
        repeat(100) {
            assertEquals(7, withBlockingHttpCancellation({ cancels.incrementAndGet() }) { 7 })
            val error = IOException("Real failure")
            val actual = runCatching {
                withBlockingHttpCancellation({ cancels.incrementAndGet() }) { throw error }
            }.exceptionOrNull()
            assertTrue(actual is IOException)
            assertEquals(error.message, actual?.message)
            // kotlinx.coroutines can recover the stacktrace across a dispatcher by
            // copying the throwable, with the original instance as its cause.
            assertTrue(actual === error || actual?.cause === error)
        }
        assertEquals(0, cancels.get())
    }
}
