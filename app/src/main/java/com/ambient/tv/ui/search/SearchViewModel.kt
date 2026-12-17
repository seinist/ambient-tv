package com.ambient.tv.ui.search

import com.ambient.tv.util.suspendResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.connectivity.UnreachableServerGate
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.radio.RadioBrowserRepository
import com.ambient.tv.data.radio.RadioStation
import com.ambient.tv.ui.radio.RadioPlaybackLauncher
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.data.jellyfin.JellyfinRepository
import com.ambient.tv.data.emby.EmbyRepository
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.youtube.YouTubeItem
import com.ambient.tv.spotify.SpotifyBrowseItem
import com.ambient.tv.spotify.SpotifyBrowseOwner
import com.ambient.tv.spotify.SpotifyRepository
import com.ambient.tv.tvheadend.data.TvheadendRepository
import com.ambient.tv.tvheadend.domain.TvhSearchResults
import com.ambient.tv.trailers.TmdbTrailerRepository
import com.ambient.tv.trailers.toMediaItem
import com.ambient.tv.data.telegram.toMediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class SearchViewMode { ROWS, LIST }
enum class SearchSourceState { IDLE, DISABLED, LOADING, READY, PARTIAL, ERROR }
enum class SearchSource { PLEX, JELLYFIN, EMBY, MY_MEDIA, LIVE_TV, ROMM, MOONLIGHT, TRAILERS, TELEGRAM, X, YOUTUBE, SPOTIFY, RADIO }

private val LOCAL_SEARCH_SOURCES = setOf(SearchSource.PLEX, SearchSource.JELLYFIN, SearchSource.EMBY, SearchSource.MY_MEDIA, SearchSource.LIVE_TV, SearchSource.ROMM, SearchSource.MOONLIGHT)
internal fun defaultSearchSources(available: Set<SearchSource>): Set<SearchSource> =
    (available intersect LOCAL_SEARCH_SOURCES).ifEmpty { available }
internal fun reconcileSearchSources(selected: Set<SearchSource>, previous: Set<SearchSource>, available: Set<SearchSource>): Set<SearchSource> =
    if (previous.isEmpty()) defaultSearchSources(available)
    else (selected intersect available) + ((available - previous) intersect LOCAL_SEARCH_SOURCES)
internal fun liveTvSearchSource(system: String): SearchSource? = when (system) {
    "plex" -> SearchSource.PLEX
    "jellyfin" -> SearchSource.JELLYFIN
    "emby" -> SearchSource.EMBY
    "tvheadend", "iptv" -> SearchSource.LIVE_TV
    else -> null
}

internal suspend fun searchLiveTvRepositories(
    repositories: List<com.ambient.tv.livetv.LiveTvRepository>,
    query: String,
    saved: TvhSearchResults = TvhSearchResults(),
): Pair<TvhSearchResults, Boolean> = coroutineScope {
    val found = repositories.map { repo -> async {
        suspendResult {
            check(repo.capabilities().available) { "Live TV source unavailable" }
            repo.search(query)
        }
    } }.map { it.await() }
    val display = found.mapIndexed { index, result ->
        val id = repositories[index].source.id
        val previous = TvhSearchResults(saved.channels.filter { it.sourceId == id },
            saved.programs.filter { it.sourceId == id }, saved.recordings.filter { it.sourceId == id })
        result.getOrNull()?.let { fresh ->
            if (!fresh.incomplete) fresh else fresh.copy(
                channels = (fresh.channels + previous.channels).distinctBy { it.sourceId to it.uuid },
                programs = (fresh.programs + previous.programs).distinctBy { it.sourceId to it.eventId },
                recordings = (fresh.recordings + previous.recordings).distinctBy { it.sourceId to it.uuid },
            )
        } ?: previous
    }
    TvhSearchResults(display.flatMap { it.channels }, display.flatMap { it.programs }, display.flatMap { it.recordings },
        incomplete = found.any { it.isSuccess } && found.any { it.isFailure || it.getOrNull()?.incomplete == true }) to
        found.any { it.isFailure || it.getOrNull()?.incomplete == true }
}

internal fun liveTvSearchState(results: TvhSearchResults, failed: Boolean): SearchSourceState = when {
    results.incomplete -> SearchSourceState.PARTIAL
    failed -> SearchSourceState.ERROR
    else -> SearchSourceState.READY
}

data class SearchUiState(
    val query: String = "",
    val availableSources: Set<SearchSource> = emptySet(),
    val selectedSources: Set<SearchSource> = emptySet(),
    val results: List<MediaItem> = emptyList(),
    val jellyfinResults: List<MediaItem> = emptyList(),
    val embyResults: List<MediaItem> = emptyList(),
    val myMediaResults: List<MediaItem> = emptyList(),
    val trailerResults: List<MediaItem> = emptyList(),
    /** RomM games from the catalog on this device, as game cards (game Home keys). */
    val rommResults: List<MediaItem> = emptyList(),
    val moonlightResults: List<com.ambient.tv.ui.moonlight.MoonlightBrowseGame> = emptyList(),
    /** Playable Telegram posts, already mapped; opened through the Telegram post detail. */
    val telegramResults: List<MediaItem> = emptyList(),
    /** X cards (videos, GIFs, photos) of posts matching the query; [xCursor] continues the result list. */
    val xResults: List<MediaItem> = emptyList(),
    val xCursor: String? = null,
    val youtubeResults: List<YouTubeItem> = emptyList(),
    val spotifyResults: List<SpotifyBrowseItem> = emptyList(),
    val radioResults: List<RadioStation> = emptyList(),
    val tvheadendResults: TvhSearchResults = TvhSearchResults(),
    val liveTvSources: Map<String, com.ambient.tv.livetv.LiveTvSource> = emptyMap(),
    val liveTvHeaders: Map<String, Map<String, String>> = emptyMap(),
    val recentSearches: List<String> = emptyList(),
    val hasSearched: Boolean = false,
    val plexState: SearchSourceState = SearchSourceState.IDLE,
    val jellyfinState: SearchSourceState = SearchSourceState.IDLE,
    val embyState: SearchSourceState = SearchSourceState.IDLE,
    val myMediaState: SearchSourceState = SearchSourceState.IDLE,
    val trailerState: SearchSourceState = SearchSourceState.IDLE,
    val rommState: SearchSourceState = SearchSourceState.IDLE,
    val moonlightState: SearchSourceState = SearchSourceState.IDLE,
    val telegramState: SearchSourceState = SearchSourceState.IDLE,
    /** Seconds Telegram asked to wait (FLOOD_WAIT) before the next search, if it did. */
    val telegramRetryAfterSeconds: Int? = null,
    val xState: SearchSourceState = SearchSourceState.IDLE,
    val youtubeState: SearchSourceState = SearchSourceState.IDLE,
    val spotifyState: SearchSourceState = SearchSourceState.IDLE,
    val radioState: SearchSourceState = SearchSourceState.IDLE,
    val tvheadendState: SearchSourceState = SearchSourceState.IDLE,
    val tvheadendImageHeaders: Map<String, String> = emptyMap(),
    val viewMode: SearchViewMode = SearchViewMode.ROWS,
    /** Repeating the same external/recent query still starts a fresh content-focus request. */
    val resultResetRevision: Long = 0,
    val playbackReturnRevision: Long = 0,
    /** Account that supplied the displayed Spotify results, not the current login. */
    val spotifyResultAccountGeneration: Long? = null,
) {
    val resultCount: Int get() = results.size + jellyfinResults.size + embyResults.size + myMediaResults.size + rommResults.size + moonlightResults.size + trailerResults.size + telegramResults.size + xResults.size + youtubeResults.size + spotifyResults.size + radioResults.size + tvheadendResults.size
    val hasResults: Boolean get() = resultCount > 0
    val isSearching: Boolean get() =
        plexState == SearchSourceState.LOADING || jellyfinState == SearchSourceState.LOADING ||
            embyState == SearchSourceState.LOADING || rommState == SearchSourceState.LOADING ||
            myMediaState == SearchSourceState.LOADING ||
            moonlightState == SearchSourceState.LOADING || trailerState == SearchSourceState.LOADING || telegramState == SearchSourceState.LOADING ||
            xState == SearchSourceState.LOADING ||
            youtubeState == SearchSourceState.LOADING || spotifyState == SearchSourceState.LOADING ||
            radioState == SearchSourceState.LOADING || tvheadendState == SearchSourceState.LOADING
}

private const val MIN_QUERY_LENGTH = 2
private const val ROMM_SEARCH_LIMIT = 60
private const val SEARCH_STATE_KEY = "search"

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val mediaRepository: MediaRepository,
    private val jellyfinRepository: JellyfinRepository,
    private val embyRepository: EmbyRepository,
    private val myMediaRepository: com.ambient.tv.data.mymedia.MyMediaRepository,
    private val trailerRepository: TmdbTrailerRepository,
    private val preferences: AppPreferences,
    private val browseScopes: com.ambient.tv.data.browse.BrowseScopes,
    private val smartTubeEngine: SmartTubeEngine,
    private val spotifyRepository: SpotifyRepository,
    private val radioRepository: RadioBrowserRepository,
    private val radioPlaybackLauncher: RadioPlaybackLauncher,
    private val tvheadendRepository: TvheadendRepository,
    private val liveTvRegistry: com.ambient.tv.livetv.LiveTvRegistry,
    private val unreachableServers: UnreachableServerGate,
    private val telegramRepository: com.ambient.tv.data.telegram.TelegramRepository,
    private val xRepository: com.ambient.tv.x.XRepository,
    private val rommLibrary: com.ambient.tv.romm.RommLibrary,
    private val moonlightStore: com.ambient.tv.moonlight.MoonlightLibraryStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    private var youtubeSignedIn = false

    /** Include configured sources even while hidden as offline, so recovery restores their chips. */
    val reconnectSources: Set<String>
        get() = buildSet {
            if (preferences.isConfigured) add("plex")
            if (preferences.isJellyfinConfigured) add("jellyfin")
            if (preferences.isEmbyConfigured) add("emby")
            addAll(liveTvRegistry.configured().map { it.source.system })
            if (preferences.trailersEnabled && trailerRepository.configured) add("trailers")
            if (preferences.isRommConfigured && com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable) add("romm")
            if (com.ambient.tv.moonlight.MoonlightFeature.configured(preferences)) add("moonlight")
            if (preferences.youtubeEnabled) add("youtube")
            if (preferences.spotifyEnabled) add("spotify")
            if (preferences.radioEnabled) add("radio")
            if (com.ambient.tv.modules.SystemModuleAvailability.monogramOffered && preferences.telegramEnabled) add("telegram")
        }

    private fun availableSearchSources(): Set<SearchSource> {
        return buildSet {
            if (preferences.isConfigured) add(SearchSource.PLEX)
            if (preferences.isJellyfinConfigured) add(SearchSource.JELLYFIN)
            if (preferences.isEmbyConfigured) add(SearchSource.EMBY)
            if (myMediaRepository.hasLibraries()) add(SearchSource.MY_MEDIA)
            if (liveTvRegistry.configured().any { liveTvSearchSource(it.source.system) == SearchSource.LIVE_TV }) add(SearchSource.LIVE_TV)
            if (preferences.isRommConfigured && com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable) add(SearchSource.ROMM)
            if (com.ambient.tv.moonlight.MoonlightFeature.configured(preferences))
                add(SearchSource.MOONLIGHT)
            if (preferences.trailersEnabled && trailerRepository.configured) add(SearchSource.TRAILERS)
            if (com.ambient.tv.data.telegram.telegramSearchAvailable(com.ambient.tv.modules.SystemModuleAvailability.monogramOffered,
                    preferences.telegramEnabled, telegramRepository.available)) add(SearchSource.TELEGRAM)
            if (preferences.xEnabled && xRepository.signedIn) add(SearchSource.X)
            if (preferences.youtubeEnabled && smartTubeEngine.available && youtubeSignedIn) add(SearchSource.YOUTUBE)
            if (preferences.spotifyEnabled && spotifyRepository.nativeAvailable && spotifyRepository.webAuthorized) add(SearchSource.SPOTIFY)
            if (preferences.radioEnabled) add(SearchSource.RADIO)
        }
    }

    private val resultFocus = SearchResultFocus(preferences.sectionFocus(SEARCH_STATE_KEY))
    private val initialSources = availableSearchSources()
    private val _uiState = MutableStateFlow(
        SearchUiState(
            availableSources = initialSources,
            selectedSources = defaultSearchSources(initialSources),
            recentSearches = preferences.recentSearches(),
            viewMode = preferences.sectionViewMode(SEARCH_STATE_KEY)?.let { runCatching { SearchViewMode.valueOf(it) }.getOrNull() } ?: SearchViewMode.ROWS,
            tvheadendImageHeaders = tvheadendRepository.authHeaders(),
        ),
    )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var youtubeProbe: Job? = null
    private var searchRevision = 0L
    private var spotifyResultAccount = spotifyRepository.authState.value.accountGeneration
    private var spotifySearchJob: Job? = null

    // This is an in-memory query, not a persistent display namespace. Normal token rotation
    // must not invalidate an otherwise current search result.
    private fun spotifySearchScope() = "global-search"

    private suspend fun loadSpotifyResults(query: String, revision: Long, owner: SpotifyBrowseOwner) {
        loadSpotifySearchForAccount(
            initial = owner,
            capture = { spotifyRepository.captureBrowseOwner(::spotifySearchScope) },
            load = { request ->
                spotifyRepository.requireBrowseOwner(request, ::spotifySearchScope)
                spotifyRepository.search(query, request).take(24)
            },
            settleRetired = { original ->
                spotifyRepository.publishBrowseFailureForAccount(original, ::spotifySearchScope) {
                    updateForQuery(query, revision) { state ->
                        spotifyResultAccount = original.accountGeneration
                        state.copy(spotifyResults = emptyList(), spotifyState = SearchSourceState.ERROR,
                            spotifyResultAccountGeneration = null)
                    }
                }
            },
            publish = { request, result ->
                spotifyRepository.publishBrowseOwner(request, ::spotifySearchScope) {
                    updateForQuery(query, revision) { state ->
                        spotifyResultAccount = request.accountGeneration
                        result.fold(
                            onSuccess = { state.copy(spotifyResults = it, spotifyState = SearchSourceState.READY,
                                spotifyResultAccountGeneration = request.accountGeneration) },
                            onFailure = { state.copy(spotifyResults = emptyList(), spotifyState = SearchSourceState.ERROR,
                                spotifyResultAccountGeneration = null) },
                        )
                    }
                }
            },
        )
    }

    init {
        viewModelScope.launch {
            spotifyRepository.authState.collectLatest {
                val auth = spotifyRepository.authState.value
                if (auth.authorized && auth.accountGeneration == spotifyResultAccount) return@collectLatest
                spotifySearchJob?.cancel()
                spotifyResultAccount = auth.accountGeneration
                val state = _uiState.value
                val shouldReload = auth.authorized && preferences.spotifyEnabled && spotifyRepository.nativeAvailable &&
                    state.hasSearched && SearchSource.SPOTIFY in state.selectedSources
                _uiState.update { it.copy(spotifyResults = emptyList(), spotifyResultAccountGeneration = null, spotifyState =
                    if (shouldReload) SearchSourceState.LOADING else SearchSourceState.DISABLED) }
                if (shouldReload) {
                    val owner = spotifyRepository.captureBrowseOwner(::spotifySearchScope)
                    val revision = searchRevision
                    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { loadSpotifyResults(state.query.trim(), revision, owner) }
                    spotifySearchJob = job
                    job.start()
                }
            }
        }
    }
    private var resultSourceIdentity = currentSourceIdentity()
    private fun currentSourceIdentity(): List<String> = listOf("plex", "jellyfin", "emby").map(browseScopes::forProvider) +
        liveTvRegistry.configured().map { liveTvRegistry.displayCacheIdentity(it).orEmpty() } +
        (if (preferences.hasMoonlightHosts) preferences.moonlightHosts.map {
            "moonlight:${it.id}:${it.host}:${it.port}:${moonlightStore.peerIdentity(it.id)}"
        } else emptyList())

    init {
        viewModelScope.launch {
            combine(moonlightStore.metadataRevisions, moonlightStore.trustRevisions) { metadata, trust -> metadata to trust }
                .collectLatest {
                    val snapshot = _uiState.value
                    if (!snapshot.hasSearched || SearchSource.MOONLIGHT !in snapshot.selectedSources) return@collectLatest
                    if (currentSourceIdentity() != resultSourceIdentity) {
                        startSearch(preserveResults = false)
                    } else {
                        val query = snapshot.query.trim()
                        val revision = searchRevision
                        val result = suspendResult { cachedMoonlightResults(query) }
                        updateForQuery(query, revision) { state ->
                            result.fold(
                                onSuccess = { state.copy(moonlightResults = it, moonlightState = SearchSourceState.READY) },
                                onFailure = { state.copy(moonlightState = SearchSourceState.ERROR) },
                            )
                        }
                    }
                }
        }
    }

    init {
        viewModelScope.launch {
            var seen = moonlightStore.artworkChanges.value.values.maxOrNull() ?: 0L
            moonlightStore.artworkChanges.collectLatest { changes ->
                val keys = changes.filterValues { it > seen }.keys
                val snapshot = _uiState.value
                if (keys.isEmpty() || !snapshot.hasSearched || SearchSource.MOONLIGHT !in snapshot.selectedSources) return@collectLatest
                val revision = searchRevision
                val query = snapshot.query.trim()
                val replacements = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    snapshot.moonlightResults.filter { it.key in keys }.associate { game ->
                        val art = moonlightStore.artworkInfo(game.host.id, game.app.id)
                        game.key to game.copy(artworkPath = art?.file?.absolutePath, artworkRatio = art?.aspectRatio ?: 2f / 3f)
                    }
                }
                updateForQuery(query, revision) { state ->
                    if (state.moonlightResults !== snapshot.moonlightResults) state
                    else state.copy(moonlightResults = state.moonlightResults.map { replacements[it.key] ?: it })
                }
                seen = changes.values.maxOrNull() ?: seen
            }
        }
    }

    private suspend fun cachedMoonlightResults(query: String) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val favorites = moonlightStore.favorites()
            val recent = moonlightStore.recent().withIndex().associate { it.value to it.index }
            val searchContext = coroutineContext
            preferences.moonlightHosts.asSequence().flatMap { host ->
                searchContext.ensureActive()
                moonlightStore.catalog(host.id)?.apps.orEmpty().asSequence()
                    .filter { app ->
                        searchContext.ensureActive()
                        app.title.contains(query, ignoreCase = true)
                    }
                    .map { app -> host to app }
            }.stableTopMatches(60, compareBy(String.CASE_INSENSITIVE_ORDER) { it.second.title }).map { (host, app) ->
                searchContext.ensureActive()
                val key = host.id + ":" + app.id
                val artwork = moonlightStore.artworkInfo(host.id, app.id)
                com.ambient.tv.ui.moonlight.MoonlightBrowseGame(
                    host, app, key in favorites, recent[key] ?: Int.MAX_VALUE,
                    artworkPath = artwork?.file?.absolutePath, artworkRatio = artwork?.aspectRatio ?: 2f / 3f,
                )
            }
        }

    fun refreshSources() = refreshSources(preserveResults = false)

    private fun refreshSources(preserveResults: Boolean) {
        val currentIdentity = currentSourceIdentity()
        if (currentIdentity != resultSourceIdentity) {
            spotifySearchJob?.cancel()
            searchJob?.cancel()
            searchRevision++
            resultSourceIdentity = currentIdentity
            _uiState.update(::clearResults)
        }
        val available = availableSearchSources()
        if (available != _uiState.value.availableSources) {
            val selected = reconcileSearchSources(_uiState.value.selectedSources, _uiState.value.availableSources, available)
            if (selected != _uiState.value.selectedSources) {
                spotifySearchJob?.cancel()
                searchJob?.cancel()
                searchRevision++
            }
            _uiState.update { state ->
                val updated = state.copy(availableSources = available, selectedSources = selected)
                if (selected != state.selectedSources && !preserveResults) clearResults(updated) else updated
            }
        }
        if (preferences.youtubeEnabled && smartTubeEngine.available && youtubeProbe?.isActive != true) {
            youtubeProbe = viewModelScope.launch {
                val signed = suspendResult { smartTubeEngine.isSignedIn() }.getOrDefault(false)
                if (youtubeSignedIn != signed) {
                    val before = _uiState.value
                    youtubeSignedIn = signed
                    refreshSources(preserveResults = before.hasSearched)
                    // A late login result must not discard an already submitted search. Only
                    // changed selected sources need another request; an edited draft stays idle.
                    if (before.hasSearched && before.selectedSources != _uiState.value.selectedSources) {
                        startSearch(preserveResults = true)
                    }
                }
            }
        }
    }

    fun toggleSource(source: SearchSource) {
        if (source !in _uiState.value.availableSources) return
        spotifySearchJob?.cancel()
        searchJob?.cancel()
        searchRevision++
        _uiState.update { state -> clearResults(state.copy(selectedSources =
            if (source in state.selectedSources) state.selectedSources - source else state.selectedSources + source)) }
    }

    fun selectAllSources() {
        if (_uiState.value.selectedSources == _uiState.value.availableSources) return
        spotifySearchJob?.cancel()
        searchJob?.cancel()
        searchRevision++
        _uiState.update { state -> clearResults(state.copy(selectedSources = state.availableSources)) }
    }

    /** Query whose Telegram results are on screen; see performSearch. */
    private var telegramAnsweredQuery: String? = null
    /** Query (and account) whose X results are on screen: re-entering the page does not ask X again. */
    private var xAnsweredQuery: Pair<String, String?>? = null

    fun onQueryChanged(query: String) {
        spotifySearchJob?.cancel()
        searchJob?.cancel()
        searchRevision++
        _uiState.update { clearResults(it.copy(query = query)) }
    }

    private fun clearResults(state: SearchUiState): SearchUiState {
        resultFocus.clear()
        return state.copy(
            resultResetRevision = state.resultResetRevision + 1,
            results = emptyList(), jellyfinResults = emptyList(), embyResults = emptyList(), myMediaResults = emptyList(),
            trailerResults = emptyList(), rommResults = emptyList(), moonlightResults = emptyList(),
            telegramResults = emptyList(), youtubeResults = emptyList(), spotifyResults = emptyList(), radioResults = emptyList(),
            xResults = emptyList(), xCursor = null, xState = SearchSourceState.IDLE,
            spotifyResultAccountGeneration = null,
            tvheadendResults = TvhSearchResults(), hasSearched = false,
            plexState = SearchSourceState.IDLE, jellyfinState = SearchSourceState.IDLE,
            embyState = SearchSourceState.IDLE, trailerState = SearchSourceState.IDLE, myMediaState = SearchSourceState.IDLE,
            rommState = SearchSourceState.IDLE, moonlightState = SearchSourceState.IDLE,
            telegramState = SearchSourceState.IDLE, telegramRetryAfterSeconds = null,
            youtubeState = SearchSourceState.IDLE, spotifyState = SearchSourceState.IDLE, radioState = SearchSourceState.IDLE,
            tvheadendState = SearchSourceState.IDLE,
        )
    }

    fun useRecentSearch(query: String) = onQueryChanged(query)

    fun submitSearch() = startSearch(preserveResults = _uiState.value.hasSearched)

    internal fun refreshAfterReconnect(returned: com.ambient.tv.ui.common.NavigationPlaybackReturn? = null) {
        val prepared = prepareSearchPlaybackReturn(_uiState.value, returned)
        if (prepared != null) {
            searchRevision++
            searchJob?.cancel()
            searchJob = null
            onResultFocused(prepared.target.item as String)
            _uiState.value = prepared.state
            return
        }
        if (_uiState.value.hasSearched) startSearch(preserveResults = true)
        else refreshSources()
    }

    private fun startSearch(preserveResults: Boolean) {
        spotifySearchJob?.cancel()
        refreshSources(preserveResults)
        val state = _uiState.value
        if (state.query.trim().length < MIN_QUERY_LENGTH || state.selectedSources.isEmpty()) return
        searchJob?.cancel()
        val revision = ++searchRevision
        searchJob = viewModelScope.launch { performSearch(state.query, state.selectedSources, revision, preserveResults) }
    }

    fun clearRecentSearches() {
        preferences.clearRecentSearches()
        _uiState.update { it.copy(recentSearches = emptyList()) }
    }

    fun setViewMode(mode: SearchViewMode) {
        if (_uiState.value.viewMode == mode) return
        preferences.setSectionViewMode(SEARCH_STATE_KEY, mode.name)
        _uiState.update { it.copy(viewMode = mode) }
    }

    fun onItemFocused(item: MediaItem) {
        onResultFocused(item.ratingKey)
    }

    internal fun onResultFocused(itemKey: String) {
        resultFocus.focused(itemKey)
        preferences.setSectionFocus(SEARCH_STATE_KEY, itemKey)
    }

    internal fun resultFocusRequest(): SearchFocusRequest = resultFocus.request()

    internal fun selectSpotifyResult(item: SpotifyBrowseItem, displayedAccount: Long?, displayedRevision: Long,
        onSelected: (SpotifyBrowseItem, Long) -> Unit) {
        val owner = spotifyRepository.captureBrowseOwner(::spotifySearchScope)
        val state = _uiState.value
        if (!preferences.spotifyEnabled || !spotifyRepository.nativeAvailable ||
            !spotifySearchSelectionAllowed(owner, displayedAccount, state.spotifyResultAccountGeneration,
                displayedRevision, state.resultResetRevision, state.hasSearched && item in state.spotifyResults)) return
        if (spotifyRepository.publishBrowseOwner(owner, ::spotifySearchScope) {}) onSelected(item, owner.requestGeneration)
    }

    private suspend fun performSearch(rawQuery: String, selected: Set<SearchSource>, revision: Long, preserveResults: Boolean) {
        val query = rawQuery.trim()
        if (query.length < MIN_QUERY_LENGTH) return
        val enabled = selected intersect availableSearchSources()
        val plexEnabled = SearchSource.PLEX in enabled
        val jellyfinEnabled = SearchSource.JELLYFIN in enabled
        val embyEnabled = SearchSource.EMBY in enabled
        val myMediaEnabled = SearchSource.MY_MEDIA in enabled
        val trailersEnabled = SearchSource.TRAILERS in enabled
        val rommEnabled = SearchSource.ROMM in enabled
        val moonlightEnabled = SearchSource.MOONLIGHT in enabled
        val telegramEnabled = SearchSource.TELEGRAM in enabled
        val xEnabled = SearchSource.X in enabled
        val xAccount = xRepository.accountId
        val reuseX = preserveResults && xEnabled && xAnsweredQuery == (query to xAccount) &&
            _uiState.value.xState == SearchSourceState.READY
        // Returning to the page re-runs the search (entry/reconnect refresh). Telegram rate-limits
        // searches (FLOOD_WAIT): keep its answer to this exact query instead of asking again.
        val reuseTelegram = preserveResults && telegramEnabled && telegramAnsweredQuery == query &&
            _uiState.value.telegramState == SearchSourceState.READY
        val youtubeEnabled = SearchSource.YOUTUBE in enabled
        val spotifyEnabled = SearchSource.SPOTIFY in enabled
        val spotifyOwner = if (spotifyEnabled) spotifyRepository.captureBrowseOwner(::spotifySearchScope) else null
        val retainSpotify = spotifyOwner != null && spotifyOwner.accountGeneration == _uiState.value.spotifyResultAccountGeneration
        if (spotifyOwner != null) spotifyResultAccount = spotifyOwner.accountGeneration
        val radioEnabled = SearchSource.RADIO in enabled
        val tvRepositories = liveTvRegistry.configured().filter { repo ->
            liveTvSearchSource(repo.source.system)?.let { it in enabled } == true
        }
        val tvheadendEnabled = tvRepositories.isNotEmpty()
        _uiState.update {
            it.copy(
                query = query,
                liveTvSources = tvRepositories.associate { it.source.id to it.source },
                liveTvHeaders = tvRepositories.associate { it.source.id to it.authHeaders() },
                results = if (preserveResults && plexEnabled) it.results else emptyList(),
                jellyfinResults = if (preserveResults && jellyfinEnabled) it.jellyfinResults else emptyList(),
                embyResults = if (preserveResults && embyEnabled) it.embyResults else emptyList(),
                myMediaResults = if (preserveResults && myMediaEnabled) it.myMediaResults else emptyList(),
                trailerResults = if (preserveResults && trailersEnabled) it.trailerResults else emptyList(),
                rommResults = if (preserveResults && rommEnabled) it.rommResults else emptyList(),
                moonlightResults = if (preserveResults && moonlightEnabled) it.moonlightResults else emptyList(),
                telegramResults = if (preserveResults && telegramEnabled) it.telegramResults else emptyList(),
                telegramRetryAfterSeconds = null,
                // Another account's cards never stay on screen.
                xResults = if (preserveResults && xEnabled && xAnsweredQuery?.second == xAccount) it.xResults else emptyList(),
                xCursor = if (preserveResults && xEnabled && xAnsweredQuery?.second == xAccount) it.xCursor else null,
                youtubeResults = if (preserveResults && youtubeEnabled) it.youtubeResults else emptyList(),
                spotifyResults = if (preserveResults && retainSpotify) it.spotifyResults else emptyList(),
                spotifyResultAccountGeneration = if (preserveResults && retainSpotify) it.spotifyResultAccountGeneration else null,
                radioResults = if (preserveResults && radioEnabled) it.radioResults else emptyList(),
                tvheadendResults = if (preserveResults && tvheadendEnabled) it.tvheadendResults else TvhSearchResults(),
                hasSearched = true,
                plexState = if (plexEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                jellyfinState = if (jellyfinEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                embyState = if (embyEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                myMediaState = if (myMediaEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                trailerState = if (trailersEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                rommState = if (rommEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                moonlightState = if (moonlightEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                telegramState = if (reuseTelegram) SearchSourceState.READY
                    else if (telegramEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                xState = if (reuseX) SearchSourceState.READY
                    else if (xEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                youtubeState = if (youtubeEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                spotifyState = if (spotifyEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                radioState = if (radioEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                tvheadendState = if (tvheadendEnabled) SearchSourceState.LOADING else SearchSourceState.DISABLED,
                tvheadendImageHeaders = tvheadendRepository.authHeaders(),
            )
        }
        coroutineScope {
            // The device's catalog copy: no request to the server, so it answers offline too.
            // Search the locally authenticated catalog only; no Sunshine login/network
            // request on each keystroke. A title can be discovered while its PC is offline.
            if (moonlightEnabled) launch {
                val result = suspendResult { cachedMoonlightResults(query) }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(moonlightResults = it, moonlightState = SearchSourceState.READY) },
                        onFailure = { state.copy(moonlightState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (rommEnabled) launch {
                val result = suspendResult {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val games = rommLibrary.games(search = query).take(ROMM_SEARCH_LIMIT)
                        com.ambient.tv.ui.home.gameHomeRows(context, listOf(com.ambient.tv.data.local.HomeRowDefinition(
                            system = com.ambient.tv.data.local.HomeRowDefinition.SYSTEM_ROMM,
                            contentKey = com.ambient.tv.data.local.HomeRowDefinition.GAMES_ALL,
                        )), games, ROMM_SEARCH_LIMIT, com.ambient.tv.data.local.HomeRowDefinition.SYSTEM_ROMM)
                            .flatMap { it.items }
                    }
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(rommResults = it, rommState = SearchSourceState.READY) },
                        onFailure = { state.copy(rommState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (plexEnabled) launch {
                val result = suspendResult {
                    val sections = mediaRepository.getLibrarySections().getOrThrow()
                    val hidden = preferences.plexHiddenSectionKeys
                    val keys = sections.mapNotNull { section -> section.key.takeUnless { it in hidden } }
                    mediaRepository.search(keys, query).getOrThrow().distinctBy { it.canonicalContentKey }
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(results = it, plexState = SearchSourceState.READY) },
                        onFailure = { state.copy(plexState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (jellyfinEnabled) launch {
                val result = suspendResult {
                    val hidden = preferences.jellyfinHiddenSectionKeys
                    val keys = jellyfinRepository.getLibrarySections().getOrThrow()
                        .filterNot { it.key in hidden }
                        .map { it.key }
                    jellyfinRepository.search(keys, query).getOrThrow().distinctBy { it.canonicalContentKey }
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(jellyfinResults = it, jellyfinState = SearchSourceState.READY) },
                        onFailure = { state.copy(jellyfinState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (embyEnabled) launch {
                val result = suspendResult {
                    val hidden = preferences.embyHiddenSectionKeys
                    val keys = embyRepository.getLibrarySections().getOrThrow()
                        .filterNot { it.key in hidden }
                        .map { it.key }
                    embyRepository.search(keys, query).getOrThrow().distinctBy { it.canonicalContentKey }
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(embyResults = it, embyState = SearchSourceState.READY) },
                        onFailure = { state.copy(embyState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (myMediaEnabled) launch {
                val result = suspendResult {
                    val hidden = preferences.myMediaHiddenSectionKeys
                    val keys = myMediaRepository.getLibrarySections().getOrThrow().filterNot { it.key in hidden }.map { it.key }
                    // No keys would mean "every library" to the repository: all hidden means no results.
                    if (keys.isEmpty()) emptyList() else myMediaRepository.search(keys, query).getOrThrow()
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(myMediaResults = it, myMediaState = SearchSourceState.READY) },
                        onFailure = { state.copy(myMediaState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (trailersEnabled) launch {
                val locale = java.util.Locale.getDefault()
                val language = when (preferences.trailerLanguage) {
                    "de" -> "de-DE"
                    "en" -> "en-US"
                    else -> locale.toLanguageTag()
                }
                val result = trailerRepository.search(query, language, locale.country.ifBlank { "US" })
                    .map { values -> values.map { it.toMediaItem() } }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(trailerResults = it, trailerState = SearchSourceState.READY) },
                        onFailure = { state.copy(trailerState = SearchSourceState.ERROR) },
                    )
                }
            }
            // One request per submitted search (never per keystroke, no system suggestions):
            // Telegram rate-limits searches with FLOOD_WAIT.
            if (telegramEnabled && !reuseTelegram) launch {
                val result = suspendResult {
                    // YouTube link posts play through SmartTube: leave them out without it.
                    val smartTubeUsable = preferences.youtubeEnabled && smartTubeEngine.available
                    telegramRepository.search(query)
                        .filter { smartTubeUsable || it.kind != com.ambient.tv.data.telegram.TelegramMediaKind.YOUTUBE }
                        .map { it.toMediaItem() }
                }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = {
                            telegramAnsweredQuery = query
                            state.copy(telegramResults = it, telegramState = SearchSourceState.READY)
                        },
                        onFailure = { failure -> state.copy(telegramState = SearchSourceState.ERROR,
                            telegramRetryAfterSeconds = (failure as? com.ambient.tv.data.telegram.TelegramFloodWaitException)?.seconds) },
                    )
                }
            }
            // X: one search per submitted query; videos, GIFs and photos like the X page's cards.
            if (xEnabled && !reuseX) launch {
                val result = xRepository.mediaPage(com.ambient.tv.x.XRepository.SEARCH_PREFIX + query, null)
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { page ->
                            xAnsweredQuery = query to xAccount
                            state.copy(xResults = page.items, xCursor = page.cursor, xState = SearchSourceState.READY)
                        },
                        onFailure = { state.copy(xState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (youtubeEnabled) launch {
                val result = suspendResult { smartTubeEngine.search(query).flatMap { it.items }.distinctBy { it.videoId }.take(24) }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(youtubeResults = it, youtubeState = SearchSourceState.READY) },
                        onFailure = { state.copy(youtubeState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (spotifyOwner != null && spotifyOwner.accountGeneration == spotifyResultAccount) {
                val job = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { loadSpotifyResults(query, revision, spotifyOwner) }
                spotifySearchJob = job
                job.start()
            }
            if (radioEnabled) launch {
                val result = suspendResult { radioRepository.search(query = query, limit = 24).items }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(radioResults = it, radioState = SearchSourceState.READY) },
                        onFailure = { state.copy(radioState = SearchSourceState.ERROR) },
                    )
                }
            }
            if (tvheadendEnabled) launch {
                val result = suspendResult { searchLiveTvRepositories(tvRepositories, query, _uiState.value.tvheadendResults) }
                updateForQuery(query, revision) { state ->
                    result.fold(
                        onSuccess = { state.copy(tvheadendResults = it.first, tvheadendState = liveTvSearchState(it.first, it.second)) },
                        onFailure = { state.copy(tvheadendState = SearchSourceState.ERROR) },
                    )
                }
            }
        }
        if (_uiState.value.query.trim() == query && searchRevision == revision) {
            preferences.rememberSearch(query)
            _uiState.update { it.copy(recentSearches = preferences.recentSearches()) }
        }
    }

    fun playRadio(station: RadioStation, onStarted: () -> Unit = {}) {
        viewModelScope.launch {
            radioPlaybackLauncher.play(station, _uiState.value.radioResults)
                .onSuccess { onStarted() }
        }
    }

    private inline fun updateForQuery(query: String, revision: Long, transform: (SearchUiState) -> SearchUiState) {
        _uiState.update { state ->
            if (resultSourceIdentity != currentSourceIdentity()) clearResults(state)
            else if (state.query.trim() == query && searchRevision == revision && state.hasSearched) transform(state) else state
        }
    }
}
