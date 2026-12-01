package com.ambient.tv.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.domain.model.MediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FilteredBrowseRefreshTest {
    private fun saved() = SavedStateHandle(mapOf("kind" to "collection", "filterId" to "44", "title" to "Collection"))
    private fun item(key: String, year: Int = 2020) = MediaItem(
        ratingKey = key, title = key, type = "movie", index = null, thumbUrl = null, artUrl = null,
        year = year, summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
        parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
        contentRating = null, rating = null, studio = null,
    )

    @Test fun focusMovesKeepThePublishedScreenStableAndCaptureTheLatestReturnTargetOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val items = List(150) { item("movie-$it", 2000 + it) }
        val preferences = AppPreferences(memoryPreferences())
        val model = FilteredBrowseViewModel(saved(), preferences, { _, _ -> Result.success(items) }, {}, sortDispatcher = StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load()
            runCurrent()
            val initial = model.uiState.value
            items.take(120).forEach { focused ->
                model.onItemFocused(focused)
                assertSame("Ordinary focus must not invalidate the result screen", initial, model.uiState.value)
            }
            assertEquals("movie-119", preferences.sectionFocus("browse:collection:44"))

            model.captureFocusForReturn()
            val captured = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals("movie-119", captured.focusedRatingKey)
            assertSame((initial as FilteredBrowseUiState.Loaded).items, captured.items)
            model.captureFocusForReturn()
            assertSame("Capturing an unchanged target is idempotent", captured, model.uiState.value)

            model.onItemFocused(items[135])
            model.setViewMode(BrowseViewMode.LIST)
            assertSame((initial as FilteredBrowseUiState.Loaded).items, (model.uiState.value as FilteredBrowseUiState.Loaded).items)
            assertEquals("movie-135", (model.uiState.value as FilteredBrowseUiState.Loaded).focusedRatingKey)
            model.onItemFocused(items[145])
            model.setSort(BrowseSort.YEAR)
            runCurrent()
            val sorted = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals("movie-145", sorted.focusedRatingKey)
            assertEquals("movie-149", sorted.items.first().ratingKey)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun supersededWorkerSortCannotReplaceLatestOrderOrFocus() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val queued = java.util.ArrayDeque<Runnable>()
        val worker = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queued.addLast(block) }
        }
        val items = listOf(item("z", 2000), item("a", 2026), item("m", 2010))
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> Result.success(items) }, {}, sortDispatcher = worker)
        val store = ViewModelStore().apply { put("browse", model) }
        fun drain() {
            repeat(20) {
                runCurrent()
                if (queued.isEmpty()) return
                queued.removeFirst().run()
            }
            error("Sort worker failed to drain")
        }
        try {
            model.load()
            runCurrent()
            assertTrue(model.uiState.value is FilteredBrowseUiState.Loading)
            drain()
            val initial = model.uiState.value as FilteredBrowseUiState.Loaded
            model.setSort(BrowseSort.YEAR)
            runCurrent()
            assertEquals(1, queued.size)
            model.setViewMode(BrowseViewMode.LIST)
            assertSame(initial.items, (model.uiState.value as FilteredBrowseUiState.Loaded).items)
            model.setSortDescending(false)
            runCurrent()
            model.onItemFocused(items[2])
            drain()
            val final = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals(listOf("z", "m", "a"), final.items.map { it.ratingKey })
            assertEquals(BrowseSort.YEAR, final.sort)
            assertFalse(final.sortDescending)
            assertEquals(BrowseViewMode.LIST, final.viewMode)
            assertEquals("m", final.focusedRatingKey)
        } finally { store.clear(); drain(); Dispatchers.resetMain() }
    }

    @Test fun accountChangeDuringCachedSortPreventsOldNetworkReadAndPublication() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val queued = java.util.ArrayDeque<Runnable>()
        val worker = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queued.addLast(block) }
        }
        var account = "first"
        var reads = 0
        val cache = object : FilteredBrowseCache {
            override var scopeKey = account
            override fun refreshScope(): Boolean = (scopeKey != account).also { if (it) scopeKey = account }
            override fun isCurrent(scope: String) = scope == account && scope == scopeKey
            override suspend fun read() = listOf(item("$account-z"), item("$account-a"))
            override fun write(items: List<MediaItem>) = Unit
        }
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> reads++; Result.failure(java.io.IOException("Offline")) }, {}, cache, worker)
        val store = ViewModelStore().apply { put("browse", model) }
        fun drain() {
            repeat(20) {
                runCurrent()
                if (queued.isEmpty()) return
                queued.removeFirst().run()
            }
            error("Sort worker failed to drain")
        }
        try {
            model.load()
            runCurrent()
            assertEquals(1, queued.size)
            account = "second"
            drain()
            assertEquals(0, reads)
            assertTrue(model.uiState.value is FilteredBrowseUiState.Loading)
            model.load()
            drain()
            assertEquals(1, reads)
            val state = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals(listOf("second-a", "second-z"), state.items.map { it.ratingKey })
            assertFalse(model.refreshing.value)
        } finally { store.clear(); drain(); Dispatchers.resetMain() }
    }

    @Test fun accountChangeDuringRefreshPreparationPreventsOldNetworkRead() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val preparation = CompletableDeferred<Unit>()
        var account = "first"
        var reads = 0
        val cache = object : FilteredBrowseCache {
            override var scopeKey = account
            override fun refreshScope(): Boolean = (scopeKey != account).also { if (it) scopeKey = account }
            override fun isCurrent(scope: String) = scope == account && scope == scopeKey
            override suspend fun read() = listOf(item("$account-cached"))
            override fun write(items: List<MediaItem>) = Unit
        }
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> reads++; Result.failure(java.io.IOException("Offline")) },
            { preparation.await() }, cache, StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load(); runCurrent()
            assertEquals(1, reads)
            model.refresh(); runCurrent()
            assertTrue(model.refreshing.value)
            account = "second"
            preparation.complete(Unit)
            runCurrent()
            assertEquals("Stale preparation must not start a network request", 1, reads)
            assertFalse(model.refreshing.value)
            model.enter(null); runCurrent()
            assertEquals(2, reads)
            assertEquals("second-cached", (model.uiState.value as FilteredBrowseUiState.Loaded).items.single().ratingKey)
        } finally {
            preparation.complete(Unit)
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun layoutChangeReconcilesSortImportedOutsideTheControls() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val preferences = AppPreferences(memoryPreferences())
        val items = listOf(item("z", 2000), item("a", 2026))
        val model = FilteredBrowseViewModel(saved(), preferences, { _, _ -> Result.success(items) }, {},
            sortDispatcher = StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load(); runCurrent()
            preferences.setSectionSort("browse:collection:44", "YEAR")
            preferences.setSectionSortOrder("browse:collection:44", "ASCENDING")
            model.setViewMode(BrowseViewMode.LIST)
            runCurrent()
            val state = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals(BrowseViewMode.LIST, state.viewMode)
            assertEquals(BrowseSort.YEAR, state.sort)
            assertEquals(listOf("z", "a"), state.items.map { it.ratingKey })
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun aPendingRefreshUsesTheLatestBufferedFocus() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val first = item("first")
        val last = item("last")
        val response = CompletableDeferred<Result<List<MediaItem>>>()
        var reads = 0
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> if (++reads == 1) Result.success(listOf(first, last)) else response.await() }, {}, sortDispatcher = StandardTestDispatcher(testScheduler),
        )
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load()
            runCurrent()
            model.onItemFocused(first)
            model.refresh()
            runCurrent()
            val duringRefresh = model.uiState.value
            model.onItemFocused(last)
            assertSame(duringRefresh, model.uiState.value)
            response.complete(Result.success(listOf(first, last.copy(title = "Updated"))))
            runCurrent()
            assertEquals("last", (model.uiState.value as FilteredBrowseUiState.Loaded).focusedRatingKey)
        } finally {
            response.complete(Result.success(emptyList()))
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun manualRefreshPreparesOnlyItsSourceAndKeepsContentAndPreferencesWhileBusy() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val prepared = CompletableDeferred<Unit>()
        val response = CompletableDeferred<Result<List<MediaItem>>>()
        val sources = mutableListOf<Set<String>>()
        var reads = 0
        val old = item("old")
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { kind, id ->
                assertEquals("collection", kind)
                assertEquals("44", id)
                if (++reads == 1) Result.success(listOf(old)) else response.await()
            },
            { sources += it; prepared.await() }, sortDispatcher = StandardTestDispatcher(testScheduler),
        )
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load()
            runCurrent()
            model.onItemFocused(old)
            model.setViewMode(BrowseViewMode.LIST)
            model.setSort(BrowseSort.YEAR)
            runCurrent()
            val before = model.uiState.value

            model.refresh()
            model.refresh()
            assertTrue(model.refreshing.value)
            runCurrent()
            assertEquals(listOf(setOf("plex")), sources)
            assertEquals("The read waits for cache preparation", 1, reads)
            assertEquals(before, model.uiState.value)

            prepared.complete(Unit)
            runCurrent()
            assertEquals(2, reads)
            assertEquals(before, model.uiState.value)
            response.complete(Result.success(listOf(old.copy(title = "Updated"), item("new", 2026))))
            runCurrent()
            val loaded = model.uiState.value as FilteredBrowseUiState.Loaded
            assertEquals(listOf("new", "old"), loaded.items.map { it.ratingKey })
            assertEquals(BrowseViewMode.LIST, loaded.viewMode)
            assertEquals(BrowseSort.YEAR, loaded.sort)
            assertTrue(loaded.sortDescending)
            assertEquals("old", loaded.focusedRatingKey)
            assertFalse(model.refreshing.value)
            assertNull(model.refreshError.value)
        } finally {
            prepared.complete(Unit)
            response.complete(Result.success(emptyList()))
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun aLateCanceledReadCannotPublishOrClearTheNewRequestsBusyState() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val late = CompletableDeferred<Result<List<MediaItem>>>()
        val fresh = CompletableDeferred<Result<List<MediaItem>>>()
        var reads = 0
        val base = item("base")
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> when (++reads) {
                1 -> Result.success(listOf(base))
                2 -> withContext(NonCancellable) { late.await() }
                else -> fresh.await()
            } },
            {}, sortDispatcher = StandardTestDispatcher(testScheduler),
        )
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load()
            runCurrent()
            model.refresh()
            runCurrent()
            model.load() // A new destination-entry/reconnect read supersedes the manual request.
            runCurrent()
            late.complete(Result.success(listOf(item("stale"))))
            runCurrent()
            assertTrue("An old finally block must not clear the current spinner", model.refreshing.value)
            assertEquals(listOf(base), (model.uiState.value as FilteredBrowseUiState.Loaded).items)

            fresh.complete(Result.success(listOf(item("fresh"))))
            runCurrent()
            assertEquals("fresh", (model.uiState.value as FilteredBrowseUiState.Loaded).items.single().ratingKey)
            assertFalse(model.refreshing.value)
        } finally {
            late.complete(Result.success(emptyList()))
            fresh.complete(Result.success(emptyList()))
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun failedCachePreparationLeavesLoadedItemsVisibleAndAllowsAnotherRefresh() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var preparations = 0
        var reads = 0
        val base = item("base")
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> reads++; Result.success(listOf(base)) },
            { preparations++; error("Cache preparation failed") }, sortDispatcher = StandardTestDispatcher(testScheduler),
        )
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load()
            runCurrent()
            repeat(2) {
                model.refresh()
                runCurrent()
                assertEquals(listOf(base), (model.uiState.value as FilteredBrowseUiState.Loaded).items)
                assertFalse(model.refreshing.value)
                assertNotNull(model.refreshError.value)
            }
            assertEquals(2, preparations)
            assertEquals(1, reads)
        } finally { store.clear(); Dispatchers.resetMain() }
    }
    @Test fun savedCatalogSurvivesAFirstOfflineReadAndCanStillBeSorted() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val cached = listOf(item("later", 2026), item("earlier", 2020))
        var writes = 0
        val cache = object : FilteredBrowseCache {
            override suspend fun read() = cached
            override fun write(items: List<MediaItem>) { writes++ }
        }
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> Result.failure(java.io.IOException("Offline")) }, {}, cache, StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load(); runCurrent()
            assertEquals(cached.sortedBy { it.title }, (model.uiState.value as FilteredBrowseUiState.Loaded).items)
            assertNotNull(model.refreshError.value)
            assertEquals(0, writes)
            model.setSort(BrowseSort.YEAR)
            runCurrent()
            assertEquals("later", (model.uiState.value as FilteredBrowseUiState.Loaded).items.first().ratingKey)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun layoutControlsCannotTurnAnOfflineFailureWithoutCacheIntoAnEmptyCatalog() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> Result.failure(java.io.IOException("Offline")) }, {}, sortDispatcher = StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load(); runCurrent()
            assertTrue(model.uiState.value is FilteredBrowseUiState.Error)
            model.setViewMode(BrowseViewMode.LIST)
            model.setSort(BrowseSort.YEAR)
            runCurrent()
            model.setSortDescending(false)
            assertTrue(model.uiState.value is FilteredBrowseUiState.Error)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun aRetainedBrowseDestinationDropsThePreviousAccountsSavedItems() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var account = "first"
        val cache = object : FilteredBrowseCache {
            override var scopeKey = account
            override fun refreshScope(): Boolean = (account != scopeKey).also { if (it) scopeKey = account }
            override fun isCurrent(scope: String) = scope == account
            override suspend fun read() = if (account == "first") listOf(item("private-first-account")) else null
            override fun write(items: List<MediaItem>) = Unit
        }
        val model = FilteredBrowseViewModel(saved(), AppPreferences(memoryPreferences()),
            { _, _ -> Result.failure(java.io.IOException("Offline")) }, {}, cache, StandardTestDispatcher(testScheduler))
        val store = ViewModelStore().apply { put("browse", model) }
        try {
            model.load(); runCurrent()
            assertTrue(model.uiState.value is FilteredBrowseUiState.Loaded)
            account = "second"
            model.enter(null); runCurrent()
            assertTrue(model.uiState.value is FilteredBrowseUiState.Error)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

}
