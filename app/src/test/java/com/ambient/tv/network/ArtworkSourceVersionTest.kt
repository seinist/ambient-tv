package com.ambient.tv.network

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkSourceVersionTest {
    @Test fun stableHitAndCachedNullDoNotResolveAgain() {
        var calls = 0
        assertEquals("account-a", resolveArtworkSourceVersion({ 4L }) {
            calls++
            "account-a"
        })
        assertNull(resolveArtworkSourceVersion<String?>({ 4L }) {
            calls++
            null
        })
        assertEquals(2, calls)
    }

    @Test fun staleCachedAddressAndNullAreRetried() {
        for (old in listOf("account-a", null)) {
            var version = 4L
            val visited = mutableListOf<Long>()
            val result = resolveArtworkSourceVersion({ version }) {
                visited.add(it)
                if (it == 4L) {
                    version = 5L
                    old
                } else "account-b"
            }
            assertEquals("account-b", result)
            assertEquals(listOf(4L, 5L), visited)
        }
    }

    @Test fun concurrentAccountChangeDuringResolutionCannotReturnOldAddress() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            for (old in listOf("account-a", null)) {
                val version = AtomicLong(4)
                val resolving = CountDownLatch(1)
                val proceed = CountDownLatch(1)
                val result = executor.submit<String?> {
                    resolveArtworkSourceVersion(version::get) {
                        if (it == 4L) {
                            resolving.countDown()
                            check(proceed.await(5, TimeUnit.SECONDS))
                            old
                        } else "account-b"
                    }
                }
                try {
                    check(resolving.await(5, TimeUnit.SECONDS))
                    version.incrementAndGet()
                } finally {
                    proceed.countDown()
                }
                assertEquals("account-b", result.get(5, TimeUnit.SECONDS))
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun repeatedChangesAndStableNullPreserveFinalResult() {
        var version = 0L
        var calls = 0
        val result = resolveArtworkSourceVersion<String?>({ version }) {
            calls++
            if (it < 100) {
                version++
                "stale"
            } else null
        }
        assertNull(result)
        assertEquals(101, calls)
    }
}
