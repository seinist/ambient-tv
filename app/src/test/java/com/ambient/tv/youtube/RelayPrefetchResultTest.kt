package com.ambient.tv.youtube

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RelayPrefetchResultTest {
    private class Body : Closeable {
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet() }
    }

    @Test fun `late body after cancel is closed exactly once`() {
        val result = RelayPrefetchResult<Body>()
        val body = Body()
        result.cancel()
        result.publish(body)
        result.cancel()
        assertEquals(1, body.closes.get())
        assertThrows(IOException::class.java) { result.await() }
    }

    @Test fun `already published body is closed exactly once on cancellation`() {
        val result = RelayPrefetchResult<Body>()
        val body = Body()
        result.publish(body)
        result.cancel()
        result.cancel()
        assertEquals(1, body.closes.get())
        assertThrows(IOException::class.java) { result.await() }
    }

    @Test fun `await transfers ownership to the caller`() {
        val result = RelayPrefetchResult<Body>()
        val body = Body()
        result.publish(body)
        assertSame(body, result.await())
        result.cancel()
        assertEquals(0, body.closes.get())
        body.close()
        assertEquals(1, body.closes.get())
    }

    @Test fun `producer failure preserves IOException and wakes consumer`() {
        val result = RelayPrefetchResult<Body>()
        val failure = IOException("upstream failure")
        result.fail(failure)
        assertSame(failure, assertThrows(IOException::class.java) { result.await() })
        result.cancel()
    }

    @Test fun `concurrent publication and cancellation cannot leak or double close`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val result = RelayPrefetchResult<Body>()
                val body = Body()
                val start = CountDownLatch(1)
                val publish = executor.submit { start.await(); result.publish(body) }
                val cancel = executor.submit { start.await(); result.cancel() }
                start.countDown()
                publish.get(3, TimeUnit.SECONDS)
                cancel.get(3, TimeUnit.SECONDS)
                assertEquals(1, body.closes.get())
            }
        } finally { executor.shutdownNow() }
    }
}
