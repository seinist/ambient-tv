package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3RenderWatchdogTest {
    private class Queue {
        var pending: Runnable? = null
        var posts = 0
        var cancels = 0
        var accept = true
        fun post(r: Runnable, delay: Long): Boolean {
            assertEquals(1_000L, delay)
            assertNull(pending)
            posts++
            if (accept) pending = r
            return accept
        }
        fun remove(r: Runnable) {
            assertSame(pending, r)
            cancels++
            pending = null
        }
        fun tick() {
            val next = checkNotNull(pending)
            pending = null
            next.run()
        }
    }

    @Test fun inactiveAndRepeatedUpdatesDoNotCreateDuplicateCallbacks() {
        val q = Queue()
        var samples = 0
        val watchdog = Media3RenderWatchdog(q::post, q::remove) { samples++ }
        repeat(30) { watchdog.update(false) }
        assertEquals(0, q.posts)
        repeat(30) { watchdog.update(true) }
        assertEquals(1, q.posts)
        repeat(10) { q.tick() }
        assertEquals(10, samples)
        assertEquals(11, q.posts)
        watchdog.update(false)
        assertNull(q.pending)
        assertEquals(1, q.cancels)
        watchdog.update(true)
        q.tick()
        assertEquals(11, samples)
        watchdog.close()
        assertNull(q.pending)
        watchdog.update(true)
        assertNull(q.pending)
    }

    @Test fun samplingCanDisarmOrCloseItselfWithoutReposting() {
        for (close in listOf(false, true)) {
            val q = Queue()
            lateinit var watchdog: Media3RenderWatchdog
            watchdog = Media3RenderWatchdog(q::post, q::remove) {
                if (close) watchdog.close() else watchdog.update(false)
            }
            watchdog.update(true)
            q.tick()
            assertNull(q.pending)
            assertEquals(1, q.posts)
            watchdog.update(true)
            assertEquals(close, q.pending == null)
        }
    }

    @Test fun failedPostDoesNotLatchAndSampleCanRearmWithoutDuplicate() {
        val q = Queue()
        lateinit var watchdog: Media3RenderWatchdog
        watchdog = Media3RenderWatchdog(q::post, q::remove) { watchdog.update(true) }
        q.accept = false
        watchdog.update(true)
        assertNull(q.pending)
        q.accept = true
        watchdog.update(true)
        q.tick()
        assertNotNull(q.pending)
        assertEquals(3, q.posts)
        watchdog.close()
    }

    @Test fun eligibilityMatchesEverySignatureAndOverloadCombination() {
        val signatures = listOf(null, "A", "B")
        for (signature in signatures) for (settled in signatures) for (accepted in signatures) {
            for (overloaded in listOf(false, true)) {
                val expected = when {
                    signature == null -> false
                    overloaded -> false
                    signature == settled -> false
                    signature == accepted -> false
                    else -> true
                }
                assertEquals(expected, media3ShouldSampleRender(signature, settled, accepted, overloaded))
            }
        }
    }
}
