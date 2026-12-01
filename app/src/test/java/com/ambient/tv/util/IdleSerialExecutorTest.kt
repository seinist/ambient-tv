package com.ambient.tv.util

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class IdleSerialExecutorTest {
    private fun awaitRetirement(executor: ThreadPoolExecutor) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (executor.poolSize != 0 && System.nanoTime() < deadline) Thread.sleep(2)
        assertEquals(0, executor.poolSize)
    }

    @Test fun queuedCommandsRetainOrderAndRestartAfterIdleRetirement() {
        val executor = idleSerialExecutor("receiver-test", keepAliveMillis = 20)
        try {
            repeat(3) {
                val gate = CountDownLatch(1)
                val completed = CountDownLatch(100)
                val result = Collections.synchronizedList(mutableListOf<Int>())
                val concurrent = AtomicInteger()
                val maxConcurrent = AtomicInteger()
                repeat(100) { index ->
                    executor.execute {
                        if (gate.await(5, TimeUnit.SECONDS)) {
                            val active = concurrent.incrementAndGet()
                            maxConcurrent.accumulateAndGet(active, ::maxOf)
                            result.add(index)
                            concurrent.decrementAndGet()
                        }
                        completed.countDown()
                    }
                }
                gate.countDown()
                assertTrue(completed.await(5, TimeUnit.SECONDS))
                assertEquals((0 until 100).toList(), result)
                assertEquals(1, maxConcurrent.get())
                awaitRetirement(executor)
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
