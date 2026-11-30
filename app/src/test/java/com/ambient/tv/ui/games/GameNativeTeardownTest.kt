package com.ambient.tv.ui.games

import com.ambient.tv.games.GameCacheReservations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class GameNativeTeardownTest {
    @Test fun allStepsAttemptedAndOnlyOwnershipFailuresBlockNextSession() {
        for (mask in 0..127) {
            val steps = mutableListOf<Int>()
            val errors = mutableListOf<Throwable>()
            var callback: ((Throwable?) -> Unit)? = null
            val completions = mutableListOf<Throwable?>()
            fun step(i: Int) {
                steps.add(i)
                if (mask and (1 shl i) != 0) error("step $i")
            }
            gameNativeTeardown(
                beforeDestroy = (0..2).map { i -> { step(i) } },
                requestDestroy = { done ->
                    callback = done
                    step(3)
                    done(null)
                    assertTrue(completions.isEmpty())
                },
                afterDestroy = (4..5).map { i -> { step(i) } },
                closeContent = { step(6); assertTrue(completions.isEmpty()) },
                complete = { completions.add(it) },
                reportFailure = { errors.add(it); error("logger") },
            )
            assertEquals((0..6).toList(), steps)
            assertEquals(Integer.bitCount(mask), errors.size)
            assertEquals(1, completions.size)
            assertEquals(mask and ((1 shl 3) or (1 shl 6)) != 0, completions.single() != null)
            callback!!(IllegalStateException("duplicate"))
            assertEquals(1, completions.size)
        }
    }

    @Test fun synchronousAcknowledgementCannotPublishBeforeContentClose() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate, lease)
        owner.cleanup = {
            gameNativeTeardown(
                beforeDestroy = emptyList(),
                requestDestroy = { done -> done(null) },
                closeContent = {
                    assertFalse(owner.closed!!.isDone)
                    assertEquals(setOf("active"), registry.protectedKeys())
                    lease.close()
                },
                complete = owner::complete,
                reportFailure = { throw AssertionError(it) },
            )
        }
        owner.releaseForExit()
        gate.awaitClosed()
        assertTrue(registry.protectedKeys().isEmpty())
    }

    @Test fun concurrentAndDuplicateNativeCallbacksPublishOnceAfterCleanup() {
        repeat(100) { i ->
            val start = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val count = AtomicInteger()
            var worker: Thread? = null
            val expected = if (i % 2 == 0) IllegalStateException("native failure") else null
            val received = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            gameNativeTeardown(
                beforeDestroy = emptyList(),
                requestDestroy = { done ->
                    worker = thread {
                        start.await()
                        done(expected)
                        done(IllegalStateException("duplicate"))
                    }
                },
                closeContent = { start.countDown(); closed.countDown() },
                complete = {
                    assertEquals(0L, closed.count)
                    received.set(it)
                    count.incrementAndGet()
                },
                reportFailure = { throw AssertionError(it) },
            )
            worker!!.join(2000)
            assertFalse(worker!!.isAlive)
            assertEquals(1, count.get())
            assertTrue(received.get() === expected)
        }
    }
}
