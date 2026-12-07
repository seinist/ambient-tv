package com.ambient.tv.games.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GameCatalogSelectionTest {
    private data class Request(val selection: String, val revision: Int)

    @Test fun obsoleteSelectionCancelsReadBeforeStartingNewSelection() = runTest {
        val requests = MutableStateFlow<Request?>(null)
        val entered = mutableListOf<Request>()
        val cancelled = mutableListOf<Request>()
        val collector = launch {
            requests.collectCatalogSelections(Request::selection) { request ->
                entered += request
                try { awaitCancellation() } finally { cancelled += request }
            }
        }
        runCurrent()
        requests.value = Request("old", 0)
        runCurrent()
        requests.value = Request("new", 1)
        runCurrent()
        assertEquals(listOf(Request("old", 0), Request("new", 1)), entered)
        assertEquals(listOf(Request("old", 0)), cancelled)
        collector.cancelAndJoin()
        assertEquals(2, cancelled.size)
    }

    @Test fun scanRevisionsConflateWithoutCancellingValidRead() = runTest {
        val requests = MutableStateFlow<Request?>(Request("games", 0))
        val release = CompletableDeferred<Unit>()
        val entered = mutableListOf<Request>()
        val completed = mutableListOf<Request>()
        val collector = launch {
            requests.collectCatalogSelections(Request::selection) { request ->
                entered += request
                if (request.revision == 0) release.await()
                completed += request
            }
        }
        runCurrent()
        for (revision in 1..100) {
            requests.value = Request("games", revision)
            runCurrent()
        }
        assertEquals(listOf(Request("games", 0)), entered)
        assertTrue(completed.isEmpty())
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(Request("games", 0), Request("games", 100)), completed)
        collector.cancelAndJoin()
    }

    @Test fun persistedConfigurationChangesCancelEvenWhenQueryIsUnchanged() = runTest {
        val base = GameLibraryRevision(0, "folders", "overrides", "sources", "scopes")
        val configs = listOf(base.copy(folders = "new folders"), base.copy(overrides = "new overrides"),
            base.copy(sources = "new sources"), base.copy(sourceScopes = "new scopes"))
        for (next in configs) {
            val requests = MutableStateFlow<GameLibraryRevision?>(base)
            val entered = mutableListOf<GameLibraryRevision>()
            val cancelled = mutableListOf<GameLibraryRevision>()
            val collector = launch {
                requests.collectCatalogSelections({ it.browseConfiguration() }) { request ->
                    entered += request
                    try { awaitCancellation() } finally { cancelled += request }
                }
            }
            runCurrent()
            for (revision in 1L..10L) {
                requests.value = base.copy(catalog = revision)
                runCurrent()
            }
            assertEquals(listOf(base), entered)
            requests.value = next.copy(catalog = 11)
            runCurrent()
            assertEquals(listOf(base, next.copy(catalog = 11)), entered)
            assertEquals(listOf(base), cancelled)
            collector.cancelAndJoin()
        }
    }

    @Test fun browseConfigurationRetainsAllPersistedFieldsButNotScanSequence() {
        val base = GameLibraryRevision(1, "folders", "overrides", "sources", "scopes")
        assertEquals(base.copy(catalog = 0), base.browseConfiguration())
        assertEquals(base.browseConfiguration(), base.copy(catalog = Long.MAX_VALUE).browseConfiguration())
        assertNotEquals(base.browseConfiguration(), base.copy(sourceScopes = "replacement").browseConfiguration())
    }
}
