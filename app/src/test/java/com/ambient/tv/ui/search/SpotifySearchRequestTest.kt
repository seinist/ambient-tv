package com.ambient.tv.ui.search

import com.ambient.tv.spotify.SpotifyBrowseOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpotifySearchRequestTest {
    private val initial = SpotifyBrowseOwner(1, 1, "global-search", true)

    @Test fun retiredRequestRetriesOnlyWithinOriginalAccount() = runBlocking {
        var current = initial
        var calls = 0
        val published = mutableListOf<String>()
        loadSpotifySearchForAccount(initial, { current }, { owner ->
            calls++
            if (calls == 1) {
                current = owner.copy(requestGeneration = 2)
                throw CancellationException("retired request")
            }
            "fresh"
        }, settleRetired = { error("unexpected terminal retirement") }) { owner, result ->
            if (owner != current) false else {
                published += result.getOrThrow()
                true
            }
        }
        assertEquals(2, calls)
        assertEquals(listOf("fresh"), published)
    }

    @Test fun accountReplacementNeverPublishesOrRetriesOldSearch() = runBlocking {
        var current = initial
        var calls = 0
        var published = false
        loadSpotifySearchForAccount(initial, { current }, {
            calls++
            current = initial.copy(accountGeneration = 2, requestGeneration = 2)
            "old"
        }, settleRetired = { error("replacement account must not settle old search") }) { owner, _ ->
            (owner == current).also { if (it) published = true }
        }
        assertEquals(1, calls)
        assertFalse(published)
    }

    @Test fun repeatedSameAccountRetirementSettlesWithoutThirdRequest() = runBlocking {
        var current = initial
        var calls = 0
        var settled = false
        loadSpotifySearchForAccount(initial, { current }, { owner ->
            calls++
            current = owner.copy(requestGeneration = owner.requestGeneration + 1)
            "old"
        }, settleRetired = { owner ->
            // The request can retire once more just before the terminal publication.
            current = current.copy(requestGeneration = current.requestGeneration + 1)
            assertFalse(owner == current)
            settled = owner.authorized && current.authorized &&
                owner.accountGeneration == current.accountGeneration && owner.scope == current.scope
        }) { owner, _ ->
            assertFalse(owner == current)
            false
        }
        assertEquals(2, calls)
        assertTrue(settled)
    }

    @Test fun accountReplacementAtTerminalPublicationCannotSettleReplacementSearch() = runBlocking {
        var current = initial
        var calls = 0
        var settled = false
        loadSpotifySearchForAccount(initial, { current }, { owner ->
            calls++
            current = owner.copy(requestGeneration = owner.requestGeneration + 1)
            "old"
        }, settleRetired = { owner ->
            current = current.copy(accountGeneration = 2, requestGeneration = current.requestGeneration + 1)
            settled = owner.authorized && current.authorized &&
                owner.accountGeneration == current.accountGeneration && owner.scope == current.scope
        }) { _, _ -> false }
        assertEquals(2, calls)
        assertFalse(settled)
    }

    @Test fun cancellationOfSearchDoesNotRetryOrPublish() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var calls = 0
        var publications = 0
        val job = launch {
            loadSpotifySearchForAccount(initial, { initial }, {
                calls++
                started.complete(Unit)
                CompletableDeferred<String>().await()
            }, settleRetired = { publications++ }) { _, _ -> publications++; true }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(1, calls)
        assertEquals(0, publications)
    }
    @Test fun delayedTileCannotAdoptReplacementAccountOrQuery() {
        assertTrue(spotifySearchSelectionAllowed(initial, 1, 1, 10, 10, true))
        assertFalse(spotifySearchSelectionAllowed(initial.copy(accountGeneration = 2), 1, 2, 10, 10, true))
        assertFalse(spotifySearchSelectionAllowed(initial, 1, 1, 10, 11, true))
        assertFalse(spotifySearchSelectionAllowed(initial, 1, null, 10, 10, true))
        assertFalse(spotifySearchSelectionAllowed(initial.copy(authorized = false), 1, 1, 10, 10, true))
        assertFalse(spotifySearchSelectionAllowed(initial, 1, 1, 10, 10, false))
    }
}
