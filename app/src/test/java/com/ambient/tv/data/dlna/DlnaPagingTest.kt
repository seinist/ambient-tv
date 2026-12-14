package com.ambient.tv.data.dlna

import com.ambient.tv.network.withBlockingHttpCancellation
import com.ambient.tv.util.suspendResult
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DlnaPagingTest {
    @Test fun largePageFailureFallsBackWithoutLosingServerOffsetInformation() = runBlocking {
        val requests = mutableListOf<Int>()
        val result = browseDlnaPageWithFallback(30) { count ->
            requests += count
            if (count > 10) throw DlnaHttpException(500, "Action failed")
            DlnaBrowsePage(emptyList(), 500, 10)
        }
        assertEquals(listOf(30, 10), requests)
        assertEquals(10, result.numberReturned)
        assertEquals(10, result.requestedCount)
        assertEquals(500, result.totalMatches)
    }

    @Test fun persistentFailureIsBoundedAndNotConvertedToEmptySuccess() = runBlocking {
        val requests = mutableListOf<Int>()
        val error = runCatching {
            browseDlnaPageWithFallback(30) { count ->
                requests += count
                throw DlnaHttpException(500, "Action failed")
            }
        }.exceptionOrNull()
        assertTrue(error is DlnaHttpException)
        assertEquals(listOf(30, 10, 1), requests)
    }

    @Test fun cancellationAndClientErrorsAreNotRetried() = runBlocking {
        for (failure in listOf(CancellationException("Left folder"), DlnaHttpException(404, "Gone"))) {
            var calls = 0
            val caught = runCatching {
                browseDlnaPageWithFallback(30) { calls++; throw failure }
            }.exceptionOrNull()
            assertSame(failure, caught)
            assertEquals(1, calls)
        }
    }

    @Test fun cancelledBlockingBrowseCannotRetryOrPublishAFallback() = runBlocking {
        repeat(20) {
            val entered = CountDownLatch(1)
            val released = CountDownLatch(1)
            val attempts = AtomicInteger()
            val cancels = AtomicInteger()
            val publications = AtomicInteger()
            val job = async(Dispatchers.IO) {
                suspendResult {
                    browseDlnaPageWithFallback(30) {
                        attempts.incrementAndGet()
                        withBlockingHttpCancellation({
                            cancels.incrementAndGet()
                            released.countDown()
                        }) {
                            entered.countDown()
                            check(released.await(5, TimeUnit.SECONDS))
                            // A timeout racing with cancellation must not start
                            // the smaller-page fallback or publish an error.
                            throw SocketTimeoutException("Canceled socket")
                        }
                    }
                }.onFailure { publications.incrementAndGet() }
                    .onSuccess { publications.incrementAndGet() }
            }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                job.cancel()
                try {
                    withTimeout(5_000) { job.await() }
                    fail("Cancellation must escape the Result boundary")
                } catch (_: CancellationException) {
                    assertTrue(job.isCompleted)
                }
                assertEquals(1, attempts.get())
                assertEquals(1, cancels.get())
                assertEquals(0, publications.get())
            } finally {
                released.countDown()
                job.join()
            }
        }
    }
}
