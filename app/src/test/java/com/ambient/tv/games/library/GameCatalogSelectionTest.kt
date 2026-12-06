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
}
