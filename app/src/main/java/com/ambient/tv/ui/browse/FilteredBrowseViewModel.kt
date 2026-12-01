package com.ambient.tv.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.data.browse.BrowseReconnects
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.repository.MediaRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

enum class BrowseViewMode { GRID, LIST }
enum class BrowseSort { TITLE, YEAR }

sealed interface FilteredBrowseUiState {
    data object Loading : FilteredBrowseUiState
    data class Loaded(
        val title: String,
        val items: List<MediaItem>,
        val viewMode: BrowseViewMode,
        val sort: BrowseSort,
        val sortDescending: Boolean = false,
        val focusedRatingKey: String? = null,
        val playbackReturnRevision: Long = 0L,
    ) : FilteredBrowseUiState
    data class Error(val message: String) : FilteredBrowseUiState
}

@HiltViewModel
class FilteredBrowseViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val preferences: AppPreferences,
    private val readItems: suspend (String, String) -> Result<List<MediaItem>>,
    private val prepareRefresh: suspend (Set<String>) -> Unit,
    private val savedItems: FilteredBrowseCache? = null,
    private val sortDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    @Inject constructor(
        savedStateHandle: SavedStateHandle,
        repository: MediaRepository,
        preferences: AppPreferences,
        reconnects: BrowseReconnects,
        snapshots: com.ambient.tv.data.browse.DisplaySnapshots,
        scopes: com.ambient.tv.data.browse.BrowseScopes,
    ) : this(savedStateHandle, preferences,
        { kind, id -> when (kind) {
            "actor" -> repository.getItemsByActor(id)
            "collection" -> repository.getItemsByCollection(id)
            else -> Result.failure(IllegalArgumentException("Unknown browse filter"))
        } },
        { sources -> reconnects.prepareEntry(sources); Unit },
        ScopedFilteredBrowseCache(snapshots, scopes,
            com.ambient.tv.data.browse.mediaProvider(checkNotNull(savedStateHandle.get<String>("filterId"))),
            "${savedStateHandle.get<String>("kind")}:${savedStateHandle.get<String>("filterId")}"),
    )

    private val kind: String = checkNotNull(savedStateHandle.get<String>("kind"))
    private val id: String = checkNotNull(savedStateHandle.get<String>("filterId"))
    val reconnectSources: Set<String> = setOf(com.ambient.tv.data.browse.mediaProvider(id))
    val title: String = checkNotNull(savedStateHandle.get<String>("title"))
    private val stateKey = "browse:$kind:$id"
    /** Process-local initial focus is shared across the same actor/collection destination. */
    internal val focusScopeKey: String get() = savedItems?.scopeKey?.let { "$it:$stateKey" } ?: stateKey
    /** The selected layout is available before the first fetch completes. */
    val loadingViewMode: BrowseViewMode get() = viewMode()
    private var sourceItems: List<MediaItem> = emptyList()

    private val _uiState = MutableStateFlow<FilteredBrowseUiState>(FilteredBrowseUiState.Loading)
    val uiState: StateFlow<FilteredBrowseUiState> = _uiState.asStateFlow()
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    private val _refreshError = MutableStateFlow<String?>(null)
    val refreshError: StateFlow<String?> = _refreshError.asStateFlow()

    private var loadJob: Job? = null
    private var sortJob: Job? = null
    private var loadRevision = 0L
    private var playbackReturnRevision = 0L
    /** Immediate focus memory: Loaded is deliberately not emitted for every DPAD move. */
    private var sessionFocusedRatingKey: String? = null
    internal fun currentSessionFocus(): String? = sessionFocusedRatingKey

    /** Entry/reconnect callers already prepared this source's caches. */
    fun load() = load(refreshCaches = false)

    internal fun enter(returned: com.ambient.tv.ui.common.NavigationPlaybackReturn?) {
        if (savedItems?.isCurrent(savedItems.scopeKey) == false) { load(); return }
        val current = _uiState.value as? FilteredBrowseUiState.Loaded
        val prepared = current?.let { prepareFilteredBrowsePlaybackReturn(it, returned) }
        if (prepared == null) {
            load()
            return
        }
        loadRevision++
        loadJob?.cancel()
        loadJob = null
        _refreshing.value = false
        _refreshError.value = null
        playbackReturnRevision = prepared.playbackReturnRevision
        sessionFocusedRatingKey = prepared.focusedRatingKey
        preferences.setSectionFocus(focusScopeKey, checkNotNull(prepared.focusedRatingKey))
        _uiState.value = prepared
    }

    fun refresh() {
        if (_refreshing.value) return
        load(refreshCaches = true)
    }

    private fun load(refreshCaches: Boolean) {
        val revision = ++loadRevision
        loadJob?.cancel()
        if (savedItems?.refreshScope() == true) {
            sortJob?.cancel()
            sourceItems = emptyList()
            sessionFocusedRatingKey = null
            playbackReturnRevision = 0L
            _uiState.value = FilteredBrowseUiState.Loading
        }
        val requestScope = savedItems?.scopeKey
        _refreshing.value = true
        _refreshError.value = null
        if (_uiState.value !is FilteredBrowseUiState.Loaded) {
            _uiState.value = FilteredBrowseUiState.Loading
        }
        loadJob = viewModelScope.launch {
            try {
                if (_uiState.value !is FilteredBrowseUiState.Loaded) {
                    com.ambient.tv.util.suspendResult { savedItems?.read() }.getOrNull()?.let { cached ->
                        if (revision != loadRevision || !scopeCurrent(requestScope)) return@launch
                        publishFetchedItems(cached, revision, requestScope)
                    }
                }
                // Cache sorting now suspends; recheck the account and request before a network read.
                if (revision != loadRevision || !scopeCurrent(requestScope)) return@launch
                val result = com.ambient.tv.util.suspendResult {
                    if (refreshCaches) prepareRefresh(reconnectSources)
                    // Preparation can suspend across a server/account switch or a newer load.
                    currentCoroutineContext().ensureActive()
                    if (revision != loadRevision || !scopeCurrent(requestScope)) return@launch
                    readItems(kind, id).getOrThrow()
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (revision != loadRevision || !scopeCurrent(requestScope)) return@launch
                result.fold(
                    onSuccess = { savedItems?.write(it); publishFetchedItems(it, revision, requestScope) },
                    onFailure = {
                        if (_uiState.value !is FilteredBrowseUiState.Loaded) {
                            _uiState.value = FilteredBrowseUiState.Error(it.message.orEmpty())
                        } else _refreshError.value = it.message.orEmpty()
                    },
                )
            } finally {
                // A canceled older request must not clear the newer request's spinner.
                if (revision == loadRevision) _refreshing.value = false
            }
        }
    }

    fun setViewMode(mode: BrowseViewMode) {
        if (mode == viewMode()) return
        preferences.setSectionViewMode(stateKey, mode.name)
        val current = _uiState.value as? FilteredBrowseUiState.Loaded ?: return
        if (!scopeCurrent(savedItems?.scopeKey)) { load(); return }
        // A layout-only change does not alter the published item order.
        _uiState.value = current.copy(viewMode = mode, focusedRatingKey = preferences.sectionFocus(focusScopeKey))
        // A settings import can change the stored sort independently of the filter controls.
        if (requestedSort() != SortRequest(current.sort, current.sortDescending) && sortJob?.isActive != true) requestSort()
    }

    fun setSort(selectedSort: BrowseSort) {
        if (selectedSort == sort()) return
        val descending = selectedSort == BrowseSort.YEAR
        preferences.setSectionSort(stateKey, selectedSort.name)
        preferences.setSectionSortOrder(stateKey, if (descending) "DESCENDING" else "ASCENDING")
        requestSort()
    }

    fun setSortDescending(descending: Boolean) {
        preferences.setSectionSortOrder(stateKey, if (descending) "DESCENDING" else "ASCENDING")
        requestSort()
    }

    fun onItemFocused(item: MediaItem) {
        // Session memory is enough while browsing. Emitting Loaded here invalidates the
        // whole result grid on every D-pad step, even though only two tiles change focus.
        sessionFocusedRatingKey = item.ratingKey
        preferences.setSectionFocus(focusScopeKey, item.ratingKey)
    }

    /** A retained screen can return before its refresh finishes; publish its exit target once. */
    fun captureFocusForReturn() {
        val current = _uiState.value as? FilteredBrowseUiState.Loaded ?: return
        val focused = preferences.sectionFocus(focusScopeKey)
        if (current.focusedRatingKey != focused) _uiState.value = current.copy(focusedRatingKey = focused)
    }

    private fun viewMode() = preferences.sectionViewMode(stateKey)?.let { runCatching { BrowseViewMode.valueOf(it) }.getOrNull() } ?: BrowseViewMode.GRID
    private fun sort() = preferences.sectionSort(stateKey)?.let { runCatching { BrowseSort.valueOf(it) }.getOrNull() } ?: BrowseSort.TITLE

    private fun sortDescending(sort: BrowseSort): Boolean = when (preferences.sectionSortOrder(stateKey)) {
        "DESCENDING" -> true
        "ASCENDING" -> false
        else -> sort == BrowseSort.YEAR
    }

    private data class SortRequest(val sort: BrowseSort, val descending: Boolean)

    private fun requestedSort(): SortRequest {
        val sort = sort()
        return SortRequest(sort, sortDescending(sort))
    }

    private fun scopeCurrent(scope: String?): Boolean = scope == null || savedItems?.isCurrent(scope) == true

    private suspend fun sorted(items: List<MediaItem>, request: SortRequest): List<MediaItem> {
        val current = _uiState.value as? FilteredBrowseUiState.Loaded
        if (items === sourceItems && current != null &&
            current.sort == request.sort && current.sortDescending == request.descending
        ) return current.items
        return withContext(sortDispatcher) {
            val context = currentCoroutineContext()
            sortFilteredBrowseItems(items, request.sort, request.descending) { context.ensureActive() }
        }
    }

    /** Fetches and interactive sorting may overlap. Only commit the latest order for the current source. */
    private suspend fun publishItems(
        items: List<MediaItem>,
        valid: () -> Boolean,
        replaceSource: Boolean,
    ) {
        while (valid()) {
            val request = requestedSort()
            val ordered = sorted(items, request)
            currentCoroutineContext().ensureActive()
            if (!valid()) return
            // Settings can change while a large sort is on the worker. Never publish an obsolete order.
            if (request != requestedSort()) continue
            if (replaceSource) {
                sortJob?.cancel()
                sourceItems = items
            }
            _uiState.value = FilteredBrowseUiState.Loaded(
                title, ordered, viewMode(), request.sort, request.descending,
                preferences.sectionFocus(focusScopeKey), playbackReturnRevision,
            )
            return
        }
    }

    private suspend fun publishFetchedItems(items: List<MediaItem>, revision: Long, scope: String?) {
        publishItems(items, valid = { revision == loadRevision && scopeCurrent(scope) }, replaceSource = true)
    }

    private fun requestSort() {
        if (_uiState.value !is FilteredBrowseUiState.Loaded) return
        val scope = savedItems?.scopeKey
        if (!scopeCurrent(scope)) { load(); return }
        val items = sourceItems
        sortJob?.cancel()
        sortJob = viewModelScope.launch {
            publishItems(items, valid = { items === sourceItems && scopeCurrent(scope) }, replaceSource = false)
        }
    }
}
