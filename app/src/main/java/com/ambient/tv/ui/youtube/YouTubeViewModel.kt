package com.ambient.tv.ui.youtube

import com.ambient.tv.notifications.notifyLogin
import com.ambient.tv.notifications.NoticePhase

import com.ambient.tv.data.browse.BrowseLoadCoordinator
import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.util.suspendResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.MediaSelectionPreferences
import com.ambient.tv.youtube.YouTubeItem
import com.ambient.tv.youtube.YouTubeRow
import com.ambient.tv.youtube.YouTubeContentCache
import com.ambient.tv.youtube.YouTubeRowPaging
import com.ambient.tv.youtube.YouTubeFirstSections
import com.ambient.tv.youtube.appendYouTubeSections
import com.ambient.tv.youtube.IncompleteYouTubeFeedException
import com.ambient.tv.youtube.SmartTubeSignInRequiredException
import com.ambient.tv.youtube.smartTubeAuthRejected
import com.ambient.tv.youtube.smartTubeFeedNeedsAccount
import com.ambient.tv.youtube.smartTubeEmptyFeedNeedsAttention
import com.ambient.tv.youtube.smartTubePrivateFeedForbidden
import com.ambient.tv.notifications.sanitizeFailureDetail
import com.ambient.tv.youtube.YouTubeVisitPin
import com.ambient.tv.youtube.YouTubeTopRowPrefill
import com.ambient.tv.youtube.youtubeRowsAfterContinuation
import com.ambient.tv.youtube.youtubeRowsAfterRefresh
import com.ambient.tv.youtube.youtubeRowsAfterPartialRefresh
import com.ambient.tv.youtube.refreshYouTubeRowExtents
import com.ambient.tv.youtube.withYouTubeRefreshBatches
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.ui.common.DeferredBrowsePublisher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class YouTubeFeed(val key: String) {
    HOME("home"), SUBSCRIPTIONS("subscriptions"), CHANNELS("channels"), HISTORY("history"),
    PLAYLISTS("playlists"), SHORTS("shorts"), MUSIC("music"),
    NEWS("news"), GAMING("gaming"), LIVE("live"), KIDS("kids");

    companion object { fun fromKey(key: String) = entries.firstOrNull { it.key == key } }
}

/** YouTube has no poster artwork, so deliberately excludes Plex's poster/grid modes. */
enum class YouTubeViewMode { LANDSCAPE, LIST, INFO_LIST, WALL, CINEMATIC }

/** The UI never equates an empty response or HTTP 403 with a revoked session. */
enum class YouTubeAccountAttention { LOGIN_REQUIRED, CHECK_ACCOUNT }

data class YouTubeUiState(
    val available: Boolean = true,
    val loading: Boolean = true,
    /** Full feed/channel/search request, including retained-row continuation. */
    val refreshing: Boolean = false,
    /** A manual reload failed while the existing rows remain usable. */
    val refreshError: String? = null,
    /** A session rejection, or a repeatedly empty personalized feed worth checking. */
    val accountAttention: YouTubeAccountAttention? = null,
    val authBusy: Boolean = false,
    val signedIn: Boolean = false,
    val accountProfile: com.ambient.tv.youtube.YouTubeAccountProfile? = null,
    val feed: YouTubeFeed = YouTubeFeed.HOME,
    val viewMode: YouTubeViewMode = YouTubeViewMode.LANDSCAPE,
    val sort: YouTubeSort = YouTubeSort.DEFAULT,
    val sortDescending: Boolean = false,
    val filter: YouTubeFilter = YouTubeFilter.ALL,
    val gridColumns: Int = 8,
    val listRows: Int = 7,
    val mediaSelectionBehaviorKey: String = MediaSelectionPreferences.PLAY,
    val visibleFeeds: List<YouTubeFeed> = listOf(YouTubeFeed.HOME),
    val query: String = "",
    val rows: List<YouTubeRow> = emptyList(),
    /** A player return is a new focus target even when the visible row list is unchanged. */
    val returnFocusRevision: Int = 0,
    /** Rows whose next page loads because focus neared their end (end-of-row placeholders). */
    val loadingRows: Set<String> = emptySet(),
    val error: String? = null,
    val signInCode: String? = null,
    /** Incremented only when an inline SmartTube sign-in has actually completed. */
    val completedSignInId: Int = 0,
    /** Channel page: header of the channel whose rows are shown instead of a feed. */
    val channel: com.ambient.tv.youtube.YouTubeChannelInfo? = null,
)

@HiltViewModel
class YouTubeViewModel @Inject constructor(
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val engine: SmartTubeEngine,
    private val preferences: AppPreferences,
    private val contentCache: YouTubeContentCache,
    private val playbackContext: YouTubeBrowsePlaybackContext,
    private val loadCoordinator: BrowseLoadCoordinator,
    private val warmFeeds: YouTubeWarmFeeds,
) : ViewModel() {
    /** Set on the channel page route: the screen shows that channel instead of a feed. */
    private val channelId: String? = savedStateHandle.get<String>("channelId")?.takeIf(String::isNotBlank)
    // Render the requested destination from its first frame; no brief Home chip focus.
    private val entryFeed = initialYouTubeBrowseFeed(
        savedStateHandle.get<String>("feedKey"),
        preferences.youtubeStartFeedKey,
        preferences.youtubeFeedKeys,
        channelId != null,
    )
    // All channel pages share one view setup instead of one per visited channel.
    private fun stateKey(feed: YouTubeFeed) = if (channelId != null) "youtube:channel" else "youtube:${feed.key}"
    // Persisted selection may belong to an earlier app session. Start a fresh feed at the
    // first card; only restore an item after it has actually held focus on this screen.
    private val visitedFocusKeys = mutableSetOf<String>()
    private var playbackSessionToken: Long? = null
    private val displaySnapshots = YouTubeDisplaySnapshotCache()
    internal fun displayedContent(state: YouTubeUiState = _uiState.value): YouTubeDisplaySnapshot =
        displaySnapshots.get(state.rows, state.sort, state.filter, state.sortDescending)
    /** Available before enter(): reading a return never consumes it or changes preferences. */
    val pendingPlaybackReturn: StateFlow<YouTubeBrowsePlaybackContext.ReturnSnapshot?> = playbackContext.pendingReturn
    internal fun preparePlaybackReturn(
        state: YouTubeUiState = _uiState.value,
        pending: YouTubeBrowsePlaybackContext.ReturnSnapshot? = pendingPlaybackReturn.value,
        returnRevision: Int?,
    ): PreparedYouTubeBrowseReturn? {
        val snapshot = pending ?: return null
        if (returnRevision == null || snapshot.revision != returnRevision ||
            snapshot.sessionToken != playbackSessionToken) return null
        return prepareYouTubeBrowseReturn(
            scope = youtubeBrowseReturnScope(state.feed.key, channelId, state.query),
            cacheRevision = contentCache.revision(),
            pending = snapshot,
            sort = state.sort,
            filter = state.filter,
            descending = state.sortDescending,
        )
    }
    fun focusedVideoId(feed: YouTubeFeed): String? = stateKey(feed).takeIf { it in visitedFocusKeys }
        ?.let(preferences::sectionFocus)
    fun focusedRowId(feed: YouTubeFeed): String? = stateKey(feed).takeIf { it in visitedFocusKeys }
        ?.let(preferences::sectionFocusRow)
    fun onItemFocused(feed: YouTubeFeed, rowId: String?, videoId: String) {
        visitedFocusKeys += stateKey(feed)
        preferences.setSectionFocusSnapshot(stateKey(feed), videoId, rowId)
        scheduleRowContinuation(rowId, videoId)
    }

    /** Capture exactly the visible row or flattened grid, not watch history or suggestions. */
    fun playbackToken(videoId: String, sectioned: Boolean = true): Long? {
        // Opening a channel tile is navigation, not a new playback queue.
        if (com.ambient.tv.youtube.youtubeChannelIdOf(videoId) != null) return null
        val state = _uiState.value
        val rows = displayedContent(state).rows
        val preferredRow = focusedRowId(state.feed)
        val row = youtubePlaybackSourceRow(rows, videoId, preferredRow, sectioned)
        val sourceRowId = rows.firstOrNull {
            it.id == preferredRow && it.items.any { item -> item.videoId == videoId }
        }?.id ?: rows.firstOrNull { it.items.any { item -> item.videoId == videoId } }?.id
        return playbackContext.start(
            displayedContentKey, row, videoId,
            continuationRowIds = if (sectioned) listOfNotNull(row?.id) else rows.map { it.id },
            returnRowId = sourceRowId,
            sort = state.sort, filter = state.filter, descending = state.sortDescending,
            sourceRows = state.rows,
        ).also { playbackSessionToken = it }
    }

    private fun restorePlayedFocus(returnRevision: Int?): Boolean {
        val current = _uiState.value
        val pending = pendingPlaybackReturn.value ?: return false
        val prepared = preparePlaybackReturn(current, pending, returnRevision) ?: return false
        return playbackContext.commitReturn(pending.scope, prepared.revision) { snapshot ->
            // A request started before playback must not replace this visit afterwards or
            // release its pin as a first-load result. The return is already a complete entry.
            contentGeneration++
            rowPublisher.cancelPending()
            contentJob?.cancel()
            contentJob = null
            visibleViewportEnds.clear()
            val key = stateKey(current.feed)
            visitedFocusKeys += key
            preferences.setSectionFocusSnapshot(key, snapshot.target.videoId, snapshot.target.rowId)
            displayedContentKey = snapshot.scope
            // Player-loaded pages and the final selection are ready before removing the
            // non-consuming preview. Later background results keep this exact visit.
            visitPin.begin(snapshot.scope, snapshot.cacheRevision, snapshot.rows, explicit = false)
            _uiState.value = current.copy(
                rows = snapshot.rows,
                loading = false,
                refreshing = false,
                refreshError = null,
                loadingRows = emptySet(),
                error = null,
                returnFocusRevision = prepared.revision,
            )
            // Scrolling after return still continues the original source; reset any work
            // whose paging token belonged to the pre-player snapshot.
            armPaging(snapshot.scope, snapshot.cacheRevision)
        }
    }

    // --- Row continuation (SmartTube loads rows page by page, like its BrowsePresenter) -------

    private val paging = YouTubeRowPaging(android.os.SystemClock::uptimeMillis)
    private var pagingRevision = 0L
    private var focusedRowId: String? = null
    private var focusLoadRowId: String? = null
    private var focusLoadJob: Job? = null
    private var initialPagingJob: Job? = null
    private val rowLoadJobs = HashMap<String, Job>()
    /** Limit concurrent API pages even when several visible TV rows request a continuation. */
    private val continuationPermits = Semaphore(YouTubeRowPaging.MAX_INITIAL_PARALLEL)
    /** The user may already have scrolled to a tail while the first feed request is in flight. */
    private val visibleViewportEnds = linkedMapOf<String, Pair<Int, Boolean>>()
    /** Home sections below the loaded ones: one page at a time when the view nears the last rows. */
    private var sectionLoadJob: Job? = null
    /** Uptime of the last failed section page; null: none failed (no retry pause). */
    private var sectionFailedAt: Long? = null

    /** Register before starting: Main.immediate may otherwise complete a job before assignment. */
    private fun startRowContinuation(rowId: String, showPlaceholder: Boolean) {
        if (rowId in rowLoadJobs) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try { continuationPermits.withPermit { continueRow(rowId, showPlaceholder) } }
            finally {
                // A cancelled old feed must not remove the new feed's job with the same row ID.
                if (rowLoadJobs[rowId] === coroutineContext[Job]) rowLoadJobs.remove(rowId)
            }
        }
        rowLoadJobs[rowId] = job
        job.start()
    }

    /** Discards every row continuation state; [session] arms paging for that feed/search key. */
    private fun resetPaging(session: String?, revision: Long = pagingRevision) {
        focusLoadJob?.cancel()
        sectionLoadJob?.cancel()
        sectionLoadJob = null
        initialPagingJob?.cancel()
        rowLoadJobs.values.forEach { it.cancel() }
        rowLoadJobs.clear()
        paging.reset(session)
        pagingRevision = revision
        if (_uiState.value.loadingRows.isNotEmpty()) _uiState.value = _uiState.value.copy(loadingRows = emptySet())
    }

    /** After a completed load: rows below SmartTube's minimum continue once, two at a time, while the user rests. */
    private fun armPaging(session: String, revision: Long) {
        resetPaging(session, revision)
        // Re-evaluate visible tails: their LazyListState need not scroll again after the
        // pagination session is armed, so snapshotFlow would not emit a second time.
        visibleViewportEnds.toMap().forEach { (id, tail) ->
            onViewportNearEnd(id.takeUnless { it == "__flat" }, tail.first, tail.second)
        }
        val candidates = paging.initialCandidates(_uiState.value.rows)
        if (candidates.isEmpty()) return
        initialPagingJob = viewModelScope.launch {
            coroutineScope {
                candidates.forEach { rowId ->
                    launch {
                        // Background prefill must not monopolize both permits while awaiting
                        // idle input: focused/visible rows need to load promptly instead.
                        awaitQuietInput()
                        continuationPermits.withPermit {
                            continueRow(rowId, showPlaceholder = false)
                        }
                    }
                }
            }
        }
    }

    private fun scheduleRowContinuation(rowId: String?, videoId: String) {
        val grid = rowId == null
        val displayed = displayedContent()
        val target = rowId ?: displayed.row(null)?.id
        focusedRowId = target
        maybeContinueSections(rowId ?: _uiState.value.rows.firstOrNull { row -> row.items.any { it.videoId == videoId } }?.id)
        if (target == null || paging.session == null) { focusLoadJob?.cancel(); return }
        // Horizontal moves inside the pending row keep its timer; leaving the row cancels it,
        // so passing rows vertically never starts a request.
        if (focusLoadJob?.isActive == true && focusLoadRowId == target) return
        focusLoadJob?.cancel()
        val visible = displayed.row(target)?.items ?: return
        val index = displayed.itemIndex(target, videoId)
        if (!paging.shouldLoadOnFocus(target, index, visible.size, grid) || target in rowLoadJobs) return
        focusLoadRowId = target
        focusLoadJob = viewModelScope.launch {
            delay(YouTubeRowPaging.FOCUS_SETTLE_MS)
            BrowseWorkBudget.awaitScrollIdle()
            if (focusedRowId != target || target in rowLoadJobs) return@launch
            startRowContinuation(target, showPlaceholder = true)
        }
    }

    /** Touch scroll has no focused card: page the source row when its visible tail approaches the end. */
    fun onViewportNearEnd(rowId: String?, lastVisibleIndex: Int, grid: Boolean) {
        if (lastVisibleIndex < 0) return
        visibleViewportEnds[rowId ?: "__flat"] = lastVisibleIndex to grid
        if (paging.session == null) return
        maybeContinueSections(rowId)
        val state = _uiState.value
        if (state.loading || !state.available) return
        val displayed = displayedContent(state)
        val visible = displayed.row(rowId) ?: return
        val sourceSize = displayed.sourceSize(visible.id) ?: return
        if (!paging.shouldLoadOnFocus(visible.id, lastVisibleIndex.coerceAtMost(visible.items.lastIndex),
                visible.items.size, grid) ||
            !paging.canLoad(visible.id, sourceSize) || visible.id in rowLoadJobs) return
        startRowContinuation(visible.id, showPlaceholder = true)
    }

    /**
     * Like SmartTube's own browse rows: Home shows its first section page, and the next page is
     * requested once a card of one of the last [SECTION_PREFETCH_ROWS] rows is focused or visible.
     */
    private fun maybeContinueSections(rowId: String?) {
        val session = paging.session ?: return
        if (session != "feed:home" || channelId != null || _uiState.value.query.isNotBlank()) return
        if (sectionLoadJob?.isActive == true || !engine.hasMoreSections(session)) return
        if (youtubeSectionRetryPaused(sectionFailedAt, android.os.SystemClock.uptimeMillis())) return
        val rows = _uiState.value.rows
        val index = rows.indexOfFirst { it.id == rowId }
        if (index < 0 || index < rows.size - SECTION_PREFETCH_ROWS) return
        val token = paging.token
        val revision = pagingRevision
        sectionLoadJob = viewModelScope.launch {
            val page = try {
                continuationPermits.withPermit { engine.continueSections(session) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                sectionFailedAt = android.os.SystemClock.uptimeMillis()
                Timber.tag("youtube-rows").w(error, "Home sections continuation failed; retry after %d ms", YouTubeRowPaging.RETRY_AFTER_MS)
                null
            } ?: return@launch
            if (paging.token != token || displayedContentKey != session || pagingRevision != revision) return@launch
            // Append below the rows in one update once D-pad input has quietened.
            BrowseWorkBudget.awaitQuietWindow(quietMs = 160L, maxWaitMs = 1_000L)
            if (paging.token != token || displayedContentKey != session || pagingRevision != revision ||
                contentCache.revision() != revision) return@launch
            if (page.rows.isEmpty()) {
                // Everything on the page was filtered (e.g. a Shorts shelf): its key has moved on,
                // and with no new row nothing would report the end again. Ask for the next page.
                sectionLoadJob = null
                if (page.hasMore) visibleViewportEnds.keys.toList().forEach { id -> maybeContinueSections(id.takeUnless { it == "__flat" }) }
                return@launch
            }
            contentCache.appendSections(session, page.rows, revision)
            _uiState.value = _uiState.value.copy(rows = appendYouTubeSections(_uiState.value.rows, page.rows))
            Timber.tag("youtube-rows").d("Home sections appended: +%d rows (more=%s)", page.rows.size, page.hasMore)
            // A short page may still leave the end in view: continue from the reported tails.
            sectionLoadJob = null
            visibleViewportEnds.keys.toList().forEach { id -> maybeContinueSections(id.takeUnless { it == "__flat" }) }
        }
    }

    private suspend fun awaitQuietInput() =
        BrowseWorkBudget.awaitQuietWindow(quietMs = 600L, maxWaitMs = Long.MAX_VALUE)

    private suspend fun continueRow(rowId: String, showPlaceholder: Boolean) {
        val session = paging.session ?: return
        val row = _uiState.value.rows.firstOrNull { it.id == rowId } ?: return
        if (!paging.begin(rowId, row.items.size)) return
        val token = paging.token
        val revision = pagingRevision
        if (showPlaceholder) _uiState.value = _uiState.value.copy(loadingRows = _uiState.value.loadingRows + rowId)
        var finished = false
        try {
            // Pages of only duplicates or unplayable entries (shorts shelves, playlists) still
            // carry a next page key; skip a few of them instead of ending the row early.
            val known = row.items.mapTo(HashSet()) { it.videoId }
            var page = engine.continueRow(session, rowId)
            var skipped = 0
            while (page != null && page.hasMore && page.items.none { it.videoId !in known } && skipped < YouTubeRowPaging.MAX_EMPTY_PAGES) {
                if (paging.token != token) return
                skipped++
                page = engine.continueRow(session, rowId)
            }
            if (paging.token != token) return
            // Even a focused row can receive a large continuation while the user is rapidly
            // navigating across sections. Append as one update only after the input quiets.
            if (_uiState.value.rows.isNotEmpty()) {
                BrowseWorkBudget.awaitQuietWindow(quietMs = 160L, maxWaitMs = 1_000L)
            }
            if (paging.token != token || displayedContentKey != session || pagingRevision != revision ||
                contentCache.revision() != revision) return
            val before = _uiState.value.rows.firstOrNull { it.id == rowId }?.items?.size ?: 0
            val pageItems = page?.items?.takeIf { it.isNotEmpty() }
            // The cache follows the newest feed; a pinned visit appends to the rows on screen.
            val cachedRows = pageItems?.let { contentCache.appendItems(session, rowId, it, revision) }
            val rows = if (pageItems == null) _uiState.value.rows
                else youtubeRowsAfterContinuation(_uiState.value.rows, cachedRows, rowId, pageItems, pinned(session))
            val after = rows.firstOrNull { it.id == rowId }?.items?.size ?: 0
            if (com.ambient.tv.youtube.youtubeContinuationStalled(page, before, after))
                paging.fail(rowId, token)
            else paging.finish(rowId, token, page, after)
            finished = true
            Timber.tag("youtube-rows").d("Row %s continued: +%d items (total %d, more=%s)", rowId, after - before, after, page?.hasMore)
            // One state update: appended items and removed placeholders arrive together.
            _uiState.value = _uiState.value.copy(rows = rows, loadingRows = _uiState.value.loadingRows - rowId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            paging.fail(rowId, token)
            finished = true
            Timber.tag("youtube-rows").w(error, "Row %s continuation failed; retry after %d ms", rowId, YouTubeRowPaging.RETRY_AFTER_MS)
        } finally {
            if (!finished) paging.abort(rowId, token)
            // An obsolete continuation must not remove a replacement feed's placeholder.
            if (paging.token == token && pagingRevision == revision && rowId in _uiState.value.loadingRows) {
                _uiState.value = _uiState.value.copy(loadingRows = _uiState.value.loadingRows - rowId)
            }
        }
    }
    private fun viewMode(feed: YouTubeFeed): YouTubeViewMode = preferences.sectionViewMode(stateKey(feed))
        ?.let { runCatching { YouTubeViewMode.valueOf(it) }.getOrNull() } ?: YouTubeViewMode.LANDSCAPE
    private fun sort(feed: YouTubeFeed): YouTubeSort = preferences.sectionSort(stateKey(feed))
        ?.let { runCatching { YouTubeSort.valueOf(it) }.getOrNull() } ?: YouTubeSort.DEFAULT
    private fun storedDescending(feed: YouTubeFeed, sort: YouTubeSort): Boolean = when (preferences.sectionSortOrder(stateKey(feed))) {
        "DESCENDING" -> true
        "ASCENDING" -> false
        else -> sort == YouTubeSort.DURATION
    }
    private fun filter(feed: YouTubeFeed): YouTubeFilter = preferences.sectionFilter(stateKey(feed))
        ?.let { runCatching { YouTubeFilter.valueOf(it) }.getOrNull() } ?: YouTubeFilter.ALL
    private val configuredFeeds: List<YouTubeFeed>
        get() = preferences.youtubeFeedKeys.mapNotNull(YouTubeFeed::fromKey).ifEmpty { listOf(YouTubeFeed.HOME) }

    private fun gridColumns(feed: YouTubeFeed, mode: YouTubeViewMode = viewMode(feed)): Int =
        preferences.layoutGridColumns(stateKey(feed), mode.name)
    private fun listRows(feed: YouTubeFeed, mode: YouTubeViewMode = viewMode(feed)): Int =
        preferences.layoutListRows(stateKey(feed), mode.name)
    private val _uiState = MutableStateFlow(
        YouTubeUiState(
            available = engine.available,
            visibleFeeds = configuredFeeds,
            feed = entryFeed,
            viewMode = viewMode(entryFeed),
            sort = sort(entryFeed),
            sortDescending = storedDescending(entryFeed, sort(entryFeed)),
            filter = filter(entryFeed),
            gridColumns = gridColumns(entryFeed),
            listRows = listRows(entryFeed),
            mediaSelectionBehaviorKey = preferences.youtubeMediaSelectionBehaviorKey,
            channel = channelId?.let {
                com.ambient.tv.youtube.YouTubeChannelInfo(
                    channelId = it,
                    title = savedStateHandle.get<String>("title")?.takeIf(String::isNotBlank),
                    avatarUrl = savedStateHandle.get<String>("avatar")?.takeIf(String::isNotBlank),
                    subscribed = engine.subscriptionOverride(it),
                )
            },
        ),
    )
    private var signInWatchJob: Job? = null
    private var contentJob: Job? = null
    private var contentGeneration = 0L
    private var manualHomeGeneration: Long? = null
    private var displayedContentKey: String? = null
    /** Tiles shown from the cache stay still for this visit; refreshes only update the cache. */
    private val visitPin = YouTubeVisitPin()
    /** Cache revision of the previous load: a change means an account or language switch. */
    private var lastLoadRevision: Long? = null
    private var entered = false
    private var lastHandledHomeSelection = YouTubeHomeSelection.requests.value
    val uiState: StateFlow<YouTubeUiState> = _uiState.asStateFlow()

    private data class RowPublication(
        val key: String,
        val generation: Long,
        val revision: Long,
        val rows: List<YouTubeRow>,
        val signedIn: Boolean? = null,
        val final: Boolean = false,
    )

    // The cached first result is immediate. Once tiles are visible, incoming feed batches
    // and the final response use one conflated publication at the next D-pad idle window.
    // Never mutate Compose rows repeatedly while a LazyColumn is gliding between sections.
    private val rowPublisher = DeferredBrowsePublisher(
        scope = viewModelScope,
        deferWhile = { _uiState.value.rows.isNotEmpty() && BrowseWorkBudget.recentlyInteracting(160L) },
        awaitPublishWindow = {
            if (_uiState.value.rows.isNotEmpty()) {
                BrowseWorkBudget.awaitQuietWindow(quietMs = 160L, maxWaitMs = 1_000L)
            }
        },
        onPublish = ::applyRowPublication,
    )

    private fun applyRowPublication(update: RowPublication) {
        if (update.generation != contentGeneration || displayedContentKey != update.key ||
            contentCache.revision() != update.revision) return

        val current = _uiState.value
        // Reuse the old list when the response only changed loading/sign-in flags. This also
        // prevents identical cached items from disappearing/reappearing after every refresh.
        val unchangedRows = current.rows === update.rows || current.rows == update.rows
        val signed = update.signedIn ?: current.signedIn
        val gotContent = update.rows.any { it.items.isNotEmpty() }
        if (gotContent && update.key == "feed:home") engine.clearAccountAttention()
        if (!unchangedRows || current.loading || current.error != null ||
            current.signedIn != signed || (gotContent && current.accountAttention != null)) {
            _uiState.value = current.copy(
                rows = if (unchangedRows) current.rows else update.rows,
                signedIn = signed,
                loading = false,
                error = null,
                accountAttention = if (gotContent) null else current.accountAttention,
            )
        }
        if (update.final) armPaging(update.key, update.revision)
    }

    init {
        viewModelScope.launch {
            engine.subscriptionChanges.collect { changes ->
                val channel = _uiState.value.channel ?: return@collect
                val updated = channel.withSubscriptionChanges(changes)
                if (updated != channel) _uiState.value = _uiState.value.copy(channel = updated)
            }
        }
    }

    fun enter(initialFeedKey: String?, returnRevision: Int? = null) {
        val firstEntry = !entered
        if (firstEntry) {
            entered = true
            val feed = initialFeedKey?.let(YouTubeFeed::fromKey)?.takeIf { it in configuredFeeds }
            if (feed != null && feed != _uiState.value.feed) { selectFeed(feed); return }
        }
        val playbackReturn = restorePlayedFocus(returnRevision)
        val current = _uiState.value
        val request = YouTubeHomeSelection.requests.value
        val homeSelection = channelId == null && current.feed == YouTubeFeed.HOME &&
            request > lastHandledHomeSelection
        if (homeSelection) {
            lastHandledHomeSelection = request
            // Clicking Home while search is open must return to the Home feed, not re-run search.
            if (current.query.isNotBlank()) {
                _uiState.value = current.copy(query = "")
                load(YouTubeFeed.HOME, preserveExtent = true, manual = true)
                return
            }
        }
        if (youtubeShouldRefreshOnEntry(current.feed, firstEntry, channelId != null, homeSelection, playbackReturn)) {
            refresh(manual = homeSelection)
        }
    }

    /** Handle a Home click even when Navigation keeps the already visible route alive. */
    fun onHomeSelected(request: Long) {
        if (request <= lastHandledHomeSelection || !entered || channelId != null ||
            _uiState.value.feed != YouTubeFeed.HOME) return
        lastHandledHomeSelection = request
        if (_uiState.value.query.isNotBlank()) {
            _uiState.value = _uiState.value.copy(query = "")
            load(YouTubeFeed.HOME, preserveExtent = true, manual = true)
        } else {
            refresh(manual = true)
        }
    }

    fun refresh() = refresh(manual = false)
    fun reload() {
        val current = _uiState.value
        if (current.authBusy) return
        val home = channelId == null && current.feed == YouTubeFeed.HOME && current.query.isBlank()
        // A user-requested Home refetch must not be swallowed by a background refresh.
        if (current.refreshing || contentJob?.isActive == true) {
            if (!home || manualHomeGeneration == contentGeneration) return
        }
        refresh(manual = true)
    }
    private fun refresh(manual: Boolean) {
        val current = _uiState.value
        if (current.query.trim().length >= 2) search(current.query, preserveExtent = true, manual = manual)
        else load(current.feed, preserveExtent = true, manual = manual)
    }
    fun selectFeed(feed: YouTubeFeed) {
        val nextSort = sort(feed)
        _uiState.value = _uiState.value.copy(
            feed = feed,
            viewMode = viewMode(feed),
            gridColumns = gridColumns(feed),
            listRows = listRows(feed),
            sort = nextSort,
            sortDescending = storedDescending(feed, nextSort),
            filter = filter(feed),
            query = "",
            signInCode = null,
        )
        load(feed)
    }
    fun selectFeedKey(key: String) {
        val feed = YouTubeFeed.fromKey(key) ?: return
        if (feed != _uiState.value.feed || _uiState.value.query.isNotEmpty()) selectFeed(feed)
    }
    fun selectViewMode(mode: YouTubeViewMode) {
        val feed = _uiState.value.feed
        preferences.setSectionViewMode(stateKey(feed), mode.name)
        _uiState.value = _uiState.value.copy(
            viewMode = mode, gridColumns = gridColumns(feed, mode), listRows = listRows(feed, mode),
        )
    }
    fun selectSort(sort: YouTubeSort) {
        val descending = sort == YouTubeSort.DURATION
        val key = stateKey(_uiState.value.feed)
        preferences.setSectionSort(key, sort.name)
        preferences.setSectionSortOrder(key, if (descending) "DESCENDING" else "ASCENDING")
        _uiState.value = _uiState.value.copy(sort = sort, sortDescending = descending)
    }
    fun selectSortDescending(descending: Boolean) {
        preferences.setSectionSortOrder(stateKey(_uiState.value.feed), if (descending) "DESCENDING" else "ASCENDING")
        _uiState.value = _uiState.value.copy(sortDescending = descending)
    }
    fun selectFilter(filter: YouTubeFilter) {
        preferences.setSectionFilter(stateKey(_uiState.value.feed), filter.name)
        _uiState.value = _uiState.value.copy(filter = filter)
    }
    fun setGridColumns(columns: Int) {
        val current = _uiState.value
        preferences.setLayoutGridColumns(stateKey(current.feed), current.viewMode.name, columns)
        _uiState.value = current.copy(gridColumns = gridColumns(current.feed, current.viewMode))
    }
    fun setListRows(rows: Int) {
        val current = _uiState.value
        preferences.setLayoutListRows(stateKey(current.feed), current.viewMode.name, rows)
        _uiState.value = current.copy(listRows = listRows(current.feed, current.viewMode))
    }
    fun setMediaSelectionBehavior(value: String) {
        preferences.youtubeMediaSelectionBehaviorKey = value
        _uiState.value = _uiState.value.copy(mediaSelectionBehaviorKey = preferences.youtubeMediaSelectionBehaviorKey)
    }
    fun toggleSubscription() {
        val channel = _uiState.value.channel?.takeIf { it.subscribed != null } ?: return
        if (!_uiState.value.signedIn) return
        viewModelScope.launch {
            engine.toggleSubscription(channel) { subscribed ->
                _uiState.value = _uiState.value.copy(channel = _uiState.value.channel?.copy(subscribed = subscribed))
            }
        }
    }

    fun onQueryChanged(value: String) {
        val previousQuery = _uiState.value.query
        _uiState.value = _uiState.value.copy(query = value)
        if (value.trim().length >= 2) {
            search(value)
        } else if (channelId == null && _uiState.value.feed == YouTubeFeed.HOME) {
            // Typing a single character or closing a search is not a Home selection.
            if (youtubeRestoreHomeAfterSearch(previousQuery, value)) restoreCachedHome()
        } else {
            load(_uiState.value.feed)
        }
    }

    private fun restoreCachedHome() {
        val key = "feed:home"
        val snapshot = contentCache.get(key)
        if (snapshot.isNullOrEmpty()) {
            load(YouTubeFeed.HOME)
            return
        }
        ++contentGeneration
        contentJob?.cancel()
        visibleViewportEnds.clear()
        resetPaging(null)
        visitPin.release()
        displayedContentKey = key
        _uiState.value = _uiState.value.copy(
            rows = snapshot, loading = false, refreshing = false,
            error = null, refreshError = null,
        )
    }

    fun requestSignIn() {
        if (!engine.available || _uiState.value.signedIn || _uiState.value.authBusy) return
        notifyLogin("youtube", NoticePhase.WORKING)
        viewModelScope.launch {
            val feeds = configuredFeeds
            val selected = _uiState.value.feed.takeIf { it in feeds } ?: feeds.first()
            if (selected != _uiState.value.feed || _uiState.value.visibleFeeds != feeds) {
                _uiState.value = _uiState.value.copy(feed = selected, visibleFeeds = feeds)
            }
            _uiState.value = _uiState.value.copy(authBusy = true, error = null, accountAttention = null)
            suspendResult { engine.requestSignInCode() }.onSuccess { code ->
                val signed = suspendResult { engine.isSignedIn() }.getOrDefault(false)
                if (signed) {
                    completeSignIn()
                } else {
                    _uiState.value = _uiState.value.copy(authBusy = false, signInCode = code, signedIn = false)
                    if (code != null) watchForCompletedSignIn() else notifyLogin("youtube", NoticePhase.ERROR)
                }
            }.onFailure { e ->
                notifyLogin("youtube", NoticePhase.ERROR)
                _uiState.value = _uiState.value.copy(authBusy = false, error = e.userMessage())
            }
        }
    }

    /**
     * Explicit recovery from a rejected/expired SmartTube account. Removing the old upstream
     * account first is necessary: its isSigned() flag can still be true for a rejected token,
     * which would otherwise make the new OAuth code look instantly completed.
     */
    fun reconnectAccount() {
        if (!engine.available || _uiState.value.authBusy) return
        signInWatchJob?.cancel()
        signInWatchJob = null
        ++contentGeneration
        contentJob?.cancel()
        rowPublisher.cancelPending()
        resetPaging(null)
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                authBusy = true, signInCode = null, error = null, refreshError = null,
            )
            suspendResult { engine.signOut() }
                .onSuccess {
                    contentCache.clear()
                    visitPin.release()
                    _uiState.value = _uiState.value.copy(
                        authBusy = false, signedIn = false, accountProfile = null,
                        rows = emptyList(), loading = false, refreshing = false,
                        accountAttention = null,
                    )
                    com.ambient.tv.data.local.LoginStateSignal.changed()
                    requestSignIn()
                }
                .onFailure { error ->
                    notifyLogin("youtube", NoticePhase.ERROR)
                    _uiState.value = _uiState.value.copy(
                        authBusy = false, loading = false, refreshing = false,
                        error = error.userMessage(), accountAttention = YouTubeAccountAttention.CHECK_ACCOUNT,
                    )
                }
        }
    }

    fun signOut() {
        if (!engine.available || !_uiState.value.signedIn || _uiState.value.authBusy) return
        signInWatchJob?.cancel()
        signInWatchJob = null
        ++contentGeneration
        contentJob?.cancel()
        visitPin.release()
        _uiState.value = _uiState.value.copy(loading = false, refreshing = false, refreshError = null)
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(authBusy = true, signInCode = null, error = null)
            suspendResult { engine.signOut() }
                .onSuccess {
                    notifyLogin("youtube", NoticePhase.INFO)
                    contentCache.clear()
                    _uiState.value = _uiState.value.copy(
                        authBusy = false,
                        signedIn = false,
                        accountProfile = null,
                        rows = emptyList(),
                        query = "",
                        accountAttention = null,
                    )
                    com.ambient.tv.data.local.LoginStateSignal.changed()
                    load(YouTubeFeed.HOME)
                }
                .onFailure { error ->
                    notifyLogin("youtube", NoticePhase.ERROR)
                    _uiState.value = _uiState.value.copy(authBusy = false, error = error.userMessage())
                }
        }
    }

    private fun watchForCompletedSignIn() {
        signInWatchJob?.cancel()
        signInWatchJob = viewModelScope.launch {
            repeat(300) {
                delay(1_000)
                if (suspendResult { engine.isSignedIn() }.getOrDefault(false)) {
                    completeSignIn()
                    return@launch
                }
            }
            notifyLogin("youtube", NoticePhase.ERROR, message = com.ambient.tv.R.string.notice_login_expired)
            _uiState.value = _uiState.value.copy(signInCode = null, authBusy = false)
        }
    }

    private fun completeSignIn() {
        notifyLogin("youtube", NoticePhase.SUCCESS)
        contentCache.clear()
        engine.clearAccountAttention()
        visitPin.release()
        com.ambient.tv.data.local.LoginStateSignal.changed()
        val home = YouTubeFeed.HOME
        _uiState.value = _uiState.value.copy(
            authBusy = false,
            signedIn = true,
            feed = home,
            viewMode = viewMode(home),
            gridColumns = gridColumns(home),
            listRows = listRows(home),
            sort = sort(home),
            filter = filter(home),
            query = "",
            rows = emptyList(),
            loading = true,
            signInCode = null,
            error = null,
            accountAttention = null,
            completedSignInId = _uiState.value.completedSignInId + 1,
        )
        load(home)
    }

    override fun onCleared() {
        com.ambient.tv.notifications.AppNotifications.store.cancelWorking("login:youtube")
        super.onCleared()
    }

    private fun showCachedContent(key: String, retainedRows: List<YouTubeRow> = emptyList()) {
        val cached = contentCache.get(key)
        val rows = when {
            retainedRows.isNotEmpty() && cached != null -> contentCache.merge(key, retainedRows)
            retainedRows.isNotEmpty() -> retainedRows
            cached != null -> cached
            else -> _uiState.value.rows.takeIf { displayedContentKey == key }.orEmpty()
        }
        // The cache may have expired while this feed remained visible. Seed it again so the
        // first partial refresh cannot discard still-pending rows from the current screen.
        if (cached == null && rows.isNotEmpty()) contentCache.merge(key, rows)
        displayedContentKey = key
        _uiState.value = _uiState.value.copy(
            loading = rows.isEmpty(), error = null, rows = rows, accountAttention = null,
        )
    }

    private suspend fun showRows(
        key: String,
        rows: List<YouTubeRow>,
        revision: Long,
        generation: Long,
        preferIncomingOrder: Boolean = false,
    ) = withContext(Dispatchers.Main.immediate) {
        if (generation == contentGeneration && displayedContentKey == key && rows.isNotEmpty() && contentCache.revision() == revision) {
            val merged = contentCache.merge(key, rows, revision, preferIncomingOrder)
            // A pinned visit keeps its tiles; the merged rows wait in the cache for the next opening.
            if (!pinned(key)) {
                val visible = if (preferIncomingOrder) youtubeRowsAfterPartialRefresh(_uiState.value.rows, rows, pinned = false)
                    else merged
                rowPublisher.submit(RowPublication(key, generation, revision, visible))
            }
        }
    }

    /** True while [key]'s visible rows are this visit's cached tiles and must not change. */
    private fun pinned(key: String): Boolean = displayedContentKey == key &&
        _uiState.value.rows.isNotEmpty() && visitPin.holds(key, contentCache.revision())

    /** Account or language changed since the previous load (cache revision moved on). */
    private fun cacheScopeChanged(revision: Long): Boolean {
        val changed = lastLoadRevision.let { it != null && it != revision }
        lastLoadRevision = revision
        return changed
    }

    /** Store a finished refresh; only a visit without pinned tiles shows it right away. */
    private fun applyRefreshed(cacheKey: String, stored: List<YouTubeRow>, revision: Long, signed: Boolean? = null) {
        val keep = pinned(cacheKey)
        if (keep) {
            Timber.tag("youtube-rows").d("%s refreshed in background (%d rows); visible tiles stay until the next opening", cacheKey, stored.size)
        }
        rowPublisher.submit(RowPublication(
            key = cacheKey,
            generation = contentGeneration,
            revision = revision,
            rows = youtubeRowsAfterRefresh(_uiState.value.rows, stored, keep),
            signedIn = signed,
            final = true,
        ))
    }

    /**
     * SmartTube stopped the feed at its emission/time limit. The rows that did arrive are still
     * this account's newest state: keep them as display state (nothing deleted) for the next opening.
     */
    private fun keepPartialFeed(error: Throwable, cacheKey: String, partial: List<YouTubeRow>, revision: Long, generation: Long): Boolean {
        if (smartTubeAuthRejected(error) || error !is IncompleteYouTubeFeedException || partial.isEmpty()) return false
        if (generation != contentGeneration || contentCache.revision() != revision) return true
        Timber.tag("youtube-rows").i(error, "%s stopped early; keeping %d partial rows as display state", cacheKey, partial.size)
        val keep = pinned(cacheKey)
        contentCache.persistPartial(cacheKey, partial, revision, preferIncomingOrder = !keep,
            deferSourceOrder = cacheKey == "feed:home")
        val visible = youtubeRowsAfterPartialRefresh(_uiState.value.rows, partial, pinned = keep)
        applyRefreshed(cacheKey, visible, revision)
        return true
    }

    private fun refreshSnapshot(key: String, preserveExtent: Boolean): List<YouTubeRow> =
        _uiState.value.rows.takeIf { preserveExtent && displayedContentKey == key }.orEmpty()

    /** The first feed load of this screen has logged how it opened. */
    private var entryLogged = false

    private fun beginContentLoad(): Long {
        engine.requestPlaybackWarmup()
        rowPublisher.cancelPending()
        visibleViewportEnds.clear()
        val generation = ++contentGeneration
        contentJob?.cancel()
        _uiState.value = _uiState.value.copy(
            refreshing = true, refreshError = null, accountAttention = null,
        )
        return generation
    }

    private fun contentLoadFailed(error: Throwable, manual: Boolean, generation: Long) {
        if (generation != contentGeneration) return
        // Keep already received partial rows; a transient refresh error must not erase them.
        val loginRejected = smartTubeAuthRejected(error)
        val needsLogin = loginRejected || error is SmartTubeSignInRequiredException
        val needsCheck = !needsLogin && channelId == null && _uiState.value.query.isBlank() &&
            smartTubePrivateFeedForbidden(error, _uiState.value.feed.key, _uiState.value.signedIn)
        if (needsLogin || needsCheck) rowPublisher.cancelPending()
        if (loginRejected || needsCheck) engine.reportAccountAttention()
        val empty = _uiState.value.rows.isEmpty()
        val showGenericError = !needsLogin && !needsCheck
        _uiState.value = _uiState.value.copy(
            loading = false,
            error = error.userMessage().takeIf { empty && showGenericError },
            refreshError = error.userMessage().takeIf { manual && !empty && showGenericError },
            accountAttention = when {
                needsLogin -> YouTubeAccountAttention.LOGIN_REQUIRED
                needsCheck -> YouTubeAccountAttention.CHECK_ACCOUNT
                else -> null
            },
        )
    }

    private fun load(feed: YouTubeFeed, preserveExtent: Boolean = false, manual: Boolean = false) {
        if (channelId != null) { loadChannel(channelId, preserveExtent, manual); return }
        val requestedKey = "feed:${feed.key}"
        // Re-entering a pinned visit (e.g. back from the player) keeps its tiles exactly.
        val keepVisible = !manual && pinned(requestedKey)
        val previousRows = refreshSnapshot(requestedKey, preserveExtent || keepVisible)
        // A manual reload keeps the current snapshot until a coherent fresh update is ready.
        // Adopting a previously deferred cache here would create an extra reorder before it.
        val retainForRefresh = manual && previousRows.isNotEmpty()
        // First opening since the app started: the cache is from an earlier run. Show loading
        // and then the fresh list, not the old list followed by a completely different one.
        val coldOpen = !keepVisible && previousRows.isEmpty() && YouTubeFreshThisRun.first(requestedKey)
        // A load that the app start already began for this feed is taken over, not repeated.
        val warmFlight = if (coldOpen) warmFeeds.claim(requestedKey) else null
        if (!coldOpen && !manual && !keepVisible && previousRows.isEmpty() && !entryLogged) {
            Timber.tag("youtube-rows").i("YouTube open %s: %d rows shown at once (loaded earlier this start)",
                requestedKey, contentCache.get(requestedKey)?.size ?: 0)
        }
        entryLogged = true
        val generation = beginContentLoad()
        // Diagnostics for the first opening: where the wait goes (engine, account, feed).
        val loadStarted = System.nanoTime()
        var supportedAt = 0L
        var signedAt = 0L
        if (manual && feed == YouTubeFeed.HOME) manualHomeGeneration = generation
        resetPaging(null)
        if (coldOpen) {
            displayedContentKey = requestedKey
            _uiState.value = _uiState.value.copy(loading = true, error = null, rows = emptyList())
        } else if (!keepVisible && !retainForRefresh) {
            contentCache.adoptFreshOrder(requestedKey)
            showCachedContent(requestedKey, previousRows)
        }
        contentJob = viewModelScope.launch {
            try {
                contentCache.restore()
                if (generation != contentGeneration) return@launch
                val cacheRevision = contentCache.revision()
                val scopeChanged = cacheScopeChanged(cacheRevision)
                val explicit = scopeChanged || manual
                if (!engine.available) {
                    _uiState.value = _uiState.value.copy(available = false, loading = false, error = null)
                    return@launch
                }
                val supported = suspendResult {
                    loadCoordinator.request("youtube", "supported-feeds", BrowseLoadPriority.VISIBLE) {
                        engine.supportedFeedKeys()
                    }
                }.getOrDefault(setOf("home"))
                supportedAt = System.nanoTime()
                if (generation != contentGeneration) return@launch
                // A transient capability/auth probe during recovery must not change the open tab.
                // A transient SmartTube capability probe must never switch a clicked category
                // to Home during loading. Keep the explicitly requested, enabled destination.
                val feeds = configuredFeeds.filter { it.key in supported || it == feed }
                    .ifEmpty { listOf(YouTubeFeed.HOME) }
                val selectedFeed = feed.takeIf { it in feeds } ?: feeds.first()
                if (_uiState.value.visibleFeeds != feeds || _uiState.value.feed != selectedFeed) {
                    _uiState.value = _uiState.value.copy(
                        visibleFeeds = feeds,
                        feed = selectedFeed,
                        viewMode = viewMode(selectedFeed),
                        gridColumns = gridColumns(selectedFeed),
                        listRows = listRows(selectedFeed),
                        sort = sort(selectedFeed),
                        filter = filter(selectedFeed),
                    )
                }
                val cacheKey = "feed:${selectedFeed.key}"
                val retainedRows = previousRows.takeIf { selectedFeed == feed && !scopeChanged }.orEmpty()
                // Kept only to fall back to when the cold-start load fails.
                val coldStale = if (coldOpen && cacheKey == requestedKey && retainedRows.isEmpty()) contentCache.forget(cacheKey) else null
                val retainCurrent = retainForRefresh && retainedRows.isNotEmpty() && displayedContentKey == cacheKey
                if (!retainCurrent && !(keepVisible && cacheKey == requestedKey && !explicit && pinned(cacheKey))) {
                    showCachedContent(cacheKey, retainedRows)
                }
                // The player may have appended additional continuation pages to the cache.
                // Use that expanded snapshot as the refresh extent, not the stale pre-player rows.
                val refreshRows = _uiState.value.rows.takeIf { displayedContentKey == cacheKey }.orEmpty()
                // Deferred background results may have removed a still-visible tail. Seed that
                // tail without displaying the cache so partial results cannot drop it early.
                if (retainCurrent) contentCache.merge(cacheKey, refreshRows, cacheRevision)
                // Cached tiles on screen stay still; the refresh below only updates the cache.
                // Except the first opening of a category since the app started: the cache is
                // from an earlier run, so its fresh content replaces the tiles right away.
                val firstSinceStart = YouTubeFreshThisRun.first(cacheKey)
                visitPin.begin(cacheKey, cacheRevision, refreshRows, explicit || firstSinceStart)
                val preferIncomingOrder = !pinned(cacheKey)
                val fullHomeRefresh = manual && selectedFeed == YouTubeFeed.HOME
                // A feed shown fresh (nothing of it on screen) gets its top rows filled before
                // the first publication, so they do not appear short and grow a moment later.
                // A refresh of rows on screen restores their extent below instead.
                val topRows = if (refreshRows.isEmpty()) YouTubeTopRowPrefill { rowId -> engine.continueRow(cacheKey, rowId) } else null
                // A fresh Home also gets the screen's rows before its first publication: YouTube's
                // first section page often holds only one or two, the others used to pop in.
                val firstSections = if (refreshRows.isEmpty() && selectedFeed == YouTubeFeed.HOME)
                    YouTubeFirstSections { engine.continueSections(cacheKey) } else null
                suspend fun withTopRows(rows: List<YouTubeRow>) = topRows?.filled(firstSections?.filled(rows) ?: rows) ?: rows
                var partialRows = emptyList<YouTubeRow>()
                suspendResult {
                    val signed = engine.isSignedIn()
                    val profile = if (signed) suspendResult { engine.accountProfile() }.getOrNull() else null
                    if (generation != contentGeneration) return@launch
                    _uiState.value = _uiState.value.copy(signedIn = signed, accountProfile = profile)
                    signedAt = System.nanoTime()
                    if (!signed && smartTubeFeedNeedsAccount(selectedFeed.key)) {
                        throw SmartTubeSignInRequiredException()
                    }
                    val streamingFeed = selectedFeed == YouTubeFeed.SUBSCRIPTIONS || selectedFeed == YouTubeFeed.CHANNELS
                    var rows = if (refreshRows.isNotEmpty() && preferIncomingOrder && streamingFeed) {
                        withYouTubeRefreshBatches(onBatch = { batch ->
                            showRows(cacheKey, batch, cacheRevision, generation, preferIncomingOrder = true)
                        }) { publish ->
                            loadCoordinator.request("youtube", "view-feed:${selectedFeed.key}:$cacheRevision:$generation", BrowseLoadPriority.VISIBLE) {
                                engine.feed(selectedFeed.key) { partial ->
                                    partialRows = partial
                                    publish(partial)
                                }
                            }
                        }
                    } else loadCoordinator.request("youtube", "view-feed:${selectedFeed.key}:$cacheRevision:$generation", BrowseLoadPriority.VISIBLE) {
                        withTopRows(youtubeColdFeed(warmFlight.takeIf { cacheKey == requestedKey }, cacheRevision, onRows = { incoming ->
                            val partial = withTopRows(incoming)
                            partialRows = partial
                            if ((refreshRows.isEmpty() && !(selectedFeed == YouTubeFeed.HOME && coldStale != null)) || streamingFeed) {
                                showRows(cacheKey, partial, cacheRevision, generation, preferIncomingOrder)
                            }
                        }) { onRows -> engine.feed(selectedFeed.key, onRows) })
                    }
                    // MediaServiceCore can report an empty Home feed while its services are still
                    // warming up on the first app start. A manual refresh then works immediately,
                    // so retry only that initial empty Home response for a short bounded window.
                    if (selectedFeed == YouTubeFeed.HOME && rows.isEmpty() && contentCache.get(cacheKey) == null) {
                        for (attempt in 0..2) {
                            delay(400L * (attempt + 1))
                            rows = loadCoordinator.request("youtube", "view-retry:${selectedFeed.key}:$cacheRevision:$generation:$attempt", BrowseLoadPriority.VISIBLE) {
                                withTopRows(engine.feed(selectedFeed.key) { incoming ->
                                    val rows = withTopRows(incoming)
                                    partialRows = rows
                                    if (coldStale == null) showRows(cacheKey, rows, cacheRevision, generation)
                                })
                            }
                            if (rows.isNotEmpty()) break
                        }
                    }
                    // An explicit Home reload starts from fresh first pages. Do not fetch
                    // old extents before publishing the recommendation snapshot; viewport
                    // paging will expand the new rows using their new continuation handles.
                    signed to if (fullHomeRefresh) rows else
                        refreshYouTubeRowExtents(rows, refreshRows) { rowId -> engine.continueRow(cacheKey, rowId) }
                }.onSuccess { (signed, rows) ->
                    if (generation != contentGeneration || contentCache.revision() != cacheRevision) return@onSuccess
                    if (coldOpen) {
                        val now = System.nanoTime()
                        fun ms(from: Long, to: Long) = if (from == 0L || to == 0L) -1L else (to - from) / 1_000_000
                        timber.log.Timber.tag("youtube-rows").i(
                            "YouTube first open %s: %d rows in %d ms (engine+feeds %d, account %d, feed %d%s)",
                            cacheKey, rows.size, ms(loadStarted, now), ms(loadStarted, supportedAt),
                            ms(supportedAt, signedAt), ms(signedAt, now),
                            if (warmFlight != null) ", joined the start load" else "")
                    }
                    YouTubeFreshThisRun.loaded(cacheKey)
                    // An empty private Home even after its bounded retry is not evidence that
                    // the user has no videos. Keep the prior tiles and offer a safe recovery.
                    if (rows.isEmpty() && smartTubeEmptyFeedNeedsAttention(
                            selectedFeed.key, signed, refreshRows.isNotEmpty(),
                        )) {
                        engine.reportAccountAttention()
                        rowPublisher.cancelPending()
                        _uiState.value = _uiState.value.copy(
                            loading = false, error = null, refreshError = null,
                            accountAttention = YouTubeAccountAttention.CHECK_ACCOUNT,
                        )
                    } else {
                        applyRefreshed(cacheKey, contentCache.replace(cacheKey, rows, cacheRevision,
                            preferIncomingOrder = preferIncomingOrder), cacheRevision, signed)
                    }
                }.onFailure { e ->
                    if (coldStale != null && (partialRows.isEmpty() || selectedFeed == YouTubeFeed.HOME) &&
                        generation == contentGeneration && contentCache.revision() == cacheRevision &&
                        contentCache.get(cacheKey) == null) {
                        contentCache.merge(cacheKey, coldStale, cacheRevision)
                        showCachedContent(cacheKey)
                    }
                    // An interrupted Home load (an upstream section failing or the observation
                    // window ending) still delivered fresh first rows: they lead, in YouTube's
                    // order, and only rows that did not arrive stay behind them. Without fresh
                    // rows, a populated Home keeps its previous snapshot unchanged.
                    val keepOldHome = selectedFeed == YouTubeFeed.HOME &&
                        (refreshRows.isNotEmpty() || coldStale != null) &&
                        (e !is IncompleteYouTubeFeedException || partialRows.isEmpty())
                    if (keepOldHome || !keepPartialFeed(e, cacheKey, partialRows, cacheRevision, generation)) {
                        contentLoadFailed(e, manual, generation)
                        if (keepOldHome && fullHomeRefresh && refreshRows.isNotEmpty() &&
                            generation == contentGeneration && contentCache.revision() == cacheRevision &&
                            !smartTubeAuthRejected(e) && e !is SmartTubeSignInRequiredException) {
                            armPaging(cacheKey, cacheRevision)
                        }
                    }
                }
            } finally {
                if (generation == contentGeneration) _uiState.value = _uiState.value.copy(refreshing = false)
            }
        }
    }

    /** Channel page: its rows (Uploads, Live, Shorts, ...) take the place of a feed. */
    private fun loadChannel(channelId: String, preserveExtent: Boolean = false, manual: Boolean = false) {
        val cacheKey = "channel:$channelId"
        // Re-entering a pinned visit (e.g. back from the player) keeps its tiles exactly.
        val keepVisible = !manual && pinned(cacheKey)
        val previousRows = refreshSnapshot(cacheKey, preserveExtent || keepVisible)
        val retainForRefresh = manual && previousRows.isNotEmpty()
        val generation = beginContentLoad()
        resetPaging(null)
        if (!keepVisible && !retainForRefresh) showCachedContent(cacheKey, previousRows)
        contentJob = viewModelScope.launch {
            try {
                contentCache.restore()
                if (generation != contentGeneration) return@launch
                val cacheRevision = contentCache.revision()
                val scopeChanged = cacheScopeChanged(cacheRevision)
                val explicit = scopeChanged || manual
                if (!engine.available) {
                    _uiState.value = _uiState.value.copy(available = false, loading = false, error = null)
                    return@launch
                }
                val retainCurrent = retainForRefresh && !scopeChanged && displayedContentKey == cacheKey
                if (!retainCurrent && !(keepVisible && !explicit && pinned(cacheKey))) {
                    showCachedContent(cacheKey, previousRows.takeUnless { scopeChanged }.orEmpty())
                }
                val refreshRows = _uiState.value.rows.takeIf { displayedContentKey == cacheKey }.orEmpty()
                if (retainCurrent) contentCache.merge(cacheKey, refreshRows, cacheRevision)
                visitPin.begin(cacheKey, cacheRevision, refreshRows, explicit)
                var partialRows = emptyList<YouTubeRow>()
                suspendResult {
                    val signed = engine.isSignedIn()
                    if (generation != contentGeneration) return@launch
                    _uiState.value = _uiState.value.copy(signedIn = signed, visibleFeeds = emptyList())
                    val rows = loadCoordinator.request("youtube", "view-channel:$channelId:$cacheRevision:$generation", BrowseLoadPriority.VISIBLE) {
                        engine.channel(channelId, cacheKey) { rows ->
                            partialRows = rows
                            if (refreshRows.isEmpty()) showRows(cacheKey, rows, cacheRevision, generation)
                        }
                    }
                    refreshYouTubeRowExtents(rows, refreshRows) { rowId -> engine.continueRow(cacheKey, rowId) }
                }.onSuccess { rows ->
                    if (generation != contentGeneration || contentCache.revision() != cacheRevision) return@onSuccess
                    applyRefreshed(cacheKey, contentCache.replace(cacheKey, rows, cacheRevision,
                        preferIncomingOrder = !pinned(cacheKey)), cacheRevision)
                    resolveChannelHeader(channelId, rows, generation)
                }.onFailure { e ->
                    if (!keepPartialFeed(e, cacheKey, partialRows, cacheRevision, generation)) contentLoadFailed(e, manual, generation)
                }
            } finally {
                if (generation == contentGeneration) _uiState.value = _uiState.value.copy(refreshing = false)
            }
        }
    }

    /**
     * YouTube reports the subscription only with a video's metadata, so the channel's first upload
     * supplies it (and name and avatar when the route came without them, e.g. from the player).
     */
    private suspend fun resolveChannelHeader(channelId: String, rows: List<YouTubeRow>, generation: Long) {
        val current = _uiState.value.channel ?: return
        if (current.subscribed != null && current.title != null && current.avatarUrl != null) return
        // Own uploads first; a featured video of another channel cannot tell this channel's state.
        val videos = rows.asSequence().flatMap { it.items }.filterNot { it.isChannel }
        val candidates = (videos.filter { it.channelId == channelId } + videos).map { it.videoId }.distinct().take(3)
        val channel = candidates.firstNotNullOfOrNull { videoId ->
            suspendResult { engine.metadata(videoId) }.getOrNull()?.let(engine::channelOf)?.takeIf { it.channelId == channelId }
        } ?: return
        if (generation != contentGeneration) return
        val latest = _uiState.value.channel ?: return
        _uiState.value = _uiState.value.copy(channel = latest.copy(
            title = latest.title ?: channel.title,
            avatarUrl = latest.avatarUrl ?: channel.avatarUrl,
            subscribed = engine.subscriptionOverride(channelId) ?: latest.subscribed ?: channel.subscribed.takeIf { _uiState.value.signedIn },
        ))
    }

    private fun search(query: String, preserveExtent: Boolean = false, manual: Boolean = false) {
        val cacheKey = channelId?.let { "channel:$it:search:${query.trim().lowercase()}" }
            ?: "search:${query.trim().lowercase()}"
        val previousRows = refreshSnapshot(cacheKey, preserveExtent)
        val generation = beginContentLoad()
        resetPaging(null)
        // Search results follow the query as before; a search ends the pinned feed visit.
        visitPin.release()
        contentJob = viewModelScope.launch {
            try {
                contentCache.restore()
                val cacheRevision = contentCache.revision()
                if (!manual) delay(350)
                if (generation != contentGeneration) return@launch
                if (manual && previousRows.isNotEmpty() && displayedContentKey == cacheKey) {
                    contentCache.merge(cacheKey, previousRows, cacheRevision)
                } else showCachedContent(cacheKey, previousRows)
                val refreshRows = _uiState.value.rows.takeIf { displayedContentKey == cacheKey }.orEmpty()
                suspendResult {
                    val onRows: suspend (List<YouTubeRow>) -> Unit = { rows ->
                        if (refreshRows.isEmpty()) showRows(cacheKey, rows, cacheRevision, generation)
                    }
                    val rows = loadCoordinator.request("youtube", "view-search:$cacheKey:$cacheRevision:$generation", BrowseLoadPriority.VISIBLE) {
                        if (channelId != null) engine.channelSearch(channelId, query, cacheKey, onRows)
                        else engine.search(query, cacheKey, onRows)
                    }
                    refreshYouTubeRowExtents(rows, refreshRows) { rowId -> engine.continueRow(cacheKey, rowId) }
                }
                    .onSuccess { rows ->
                        if (generation == contentGeneration && _uiState.value.query == query && contentCache.revision() == cacheRevision) {
                            _uiState.value = _uiState.value.copy(loading = false, rows = contentCache.replace(cacheKey, rows, cacheRevision,
                                preferIncomingOrder = true))
                            if (displayedContentKey == cacheKey) armPaging(cacheKey, cacheRevision)
                        }
                    }
                    .onFailure { e -> if (_uiState.value.query == query) contentLoadFailed(e, manual, generation) }
            } finally {
                if (generation == contentGeneration) _uiState.value = _uiState.value.copy(refreshing = false)
            }
        }
    }
}

private fun Throwable.userMessage() = message?.takeIf { it.isNotBlank() }
    ?.let(::sanitizeFailureDetail).orEmpty() // blank: the screen shows the generic localized error

/** Home's next section page is requested from this many rows before the last one. */
private const val SECTION_PREFETCH_ROWS = 3

/**
 * Whether Home section paging still pauses after a failed page at [failedAtMs] (uptime).
 * Never failed (null) means no pause. The former Long.MIN_VALUE start overflowed in
 * `now - failedAt` and paused paging forever, so Home never got past its first page.
 */
internal fun youtubeSectionRetryPaused(failedAtMs: Long?, nowMs: Long): Boolean =
    failedAtMs != null && nowMs - failedAtMs in 0 until YouTubeRowPaging.RETRY_AFTER_MS

/** Categories loaded fresh since this app process started (a cold start empties it). */
internal object YouTubeFreshThisRun {
    private val loaded = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val preloaded = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun now() = android.os.SystemClock.elapsedRealtime()

    /**
     * True until the YouTube screen has loaded [key] itself. A load made ahead of the visit (app
     * start, Home row) counts only while it is recent: an app left open for hours opens on a
     * fresh list again, not on the tiles of that earlier load.
     */
    fun first(key: String, nowMs: Long = now()): Boolean =
        key !in loaded && preloaded[key].let { it == null || nowMs - it >= PRELOAD_FRESH_MS }
    fun loaded(key: String) { loaded += key }
    fun preloaded(key: String, nowMs: Long = now()) { preloaded[key] = nowMs }

    @androidx.annotation.VisibleForTesting
    fun resetForTest() { loaded.clear(); preloaded.clear() }

    const val PRELOAD_FRESH_MS = 15 * 60_000L
}
