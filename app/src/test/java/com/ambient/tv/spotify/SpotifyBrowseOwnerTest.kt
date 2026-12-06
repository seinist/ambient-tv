package com.ambient.tv.spotify

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpotifyBrowseOwnerTest {
    @Test fun onlyExactAuthorizedOwnerCanPublish() {
        val original = SpotifyBrowseOwner(1, 2, "scope", true)
        for (account in 0L..2L) for (request in 1L..3L)
            for (scope in listOf("scope", "other")) for (authorized in listOf(false, true)) {
                assertEquals(account == 1L && request == 2L && scope == "scope" && authorized,
                    original.matches(account, request, scope, authorized))
            }
        assertFalse(original.copy(authorized = false).matches(1, 2, "scope", true))
    }

    @Test fun scopeRetryMustNeverCrossAccountOrRequestSession() {
        val original = SpotifyBrowseOwner(1, 2, "scope", true)
        assertTrue(original.canRetryWith(original.copy(scope = "rotated")))
        assertFalse(original.canRetryWith(original.copy(scope = "rotated", accountGeneration = 2)))
        assertFalse(original.canRetryWith(original.copy(scope = "rotated", requestGeneration = 3)))
        assertFalse(original.canRetryWith(original.copy(scope = "rotated", authorized = false)))
        assertFalse(original.canRetryWith(original))
        assertFalse(original.copy(authorized = false).canRetryWith(original.copy(scope = "rotated")))
        assertNotEquals(original.flightKey("home"), original.copy(requestGeneration = 3).flightKey("home"))
        assertNotEquals(original.flightKey("home"), original.copy(scope = "rotated").flightKey("home"))
        assertNotEquals(original.flightKey("home"), original.flightKey("section:liked"))
    }

    @Test fun delayedPublicationAndQueuedWorkRetainOriginalAccountEvenWithIdenticalScope() = runBlocking {
        val original = SpotifyBrowseOwner(1, 2, "same", true)
        var current = original
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delayed = async {
            started.complete(Unit)
            resume.await()
            original.matches(current.accountGeneration, current.requestGeneration, current.scope, current.authorized)
        }
        started.await()
        current = SpotifyBrowseOwner(2, 3, "same", true)
        resume.complete(Unit)
        assertFalse(delayed.await())
        assertFalse(original.canRetryWith(current))
        assertNotEquals(original.flightKey("home"), current.flightKey("home"))
    }
}
