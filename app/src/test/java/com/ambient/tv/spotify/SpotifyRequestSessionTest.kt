package com.ambient.tv.spotify

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

class SpotifyRequestSessionTest {
    private fun failure(status: Int, after: Long? = null) =
        SpotifyApiException(status, null, after, "HTTP $status")

    @Test fun concurrentUnauthorizedRequestsReuseOneRefreshEvenIfTokenTextIsUnchanged() = runBlocking {
        val old = SpotifyAccessLease(1, 0, "test-token")
        var current = old
        val mutex = Mutex()
        val refreshes = AtomicInteger()
        val initialCalls = AtomicInteger()
        val allStarted = CompletableDeferred<Unit>()
        val jobs = List(24) {
            async {
                var attempts = 0
                spotifyRequest(old, true, { assertEquals(1L, it.generation) }, { rejected ->
                    mutex.withLock {
                        if (!spotifyAccessReusableAfter401(rejected, current, 100_000, 0)) {
                            refreshes.incrementAndGet()
                            current = SpotifyAccessLease(1, current.revision + 1, old.token)
                        }
                        current
                    }
                }) {
                    if (attempts++ == 0) {
                        if (initialCalls.incrementAndGet() == 24) allStarted.complete(Unit)
                        allStarted.await()
                        throw failure(401)
                    }
                    "ok"
                }
            }
        }
        assertEquals(List(24) { "ok" }, jobs.awaitAll())
        assertEquals(1, refreshes.get())
        assertEquals(1L, current.revision)
    }

    @Test fun generationAndExpiryAreRequiredForReuse() {
        val old = SpotifyAccessLease(1, 4, "old")
        val newer = SpotifyAccessLease(1, 5, "old")
        assertTrue(spotifyAccessReusableAfter401(old, newer, 61_001, 1_000))
        assertFalse(spotifyAccessReusableAfter401(old, newer, 61_000, 1_000))
        assertFalse(spotifyAccessReusableAfter401(old, old, 100_000, 0))
        assertFalse(spotifyAccessReusableAfter401(old, SpotifyAccessLease(2, 5, "new"), 100_000, 0))
    }

    @Test fun changedAccountCannotReceiveOldRetryOrSuccessOrFailure() = runBlocking {
        for (outcome in listOf(null, failure(401), failure(429), IOException("late error"))) {
            var generation = 1L
            val access = SpotifyAccessLease(generation, 1, "old")
            var calls = 0
            var refreshes = 0
            val error = runCatching {
                spotifyRequest(access, true, {
                    if (it.generation != generation) throw CancellationException("replaced")
                }, {
                    refreshes++
                    SpotifyAccessLease(generation, 2, "new")
                }, wait = { error("Old request must not wait or retry") }) {
                    calls++
                    generation++
                    if (outcome != null) throw outcome
                    "old answer"
                }
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertEquals(1, calls)
            assertEquals(0, refreshes)
        }
    }

    @Test fun rateLimitAndUnauthorizedRetriesAreBoundedAndWritesNeverRateRetry() = runBlocking {
        val access = SpotifyAccessLease(1, 0, "old")
        val statuses = ArrayDeque(listOf(429, 401, 429))
        val waits = mutableListOf<Long>()
        var refreshes = 0
        val tokens = mutableListOf<String>()
        val error = runCatching {
            spotifyRequest<Unit>(access, true, {}, {
                refreshes++
                SpotifyAccessLease(1, 1, "new")
            }, wait = { waits += it }) { token ->
                tokens += token
                throw failure(statuses.removeFirst(), 30)
            }
        }.exceptionOrNull() as SpotifyApiException
        assertEquals(429, error.statusCode)
        assertEquals(listOf(10_000L), waits)
        assertEquals(listOf("old", "old", "new"), tokens)
        assertEquals(1, refreshes)
        val writeError = runCatching {
            spotifyRequest<Unit>(access, false, {}, { error("unexpected refresh") },
                wait = { error("write must not rate retry") }) { throw failure(429) }
        }.exceptionOrNull()
        assertTrue(writeError is SpotifyApiException)
    }

    @Test fun publicationRechecksAccountAfterTransportSuccess() = runBlocking {
        var generation = 1L
        var checks = 0
        var publications = 0
        var attempts = 0
        val error = runCatching {
            spotifyRequest(SpotifyAccessLease(1, 0, "old"), true, {
                if (it.generation != generation) throw CancellationException("replaced")
                if (++checks == 2) generation++
            }, { error("must not refresh") }, publish = { lease, _ ->
                if (lease.generation != generation) throw CancellationException("replaced")
                publications++
            }) {
                attempts++
                "old answer"
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(0, publications)
        assertEquals(1, attempts)
    }

    @Test fun publicationUsesRefreshedLeaseExactlyOnce() = runBlocking {
        var calls = 0
        val published = mutableListOf<Pair<Long, String>>()
        val result = spotifyRequest(SpotifyAccessLease(1, 0, "old"), false, {},
            { SpotifyAccessLease(1, 1, "new") },
            publish = { lease, value -> published += lease.revision to value }) { token ->
            calls++
            if (token == "old") throw failure(401)
            "answer"
        }
        assertEquals("answer", result)
        assertEquals(2, calls)
        assertEquals(listOf(1L to "answer"), published)
    }

    @Test fun publicationFailureNeverReplaysCompletedTransport() = runBlocking {
        var attempts = 0
        var refreshes = 0
        val error = runCatching {
            spotifyRequest(SpotifyAccessLease(1, 0, "old"), true, {}, {
                refreshes++
                SpotifyAccessLease(1, 1, "new")
            }, publish = { _, _ -> throw failure(401) }) {
                attempts++
                "answer"
            }
        }.exceptionOrNull()
        assertTrue(error is SpotifyApiException)
        assertEquals(1, attempts)
        assertEquals(0, refreshes)
    }

    @Test fun cancellationDuringBackoffOrRequestNeverContinues() = runBlocking {
        supervisorScope {
            for (inBackoff in listOf(true, false)) {
                val started = CompletableDeferred<Unit>()
                val blocked = CompletableDeferred<Unit>()
                val attempts = AtomicInteger()
                val job = async {
                    spotifyRequest(SpotifyAccessLease(1, 0, "old"), true, {}, {
                        error("unexpected refresh")
                    }, wait = {
                        started.complete(Unit)
                        blocked.await()
                    }) {
                        attempts.incrementAndGet()
                        if (inBackoff) throw failure(429)
                        started.complete(Unit)
                        blocked.await()
                    }
                }
                started.await()
                job.cancel()
                assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
                assertEquals(1, attempts.get())
            }
        }
    }

    @Test fun inheritedOwnerStopsNextPageOrWriteAfterAccountReplacement() = runBlocking {
        var generation = 1L
        var exchanges = 0
        val result = runCatching {
            spotifyRequest(SpotifyAccessLease(1, 0, "old"), true, {
                if (it.generation != generation) throw CancellationException("replaced")
            }, { error("unexpected refresh") }) {
                withContext(Dispatchers.IO) {
                    checkSpotifyRequestCurrent()
                    exchanges++
                    generation++
                    checkSpotifyRequestCurrent()
                    exchanges++
                }
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, exchanges)
    }
}
