package com.ambient.tv.ui.home

import com.ambient.tv.diagnostics.StartupTrace
import com.ambient.tv.launcher.toLauncherTitle
import com.ambient.tv.ui.common.displayTitle
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.local.genre
import com.ambient.tv.data.local.isLiveTvChannelRow
import com.ambient.tv.data.local.homeRowType
import com.ambient.tv.data.local.systemHomeRowTypes
import com.ambient.tv.data.local.homeSystemReady
import com.ambient.tv.domain.model.LibraryHub
import com.ambient.tv.domain.model.LibraryRecommendation
import com.ambient.tv.domain.model.LibrarySection
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.recommendationScore
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.data.jellyfin.JellyfinRepository
import com.ambient.tv.data.jellyfin.JellyfinBackend
import com.ambient.tv.data.emby.EmbyRepository
import com.ambient.tv.data.emby.EmbyBackend
import com.ambient.tv.data.radio.RADIO_HOME_ITEM_PREFIX
import com.ambient.tv.data.browse.BrowseLoadCoordinator
import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.data.radio.RadioBrowserRepository
import com.ambient.tv.data.radio.RadioStation
import com.ambient.tv.data.radio.localizedLanguageNames
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.ui.telegram.toBrowseItem
import com.ambient.tv.youtube.YouTubeContentCache
import com.ambient.tv.youtube.YouTubeRow
import com.ambient.tv.youtube.HomeYouTubeLoadMode
import com.ambient.tv.youtube.HomeYouTubePins
import com.ambient.tv.youtube.IncompleteYouTubeFeedException
import com.ambient.tv.youtube.smartTubeAuthRejected
import com.ambient.tv.youtube.smartTubeEmptyFeedNeedsAttention
import com.ambient.tv.youtube.smartTubeFeedNeedsAccount
import com.ambient.tv.ui.youtube.YouTubeBrowsePlaybackContext
import com.ambient.tv.server.ServerConnectionManager
import com.ambient.tv.server.ServerConnectionState
import com.ambient.tv.server.JellyfinConnectionManager
import com.ambient.tv.server.EmbyConnectionManager
import com.ambient.tv.ui.common.ContentRowData
import com.ambient.tv.ui.common.MediaTileStyle
import com.ambient.tv.ui.common.PlexRefreshBus
import com.ambient.tv.tvheadend.data.TvheadendRepository
import com.ambient.tv.tvheadend.domain.TvhChannel
import com.ambient.tv.tvheadend.domain.TvhEpgEvent
import com.ambient.tv.livetv.LiveTvArtworkRepository
import com.ambient.tv.spotify.SpotifyRepository
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.connectivity.UnreachableServerGate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.ambient.tv.ui.performance.PerformanceProfileResolver
import com.ambient.tv.util.suspendResult

data class HomeLiveTvItem(val channel: TvhChannel, val event: TvhEpgEvent?, val imageHeaders: Map<String, String> = emptyMap(), val sourceName: String = "")
data class HomeTvRow(val items: List<HomeLiveTvItem>, val title: String)

/** Provider-neutral content for the pinned Home banner. Home contains more than Plex rows, so
 * keeping the banner tied to [MediaItem] would leave TV and provider shortcuts invisible there. */
data class HomeHeroContent(
    val key: String,
    val title: String,
    val artworkUrl: String? = null,
    val thumbnailUrl: String? = null,
    /** The artwork is a transparent logo (TV channel icon), not a full-bleed backdrop. */
    val artworkIsLogo: Boolean = false,
    /** Transparent title/channel logo for the right-hand artwork slot. */
    val titleLogoUrl: String? = null,
    val providerLabel: String? = null,
    val metadata: List<String> = emptyList(),
    val imageHeaders: Map<String, String> = emptyMap(),
    val mediaItem: MediaItem? = null,
    /** Bold line under the title (a live programme's episode title or its channel). */
    val subtitle: String? = null,
    /** Summary for content without a [mediaItem], such as a live programme. */
    val summary: String? = null,
    val live: HomeHeroLive? = null,
    /** Keep TVHeadend logo auth separate when the backdrop is hosted externally by TMDB. */
    val titleLogoHeaders: Map<String, String>? = null,
)

/** Airing window of a live programme, for the hero's LIVE marker and remaining time. */
data class HomeHeroLive(val timeLabel: String, val startEpochSeconds: Long, val stopEpochSeconds: Long)

internal fun MediaItem.toHomeHeroContent() = HomeHeroContent(
    key = "${when {
        ratingKey.startsWith(GAME_HOME_ITEM_PREFIX) -> "games"
        ratingKey.startsWith("trailer-video:") -> "trailers"
        ratingKey.startsWith(RADIO_HOME_ITEM_PREFIX) -> "radio"
        ratingKey.startsWith(com.ambient.tv.data.telegram.TELEGRAM_MEDIA_PREFIX) -> "telegram"
        com.ambient.tv.x.XKeys.owns(ratingKey) -> "x"
        ratingKey.startsWith(HOME_PROGRAMME_REMINDER_PREFIX) -> "reminders"
        ratingKey.startsWith(HOME_YOUTUBE_ITEM_PREFIX) -> "youtube"
        EmbyBackend.owns(ratingKey) -> "emby"
        JellyfinBackend.owns(ratingKey) -> "jellyfin"
        else -> "plex"
    }}:$ratingKey",
    title = title,
    artworkUrl = artUrl,
    thumbnailUrl = thumbUrl,
    titleLogoUrl = logoUrl,
    providerLabel = when {
        ratingKey.startsWith(GAME_HOME_ITEM_PREFIX) ->
            com.ambient.tv.games.GameSystems.byId(ratingKey.substringAfterLast('|'))?.shortName ?: summary
        ratingKey.startsWith("trailer-video:") -> "trailers"
        ratingKey.startsWith(RADIO_HOME_ITEM_PREFIX) -> MediaSystem.RADIO.customName ?: "Radio Browser"
        ratingKey.startsWith(com.ambient.tv.data.telegram.TELEGRAM_MEDIA_PREFIX) -> MediaSystem.TELEGRAM.customName ?: "Monogram"
        com.ambient.tv.x.XKeys.owns(ratingKey) -> MediaSystem.X.customName ?: "X"
        ratingKey.startsWith(HOME_PROGRAMME_REMINDER_PREFIX) -> studio
        ratingKey.startsWith(HOME_YOUTUBE_ITEM_PREFIX) -> "SmartTube"
        EmbyBackend.owns(ratingKey) -> "Emby"
        JellyfinBackend.owns(ratingKey) -> "Jellyfin"
        else -> "Plex"
    },
    mediaItem = this,
)

data class HomeFocusSnapshot(val ratingKey: String?, val rowId: String?)

enum class HomeInitialFocusTarget { RESOLVING, LIVE_TV, RECENT_TV, SHORTCUT, CONTENT, NONE }

/** Lists a media server ranks itself, as just fetched or as last cached. */
private class RankedData(
    val lists: Map<LibraryRecommendation, List<MediaItem>> = emptyMap(),
    /** Similar titles by the rating key they were looked up for. */
    val similar: Map<String, List<MediaItem>> = emptyMap(),
    /** Library key to one of that library's hubs, in the server's order. */
    val hubs: List<Pair<String, LibraryHub>> = emptyList(),
)

private data class HomeTvPreview(val live: List<HomeLiveTvItem> = emptyList(), val recent: List<HomeLiveTvItem> = emptyList())

sealed interface HomeUiState {
    data object NotConfigured : HomeUiState
    data class Waking(val elapsedSeconds: Int) : HomeUiState
    data object LoadingLibrary : HomeUiState
    data class Loaded(
        val rows: List<ContentRowData>,
        val focusedRatingKey: String? = null,
        val focusedRowId: String? = null,
        val hero: HomeHeroContent? = null,
        val liveTvItems: List<HomeLiveTvItem> = emptyList(),
        val shortcuts: List<HomeRowDefinition> = emptyList(),
        val recentTvItems: List<HomeLiveTvItem> = emptyList(),
        val rowKeys: List<String> = emptyList(),
        val tvRows: Map<String, HomeTvRow> = emptyMap(),
        val savedLiveSources: Map<String, String> = emptyMap(),
        val liveTvTitle: String = "",
        val recentTvTitle: String = "",
        val initialFocusTarget: HomeInitialFocusTarget = HomeInitialFocusTarget.NONE,
        /** A library load is still running: empty rows are not yet "no libraries". */
        val loading: Boolean = false,
        val focusRecovery: HomeFocusSnapshot? = null,
        /** Only a player return replaces this visit's initial focus; ordinary D-pad moves do not. */
        val playbackReturnRevision: Int = 0,
        /** Namespaces context revisions from SmartTube, TMDB and Monogram. */
        val playbackReturnToken: String? = null,
        /** Unfiltered provider snapshots used by partial refresh/recovery; never rendered directly. */
        val retainedRows: List<ContentRowData> = rows,
    ) : HomeUiState
    data class Offline(val serverName: String) : HomeUiState
    data class Error(val message: String) : HomeUiState
    data class WakeTimedOut(val serverName: String) : HomeUiState
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connections: com.ambient.tv.connectivity.ServerConnections,
    private val appPreferences: AppPreferences,
    private val gameLibrary: com.ambient.tv.games.library.GameLibraryRepository,
    private val gameMetadata: dagger.Lazy<com.ambient.tv.games.metadata.GameMetadataRepository>,
    private val mediaRepository: MediaRepository,
    val metadataPrefetcher: com.ambient.tv.data.browse.MetadataPrefetcher,
    val availability: com.ambient.tv.data.browse.SourceAvailability,
    private val onlineServices: com.ambient.tv.data.browse.OnlineServiceAvailability,
    private val jellyfinRepository: JellyfinRepository,
    private val embyRepository: EmbyRepository,
    private val connectionManager: ServerConnectionManager,
    private val jellyfinConnectionManager: JellyfinConnectionManager,
    private val embyConnectionManager: EmbyConnectionManager,
    private val tvheadendRepository: TvheadendRepository,
    private val tvheadendConnectionManager: com.ambient.tv.server.TvheadendConnectionManager,
    private val liveTvRegistry: com.ambient.tv.livetv.LiveTvRegistry,
    private val liveTvArtwork: LiveTvArtworkRepository,
    private val plexRefreshBus: PlexRefreshBus,
    private val spotifyProvider: javax.inject.Provider<SpotifyRepository>,
    private val radioRepository: RadioBrowserRepository,
    private val telegramProvider: dagger.Lazy<com.ambient.tv.data.telegram.TelegramRepository>,
    private val xProvider: dagger.Lazy<com.ambient.tv.x.XRepository>,
    private val xAccounts: com.ambient.tv.x.XAccountStore,
    private val xSubscriptions: com.ambient.tv.x.XSubscriptionStore,
    private val homeRowSnapshots: HomeRowSnapshots,
    private val displaySnapshots: com.ambient.tv.data.browse.DisplaySnapshots,
    private val playbackAvailability: com.ambient.tv.data.browse.PlaybackAvailability,
    private val smartTubeProvider: dagger.Lazy<SmartTubeEngine>,
    private val youtubeContentCache: YouTubeContentCache,
    private val youtubePlaybackContext: YouTubeBrowsePlaybackContext,
    private val telegramPlaybackContext: com.ambient.tv.ui.telegram.TelegramPlaybackContext,
    private val photoRepository: com.ambient.tv.data.photos.PhotoRepository,
    private val trailerRepository: com.ambient.tv.trailers.TmdbTrailerRepository,
    private val performanceProfileResolver: PerformanceProfileResolver,
    private val unreachableServers: UnreachableServerGate,
    private val launcherPublisher: com.ambient.tv.launcher.LauncherPublisher,
    private val loadCoordinator: BrowseLoadCoordinator,
    private val rommLibrary: com.ambient.tv.romm.RommLibrary,
    private val moonlightStore: com.ambient.tv.moonlight.MoonlightLibraryStore,
    private val moonlightCatalog: com.ambient.tv.moonlight.MoonlightCatalogRepository,
    private val myMedia: dagger.Lazy<com.ambient.tv.data.mymedia.MyMediaRepository>,
    private val myMediaDatabase: com.ambient.tv.data.mymedia.MyMediaDatabase,
) : ViewModel() {

    private val smartTubeEngine get() = smartTubeProvider.get()
    private val telegramRepository get() = telegramProvider.get()
    private val xRepository get() = xProvider.get()
    private val programmeReminderStore = com.ambient.tv.livetv.LiveTvReminderStore(context)

    val homeHeroStyleKey: String get() = appPreferences.homeHeroStyleKey
    val homeHeroIntensityPercent: Int get() = appPreferences.homeHeroIntensityPercent
    val homeHeroSpreadKey: String get() = appPreferences.homeHeroSpreadKey

    /** Skeletons follow the enabled Home row styles instead of always drawing posters. */
    fun loadingRowStyles(overviewSystem: String? = null): List<MediaTileStyle> =
        homeLoadingRowStyles(
            definitions = appPreferences.homeRows,
            overviewSystem = overviewSystem,
            overviewPageMode = overviewSystem?.let(appPreferences::overviewViewMode),
            systemHomeHiddenRows = appPreferences.systemHomeHiddenRows,
        )

    /** Per loading row: true when it stands in for a Monogram row (SmartTube-style cards). */
    fun loadingRowsMonogram(overviewSystem: String? = null): List<Boolean> =
        homeLoadingRowsMonogram(
            definitions = appPreferences.homeRows,
            overviewSystem = overviewSystem,
            systemHomeHiddenRows = appPreferences.systemHomeHiddenRows,
        )

    private var plexOnly = false
    private var jellyfinOnly = false
    private var embyOnly = false
    /** My Media's own overview: rows from the local library like a media server's page. */
    private var myMediaOnly = false
    /** A system's own overview (Plex, Jellyfin, Emby or My Media) instead of the app home. */
    private val systemOnly: Boolean get() = systemOnly || myMediaOnly
    private var hasEntered = false
    private val _overviewViewMode = MutableStateFlow(HomeRowDefinition.DISPLAY_POSTER)
    /** Poster, landscape or list for the open system overview. Unused on the app home screen. */
    val overviewViewMode: StateFlow<String> = _overviewViewMode.asStateFlow()
    private var jellyfinCollectionJob: Job? = null
    private var embyCollectionJob: Job? = null
    private var loadJob: Job? = null
    private var loadGeneration = 0
    private val _refreshing = MutableStateFlow(false)
    /** The current library request, independently of the initial-content placeholder state. */
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    private var libraryLoading = false
    private var tvPreviewJob: Job? = null
    private var photoJob: Job? = null
    private var trailerJob: Job? = null
    private var radioJob: Job? = null
    private var youtubeJob: Job? = null
    private var telegramJob: Job? = null
    private var telegramRowsPending = false
    private var telegramRowsGeneration = 0
    // Keep empty Home in its loading phase until every enabled async row has answered.
    private var radioRowsPending = false
    private var radioRowsGeneration = 0
    private var youtubeRowsPending = false
    // Declared before the init blocks: they can already publish rows.
    private var lastPublication: Pair<List<ContentRowData>, Boolean>? = null
    private var youtubeRowsGeneration = 0
    /** Identifies which SmartTube account/language owns the Home preview currently on screen. */
    private var youtubeCacheRevision: Long? = null
    private var trailerRowsPending = false
    private var trailerRowsGeneration = 0
    private var photoRowPending = false
    private var photoRowGeneration = 0
    private var tvPreviewGeneration = 0
    private var trailerRows: List<ContentRowData> = emptyList()
    private val trailerPlaybackReturn = HomeTrailerPlaybackReturn()
    private var playbackOrigin: HomePlaybackOrigin? = null
    private var liveTvPlaybackReturn: HomePlaybackReturnRequest? = null
    internal var navigationPlaybackRowId: String? = null
        private set
    internal val pendingYouTubePlaybackReturn = youtubePlaybackContext.pendingReturn
    internal val pendingTelegramPlaybackReturn = telegramPlaybackContext.pendingReturn
    private var radioRows: List<ContentRowData> = emptyList()
    private var gameRows: List<ContentRowData> = emptyList()
    private var gameRowsJob: Job? = null
    /** RomM rows come from the catalog copy on this device; Home never asks the server. */
    private var rommRows: List<ContentRowData> = emptyList()
    private var rommRowsJob: Job? = null
    /** Cached GameStream covers and titles only; no Sunshine network call from Home. */
    private var moonlightRows: List<ContentRowData> = emptyList()
    private var moonlightRowsJob: Job? = null
    private var moonlightPrefetchJob: Job? = null
    private var moonlightRowsGeneration = 0
    /** My Media rows from the local database (never a network call). */
    private var myMediaRowsJob: Job? = null
    private var gameRowsGeneration = 0
    /** The actual stations behind each displayed Radio Browser Home row. */
    private val radioSourceRows = java.util.concurrent.ConcurrentHashMap<String, List<RadioStation>>()
    fun radioHomePlaybackStations(rowId: String): List<RadioStation> = radioSourceRows[rowId].orEmpty()

    private var youtubeRows: List<ContentRowData> = emptyList()
    private var telegramRows: List<ContentRowData> = emptyList()
    /** X rows (sections' media); [xCursors] continues each row for the player's queue. */
    private var xRows: List<ContentRowData> = emptyList()
    private val xCursors = HashMap<String, String?>()
    private var xJob: Job? = null
    private var xRowsPending = false
    private var xRowsGeneration = 0
    private var xLoadedAtMs = 0L
    /** The exact upstream SmartTube group per configured feed, for bounded next/previous. */
    private val youtubeSourceRows = mutableMapOf<String, YouTubeRow>()
    /** YouTube rows shown from the cache on this visit of Home; refreshes leave them still. */
    private val youtubeHomePins = HomeYouTubePins()
    /** "Recently added photos" row; merged into every publish so provider reloads keep it. */
    private var photoRow: ContentRowData? = null
    private var tvPreview = HomeTvPreview()
    private val tvReadAvailability = HomeTvReadAvailability()
    /** Last successful continue-watching list per media server, for the cross-system row. */
    private val continueBySystem = java.util.concurrent.ConcurrentHashMap<String, List<MediaItem>>()
    /** The live TV preview of this load has finished (successfully or not). */
    private var tvPreviewComplete = false
    private var tvPreviewScope: String? = null
    private val savedTvSourceIds = mutableSetOf<String>()

    private var activeFocusKnown = false
    private var activeFocusedRatingKey: String? = null
    private var activeFocusedRowId: String? = null
    private var homeFocusStateKey = HOME_FOCUS_STATE_KEY
    // Persisted focus is for in-session return only; a new app process must not seed its
    // first Home/overview render from yesterday's card. The live ViewModel retains focus
    // normally after the viewer navigates, and explicit player returns still win.
    private var persistedHomeFocusKey: String? = null
    private var persistedHomeFocusRowId: String? = null
    private var homeFocusPersistenceJob: Job? = null

    // Focus moves update only the pinned banner. Keeping it out of uiState prevents every D-pad
    // step from recomposing the Home LazyColumn and all currently visible rows.
    private val _heroContent = MutableStateFlow<HomeHeroContent?>(null)
    val heroContent: StateFlow<HomeHeroContent?> = _heroContent.asStateFlow()

    private val _uiState = MutableStateFlow<HomeUiState>(
        if (appPreferences.isConfigured || appPreferences.isJellyfinConfigured || appPreferences.isEmbyConfigured ||
            appPreferences.isTvheadendConfigured || appPreferences.radioEnabled ||
            (com.ambient.tv.modules.SystemModuleAvailability.monogramOffered && appPreferences.telegramEnabled && appPreferences.homeRows.any { it.enabled && it.system == HomeRowDefinition.SYSTEM_TELEGRAM }) ||
            (appPreferences.xEnabled && xAccounts.current() != null && appPreferences.homeRows.any { it.enabled && it.system == HomeRowDefinition.SYSTEM_X }) ||
            (appPreferences.youtubeEnabled && smartTubeEngine.available && appPreferences.homeRows.any { it.enabled && it.system == HomeRowDefinition.SYSTEM_YOUTUBE }))
            HomeUiState.LoadingLibrary else HomeUiState.NotConfigured,
    )
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()
    val startupWakeState: StateFlow<com.ambient.tv.connectivity.UnreachableServerGateState> = unreachableServers.state

    /** Channel icon URLs point at the TVHeadend server and need the same Basic Auth credentials
     * as the API calls - Coil doesn't share those with [tvheadendRepository]'s own client. */
    val tvheadendImageHeaders: Map<String, String> get() = tvheadendRepository.authHeaders()
    val liveTvTitleArt: StateFlow<Map<String, String>> get() = liveTvArtwork.titleArt
    fun requestHomeLiveTvTitleArt(title: String, scope: kotlinx.coroutines.CoroutineScope) =
        liveTvArtwork.requestTitleArt(listOf(title), scope)
    val autoRefreshIntervalSeconds: Int get() = appPreferences.plexAutoRefreshIntervalSeconds
    val refreshGeneration = plexRefreshBus.generation

    fun focusSnapshot(): HomeFocusSnapshot {
        trailerPlaybackReturn.pendingTarget?.let { return it }
        if (activeFocusKnown) return HomeFocusSnapshot(activeFocusedRatingKey, activeFocusedRowId)
        val loaded = _uiState.value as? HomeUiState.Loaded
        return HomeFocusSnapshot(loaded?.focusedRatingKey, loaded?.focusedRowId)
    }

    /** Commit the most recent D-pad target when leaving Home, without publishing on every step. */
    fun captureFocusForReturn() {
        navigationPlaybackRowId = null
        // A new navigation also releases a touch/companion return with no D-pad focus event.
        // Trailer launches capture first and install their new source queue afterwards.
        trailerPlaybackReturn.clear()
        val current = _uiState.value as? HomeUiState.Loaded ?: return
        if (!activeFocusKnown) return
        homeFocusPersistenceJob?.cancel()
        activeFocusedRatingKey?.takeIf {
            it != persistedHomeFocusKey || activeFocusedRowId != persistedHomeFocusRowId
        }?.let { ratingKey ->
            appPreferences.setSectionFocusSnapshot(homeFocusStateKey, ratingKey, activeFocusedRowId)
            persistedHomeFocusKey = ratingKey
            persistedHomeFocusRowId = activeFocusedRowId
        }
        val hero = _heroContent.value
        if (current.focusedRatingKey == activeFocusedRatingKey &&
            current.focusedRowId == activeFocusedRowId && current.hero == hero
        ) return
        _uiState.value = current.copy(
            focusedRatingKey = activeFocusedRatingKey,
            focusedRowId = activeFocusedRowId,
            hero = hero,
        )
    }

    internal fun captureRowPlayback(rowId: String) {
        captureFocusForReturn()
        navigationPlaybackRowId = rowId
    }

    private fun livePlaybackReturnVisible(request: HomePlaybackReturnRequest): Boolean {
        val rowId = request.target.rowId ?: return false
        val item = request.liveTvSource?.items?.firstOrNull { homeLiveTvFocusKey(it) == request.target.ratingKey }
            ?: return false
        val system = rowId.substringAfter(':', HomeRowDefinition.SYSTEM_TVHEADEND)
        val content = if (rowId.startsWith("recent-tv")) "recent_channels" else "live"
        return hasEnabledRow(system, content) && !homeTvHidden(item.channel.sourceId) && liveTvRegistry.configured().any { it.source.id == item.channel.sourceId }
    }

    private fun playbackRowEnabled(row: ContentRowData): Boolean = when {
        row.id.startsWith("trailers.") -> appPreferences.trailersEnabled
        row.id.startsWith("youtube.") -> appPreferences.youtubeEnabled && smartTubeEngine.available
        row.id.startsWith("telegram.") -> appPreferences.telegramEnabled && telegramRepository.available
        else -> false
    } && appPreferences.homeRows.any { it.enabled && "${it.system}.${it.contentKey}" == row.id }

    /** Preview only the queue launched by this exact Home instance, without claiming it. */
    internal fun pendingPlaybackReturn(
        focusStateKey: String,
        youtube: YouTubeBrowsePlaybackContext.ReturnSnapshot?,
        telegram: com.ambient.tv.ui.telegram.TelegramPlaybackContext.ReturnSnapshot?,
    ): HomePlaybackReturnRequest? {
        val origin = playbackOrigin?.takeIf {
            it.focusStateKey == focusStateKey && homeFocusStateKey == focusStateKey && playbackRowEnabled(it.source)
        } ?: return null
        if (origin.provider == HomePlaybackProvider.TELEGRAM) {
            val snapshot = telegram?.takeIf { it.scope == origin.scope && it.sessionToken == origin.sessionToken &&
                it.sourceRevision == telegramPlaybackContext.sourceRevision() } ?: return null
            val source = snapshot.rows.firstOrNull { it.id == origin.source.id } ?: origin.source
            return HomePlaybackReturnRequest(origin.provider, snapshot.scope, snapshot.revision, source,
                HomeFocusSnapshot(snapshot.target.mediaKey, source.id))
        }
        val snapshot = youtube?.takeIf { it.scope == origin.scope && it.sessionToken == origin.sessionToken }
            ?: return null
        if (origin.provider == HomePlaybackProvider.YOUTUBE && snapshot.cacheRevision != youtubeContentCache.revision()) return null
        val source = if (origin.provider == HomePlaybackProvider.YOUTUBE) origin.source.copy(
            items = snapshot.rows.flatMap { row -> row.items }.distinctBy { it.videoId }.map { it.asHomeMediaItem() },
        ) else origin.source
        val prefix = if (origin.provider == HomePlaybackProvider.TRAILERS) HOME_TRAILER_ITEM_PREFIX else HOME_YOUTUBE_ITEM_PREFIX
        return HomePlaybackReturnRequest(origin.provider, snapshot.scope, snapshot.revision.toLong(), source,
            HomeFocusSnapshot(prefix + snapshot.target.videoId, source.id))
    }

    private fun HomeUiState.Loaded.withCurrentLiveHeroArt(): HomeUiState.Loaded {
        val selected = focusedRowId?.let { tvRows[it] }?.items
            ?.firstOrNull { homeLiveTvFocusKey(it) == focusedRatingKey } ?: return this
        return copy(hero = selected.toHeroContent())
    }

    internal fun preparePlaybackReturn(
        state: HomeUiState,
        focusStateKey: String,
        request: HomePlaybackReturnRequest?,
    ): HomeUiState.Loaded? {
        val current = state as? HomeUiState.Loaded ?: return null
        val expected = request ?: return null
        val unavailable = homeHiddenSystems(homeUnavailableSystems())
        if (expected.source?.id?.substringBefore('.')?.let { it in unavailable } == true) return null
        if (expected.source?.id == ALL_CONTINUE_ROW_ID &&
            expected.source.items.firstOrNull { expected.target.ratingKey in it.allRatingKeys }?.let {
                com.ambient.tv.data.browse.mediaProvider(it.ratingKey) in unavailable
            } == true) return null
        if (expected.provider == HomePlaybackProvider.MEDIA) {
            if (current.playbackReturnToken == expected.key) return null
            if (expected.liveTvSource != null) {
                if (!livePlaybackReturnVisible(expected)) return null
                return prepareHomePlaybackReturn(current, expected)?.withCurrentLiveHeroArt()
            }
            val source = expected.source ?: return null
            // Use the current combined row so a returned player cannot reinsert offline cards.
            val visibleSource = if (source.id == ALL_CONTINUE_ROW_ID)
                current.rows.firstOrNull { it.id == source.id } ?: return null else source
            return prepareHomePlaybackReturn(current, expected.copy(source = visibleSource))?.withCurrentLiveHeroArt()
        }
        val pending = pendingPlaybackReturn(focusStateKey, pendingYouTubePlaybackReturn.value,
            pendingTelegramPlaybackReturn.value)?.takeIf { it.key == expected.key } ?: return null
        return prepareHomePlaybackReturn(current, pending)
    }

    /** Only the return accepted at navigation entry may change this already-visible page. */
    private fun restorePlaybackFocus(focusStateKey: String, request: HomePlaybackReturnRequest?): Boolean {
        val pending = request ?: return false
        if (preparePlaybackReturn(_uiState.value, focusStateKey, pending) == null) return false
        val commit = {
            val latest = if (pending.provider == HomePlaybackProvider.MEDIA) pending else
                pendingPlaybackReturn(focusStateKey, pendingYouTubePlaybackReturn.value, pendingTelegramPlaybackReturn.value)
            val ready = preparePlaybackReturn(_uiState.value, focusStateKey, latest)
            if (latest != null && latest.key == pending.key && ready != null) {
                val source = latest.source
                val itemKey = requireNotNull(ready.focusedRatingKey)
                val rowId = requireNotNull(ready.focusedRowId)
                if (source != null) {
                    trailerPlaybackReturn.startItem(source, itemKey)
                    trailerPlaybackReturn.restoreItem(source.id, itemKey, ready.playbackReturnRevision)
                    when (latest.provider) {
                        HomePlaybackProvider.TRAILERS -> trailerRows = trailerRows.filterNot { it.id == source.id } + source
                        HomePlaybackProvider.YOUTUBE -> youtubeRows = youtubeRows.filterNot { it.id == source.id } + source
                        HomePlaybackProvider.TELEGRAM -> telegramRows = telegramRows.filterNot { it.id == source.id } + source
                        HomePlaybackProvider.MEDIA -> Unit
                    }
                } else {
                    liveTvPlaybackReturn = latest
                    trailerPlaybackReturn.restoreSpecialTarget(HomeFocusSnapshot(itemKey, rowId), ready.playbackReturnRevision)
                }
                activeFocusKnown = true
                activeFocusedRatingKey = itemKey
                activeFocusedRowId = rowId
                _heroContent.value = ready.hero
                queueHomeFocusPersistence(itemKey, rowId)
                _uiState.value = ready
            }
        }
        return when (pending.provider) {
            HomePlaybackProvider.MEDIA -> { commit(); true }
            HomePlaybackProvider.TELEGRAM -> telegramPlaybackContext.commitReturn(pending.scope, pending.contextRevision) { commit() }
            else -> youtubePlaybackContext.commitReturn(pending.scope, pending.contextRevision.toInt()) { commit() }
        }
    }

    init {
        viewModelScope.launch {
            combine(programmeReminderStore.reminders, programmeReminderStore.homeVisible) { entries, visible ->
                entries to visible
            }.distinctUntilChanged().collect {
                if (hasEntered) publishRows(lastPublication?.first ?: retainedHomeRows())
            }
        }
    }

    // Availability emits for every failed request during an outage. Only changed live TV
    // claims need new row data; media badges and artwork observe availability independently.
    init {
        viewModelScope.launch {
            var previousHidden = emptySet<String>()
            var previousTvHidden = emptySet<String>()
            availability.changes.collect {
                val hidden = homeUnavailableSystems()
                // Hidden by configuration, or a programme claim lost with its live TV host.
                val tvHidden = (tvPreview.live + tvPreview.recent).map { it.channel.sourceId }
                    .filter { homeTvHidden(it) || homeTvHostOffline(it) }.toSet()
                val tvChanged = tvReadAvailability.changed(::homeTvReadUnconfirmed)
                if (hasEntered && (tvChanged || hidden != previousHidden || tvHidden != previousTvHidden)) {
                    (_uiState.value as? HomeUiState.Loaded)?.let { republishHomeVisibility() }
                }
                previousHidden = hidden
                previousTvHidden = tvHidden
            }
        }
    }

    // TMDB results repaint only the current hero artwork, never the Home LazyRows. The
    // programme's EPG image and logo are restored automatically when the artwork map resets.
    init {
        viewModelScope.launch {
            liveTvArtwork.titleArt.collect { titleArt ->
                val hero = _heroContent.value ?: return@collect
                if (!hero.key.startsWith("livetv:")) return@collect
                val selected = (_uiState.value as? HomeUiState.Loaded)?.tvRows?.values
                    ?.asSequence()?.flatMap { it.items.asSequence() }
                    ?.firstOrNull { it.homeHeroKey() == hero.key } ?: return@collect
                val updated = selected.toHomeHeroContent(titleArt)
                if (updated != hero) _heroContent.value = updated
            }
        }
    }

    init {
        viewModelScope.launch {
            appPreferences.changes().onStart { emit(Unit) }.map { appPreferences.telegramEnabled }
                .distinctUntilChanged().collectLatest { enabled ->
                    if (!enabled) {
                        clearTelegramRows()
                        return@collectLatest
                    }
                    val telegram = telegramRepository
                    coroutineScope {
                        launch {
                            telegram.catalogRevision.drop(1).collect {
                                if (hasEntered && !systemOnly &&
                                    telegram.available) loadTelegramRows()
                            }
                        }
                        telegram.authorized.collect { authorized ->
                            if (!authorized) clearTelegramRows()
                            else if (hasEntered && !systemOnly) loadTelegramRows()
                        }
                    }
                }
        }
    }

    init {
        // X on/off or another account: the X rows follow (a sign-out removes them).
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                appPreferences.changes().onStart { emit(Unit) }.map { appPreferences.xEnabled },
                xAccounts.session.map { it?.authToken },
            ) { enabled, token -> token?.takeIf { enabled } }
                .distinctUntilChanged().drop(1).collect { activeToken ->
                    // Keyed by the session: switching accounts reloads, not only signing in or out.
                    if (activeToken == null) clearXRows()
                    else {
                        clearXRowsQuietly()
                        if (hasEntered && !systemOnly) loadXRows(force = true)
                    }
                }
        }
        // A subscribed or unsubscribed account refreshes an enabled X "Subscriptions" row.
        viewModelScope.launch {
            xSubscriptions.subscriptions.map { list -> list.map { it.id } }.distinctUntilChanged().drop(1).collect {
                val rowEnabled = appPreferences.homeRows.any {
                    it.enabled && it.system == HomeRowDefinition.SYSTEM_X && it.contentKey == com.ambient.tv.x.XSection.SUBSCRIPTIONS.key
                }
                if (rowEnabled && hasEntered && !systemOnly) loadXRows(force = true)
            }
        }
    }

    private fun clearXRows() {
        xRowsGeneration++
        xJob?.cancel()
        xRowsPending = false
        xRows = emptyList()
        xCursors.clear()
        xLoadedAtMs = 0L
        if (hasEntered && _uiState.value is HomeUiState.Loaded)
            publishRows((_uiState.value as HomeUiState.Loaded).retainedRows)
    }

    private fun xReady(): Boolean = appPreferences.xEnabled && xRepository.signedIn

    /**
     * The cards of an X row with where it continues, for the player's queue and the photo viewer;
     * null for any other row.
     */
    internal fun xRowContext(rowId: String): Triple<List<MediaItem>, String, String?>? {
        val row = xRows.firstOrNull { it.id == rowId } ?: return null
        return Triple(row.items, rowId.removePrefix("${HomeRowDefinition.SYSTEM_X}."), xCursors[rowId])
    }

    /**
     * X rows read the sections' first pages. Entering Home again within [X_ROWS_FRESH_MS] keeps
     * them (X limits requests); a refresh, a new account or a changed row list reads them again.
     */
    private fun loadXRows(force: Boolean = false) {
        if (systemOnly || !xReady()) {
            clearXRowsQuietly()
            return
        }
        val definitions = appPreferences.homeRows.filter {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_X && it.contentKey in HomeRowDefinition.X_ROW_KEYS
        }
        if (definitions.isEmpty()) {
            clearXRowsQuietly()
            return
        }
        val wantedIds = definitions.map { "${HomeRowDefinition.SYSTEM_X}.${it.contentKey}" }
        val fresh = System.currentTimeMillis() - xLoadedAtMs < X_ROWS_FRESH_MS &&
            xRows.map(ContentRowData::id).all { it in wantedIds } && wantedIds.all { id -> xRows.any { it.id == id } || id in xCursors }
        if (!force && fresh && xJob?.isActive != true) return
        val generation = ++xRowsGeneration
        xJob?.cancel()
        xRowsPending = true
        xJob = viewModelScope.launch {
            try {
                val previous = xRows.associateBy(ContentRowData::id)
                val live = HashMap<String, ContentRowData?>()
                var anySuccess = false
                fun publishLive() {
                    if (generation != xRowsGeneration) return
                    xRows = definitions.mapNotNull { definition ->
                        val id = "${HomeRowDefinition.SYSTEM_X}.${definition.contentKey}"
                        if (id in live) live[id] else previous[id]
                    }
                    if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
                }
                coroutineScope {
                    definitions.map { definition ->
                        async {
                            val id = "${HomeRowDefinition.SYSTEM_X}.${definition.contentKey}"
                            // Keyed by account: a request of the previous account is never joined.
                            val page = limitedHomeFetch("x", "home:${definition.contentKey}:${xAccounts.current()?.userId}") {
                                xRepository.mediaPage(definition.contentKey, null)
                            }.getOrNull()
                            if (generation != xRowsGeneration) return@async
                            // A failed section keeps its previous cards; an empty one disappears.
                            if (page != null) {
                                anySuccess = true
                                xCursors[id] = page.cursor
                                live[id] = page.items.take(HOME_ROW_LIMIT).takeIf { it.isNotEmpty() }?.let { items ->
                                    ContentRowData(
                                        id = id,
                                        title = definition.displayTitle(context),
                                        style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                                        items = items,
                                    )
                                }
                            }
                            publishLive()
                        }
                    }.awaitAll()
                }
                if (anySuccess && generation == xRowsGeneration) xLoadedAtMs = System.currentTimeMillis()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the previous rows on a transient failure.
            } finally {
                if (generation == xRowsGeneration) {
                    xRowsPending = false
                    if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
                }
            }
        }
    }

    private fun clearXRowsQuietly() {
        xRowsGeneration++
        xJob?.cancel()
        xRowsPending = false
        xRows = emptyList()
        xCursors.clear()
    }

    private fun clearTelegramRows() {
        telegramRowsGeneration++
        telegramJob?.cancel()
        telegramRowsPending = false
        telegramRows = emptyList()
        if (hasEntered && _uiState.value is HomeUiState.Loaded)
            publishRows((_uiState.value as HomeUiState.Loaded).retainedRows)
    }

    init {
        viewModelScope.launch {
            combine(gameLibrary.revisions, appPreferences.changes().onStart { emit(Unit) }) { _, _ ->
                Triple(gameLibrary.revisionSnapshot(), gameLibrary.titleStyle(), appPreferences.homeRows.filter {
                    it.enabled && it.system == HomeRowDefinition.SYSTEM_GAMES
                })
            }.distinctUntilChanged().drop(1).collect {
                if (hasEntered && !systemOnly) loadGameRows()
            }
        }
        viewModelScope.launch {
            combine(rommLibrary.state, gameLibrary.revisions, appPreferences.changes().onStart { emit(Unit) }) { romm, _, _ ->
                listOf(romm.serverKey, romm.catalog?.fetchedAt, romm.revision, gameLibrary.titleStyle(), appPreferences.isRommConfigured,
                    appPreferences.homeRows.filter { it.enabled && it.system == HomeRowDefinition.SYSTEM_ROMM })
            }.distinctUntilChanged().drop(1).collect {
                if (hasEntered && !systemOnly) loadRommRows()
            }
        }
    }

    init {
        viewModelScope.launch {
            // Scans, imports and watched marks change the rows; follow them calmly.
            combine(myMediaDatabase.revision, appPreferences.changes().onStart { emit(Unit) }) { revision, _ ->
                Triple(revision, appPreferences.homeRows.filter { it.enabled && it.system == HomeRowDefinition.SYSTEM_MY_MEDIA },
                    appPreferences.systemHomeHiddenRows to appPreferences.myMediaHiddenSectionKeys)
            }.distinctUntilChanged().drop(1).collectLatest {
                delay(1_500)
                if (hasEntered && (myMediaOnly || !systemOnly)) launchMyMediaRows()
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(moonlightStore.metadataRevisions, moonlightStore.trustRevisions, appPreferences.changes().onStart { emit(Unit) }) { revision, trustRevision, _ ->
                Triple(revision to trustRevision, appPreferences.moonlightEnabled to appPreferences.moonlightHosts,
                    appPreferences.homeRows.filter { it.enabled &&
                        it.system == HomeRowDefinition.SYSTEM_MOONLIGHT })
            }.distinctUntilChanged().drop(1).collectLatest {
                delay(150)
                if (hasEntered && !systemOnly) loadMoonlightRows()
            }
        }
    }

    init {
        viewModelScope.launch {
            var seen = moonlightStore.artworkRevisions.value
            moonlightStore.artworkChanges.collectLatest { changes ->
                val changedKeys = changes.filterValues { it > seen }.keys
                if (changedKeys.isEmpty()) return@collectLatest
                delay(200)
                val displayed = moonlightRows.flatMap { row -> row.items.mapNotNull { parseMoonlightHomeKey(it.ratingKey) } }
                    .map { (host, app) -> "$host:$app" }.toSet()
                if (hasEntered && displayed.any { it in changedKeys }) {
                    val snapshot = moonlightRows
                    val updated = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        snapshot.map { row ->
                            val items = row.items.map { item ->
                                val key = parseMoonlightHomeKey(item.ratingKey)
                                if (key == null || "${key.first}:${key.second}" !in changedKeys) item
                                else {
                                    val art = moonlightStore.artworkInfo(key.first, key.second)
                                    item.copy(thumbUrl = art?.file?.let { android.net.Uri.fromFile(it).toString() },
                                        gameCoverAspectRatio = art?.aspectRatio ?: 2f / 3f)
                                }
                            }
                            if (items == row.items) row else row.copy(items = items)
                        }
                    }
                    if (moonlightRows === snapshot && updated != snapshot) {
                        moonlightRows = updated
                        if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
                    }
                }
                seen = changes.values.maxOrNull() ?: seen
            }
        }
    }

    init {
        var favoriteIds = appPreferences.radioFavorites.map(RadioStation::id)
        var recentIds = appPreferences.recentRadioStations.map(RadioStation::id)
        viewModelScope.launch {
            appPreferences.changes().collect {
                val nextFavorites = appPreferences.radioFavorites.map(RadioStation::id)
                val nextRecent = appPreferences.recentRadioStations.map(RadioStation::id)
                if (nextFavorites != favoriteIds || nextRecent != recentIds) {
                    favoriteIds = nextFavorites
                    recentIds = nextRecent
                    if (hasEntered && !systemOnly) loadRadioRows()
                }
            }
        }
    }

    init {
        // A system whose login was just confirmed or rejected joins or leaves Home.
        viewModelScope.launch {
            com.ambient.tv.data.local.LoginStateSignal.generation.drop(1).collect {
                // Initial authentication can complete while Home restores disk rows.
                // Reconcile the available systems without invalidating every provider cache.
                refresh(invalidateCache = false)
            }
        }
        // Address/login saved elsewhere (backup import, companion transfer) but not yet confirmed:
        // confirm it once here, so a working server appears without a manual connection test.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (appPreferences.hasPlexEndpoint && !appPreferences.plexLoginVerified) connectionManager.testCurrentServer()
            if (appPreferences.hasTvheadendEndpoint && !appPreferences.tvheadendLoginVerified) tvheadendRepository.testConnection()
        }
    }

    init {
        viewModelScope.launch {
            var previousHidden = emptySet<String>()
            unreachableServers.state.collect {
                val hidden = homeUnavailableSystems()
                if (hidden == previousHidden) return@collect
                previousHidden = hidden
                if (!hasEntered) return@collect
                when (_uiState.value) {
                    // Reconcile visible shelves without dropping the backing snapshots.
                    is HomeUiState.Loaded -> republishHomeVisibility()
                    is HomeUiState.Offline, is HomeUiState.Error, is HomeUiState.WakeTimedOut ->
                        republishHomeVisibility()
                    else -> Unit
                }
            }
        }
    }


    init {
        viewModelScope.launch {
            onlineServices.state.map { it.unavailableServices(com.ambient.tv.data.browse.ONLINE_SERVICE_KEYS) }
                .distinctUntilChanged().collect {
                    if (hasEntered && _uiState.value is HomeUiState.Loaded) republishHomeVisibility()
                }
        }
    }

    init {
        // Update programme claims when the service changes.
        viewModelScope.launch {
            var wasOnline = false
            tvheadendConnectionManager.state
                .map { it is ServerConnectionState.Online }
                .distinctUntilChanged()
                .collect { online ->
                    if (hasEntered) {
                        (_uiState.value as? HomeUiState.Loaded)?.let { publishRows(it.retainedRows) }
                        if (online && !wasOnline && tvPreviewJob?.isActive != true &&
                            !systemOnly &&
                            appPreferences.isTvheadendConfigured
                        ) startTvPreview()
                    }
                    wasOnline = online
                }
        }
    }

    /** The entry hook expires caches first; adopt this page's context before starting any reads. */
    internal fun enter(
        plexOnly: Boolean = false,
        jellyfinOnly: Boolean = false,
        embyOnly: Boolean = false,
        focusStateKey: String = HOME_FOCUS_STATE_KEY,
        playbackReturn: HomePlaybackReturnRequest? = null,
        myMediaOnly: Boolean = false,
    ) {
        restorePlaybackFocus(focusStateKey, playbackReturn)
        trailerPlaybackReturn.enter()
        hasEntered = true
        // Like the SmartTube page, a new opening shows the order of the last completed load;
        // returning from playback keeps the visit's tiles so the played card stays in place.
        start(plexOnly, jellyfinOnly, embyOnly, focusStateKey, refreshing = false, youtubeMode = HomeYouTubeLoadMode.OPEN,
            youtubeAdoptFreshOrder = playbackReturn == null, myMediaOnly = myMediaOnly)
    }

    private var explicitHomeReloadGeneration = -1

    private fun start(
        plexOnly: Boolean,
        jellyfinOnly: Boolean,
        embyOnly: Boolean,
        focusStateKey: String = homeFocusStateKey,
        refreshing: Boolean,
        youtubeMode: HomeYouTubeLoadMode = HomeYouTubeLoadMode.BACKGROUND,
        youtubeAdoptFreshOrder: Boolean = false,
        only: Set<String>? = null,
        myMediaOnly: Boolean = this.myMediaOnly,
    ) {
        val nextMediaIdentities = homeRowSnapshots.mediaIdentities()
        val mediaIdentityChanged = currentMediaIdentities != nextMediaIdentities
        currentMediaIdentities = nextMediaIdentities
        val sameContext = this.plexOnly == plexOnly && this.jellyfinOnly == jellyfinOnly &&
            this.embyOnly == embyOnly && this.myMediaOnly == myMediaOnly && homeFocusStateKey == focusStateKey && !mediaIdentityChanged
        val keepSnapshot = _uiState.value is HomeUiState.Loaded && sameContext
        // A reconnect names the recovered sources; everything else keeps its rows untouched.
        fun wants(vararg keys: String): Boolean = only == null || keys.any { key ->
            only.any { com.ambient.tv.data.browse.browseSourceMatches(it, setOf(key)) }
        }
        val reloadTv = liveTvRegistry.configured().any { wants(it.source.system, it.source.id) }
        if (only != null && sameContext && !wants(
                HomeRowDefinition.SYSTEM_PLEX, HomeRowDefinition.SYSTEM_JELLYFIN, HomeRowDefinition.SYSTEM_EMBY)) {
            startIndependentRows(refreshing, youtubeMode, youtubeAdoptFreshOrder, ::wants)
            if (reloadTv && !systemOnly) startTvPreview(youtubeMode == HomeYouTubeLoadMode.EXPLICIT)
            republishHomeVisibility()
            return
        }
        loadGeneration++
        explicitHomeReloadGeneration = -1
        loadJob?.cancel()
        jellyfinCollectionJob?.cancel()
        jellyfinCollectionJob = null
        embyCollectionJob?.cancel()
        embyCollectionJob = null
        this.plexOnly = plexOnly
        this.jellyfinOnly = jellyfinOnly
        this.embyOnly = embyOnly
        this.myMediaOnly = myMediaOnly
        _overviewViewMode.value = systemOverviewPageMode() ?: HomeRowDefinition.DISPLAY_POSTER
        if (homeFocusStateKey != focusStateKey || mediaIdentityChanged) {
            trailerPlaybackReturn.clear()
            homeFocusStateKey = focusStateKey
            persistedHomeFocusKey = null
            persistedHomeFocusRowId = null
            activeFocusKnown = false
            activeFocusedRatingKey = null
            activeFocusedRowId = null
        }
        _refreshing.value = false
        // Empty Home remains loading while independent providers may still produce rows.
        libraryLoading = appPreferences.isConfigured || appPreferences.isJellyfinConfigured || appPreferences.isEmbyConfigured
        val nextTvScope = liveTvRegistry.configured().joinToString {
            com.ambient.tv.livetv.liveTvDisplayNamespace(displaySnapshots, it, liveTvRegistry).orEmpty()
        }
        // A media-server reconnect does not re-read unrelated TV sources (their rows stay put).
        val restartTv = reloadTv || !keepSnapshot || tvPreviewScope != nextTvScope
        if (restartTv) {
            ++tvPreviewGeneration
            tvPreviewJob?.cancel()
            tvPreviewComplete = false
        }
        if (!keepSnapshot || tvPreviewScope != nextTvScope) {
            tvPreview = HomeTvPreview()
            savedTvSourceIds.clear()
        }
        // Retain each provider's last answer until its asynchronous replacement arrives.
        if (!keepSnapshot) {
            continueBySystem.clear()
            lastPublication = null
            if (_uiState.value is HomeUiState.Loaded) {
                _uiState.value = HomeUiState.LoadingLibrary
                _heroContent.value = null
            }
        }
        tvPreviewScope = nextTvScope
        if (!keepSnapshot) showStartScene()
        // Only the first paint is held; a Home that already shows rows updates in place. A second
        // entry while that first paint is still held (login confirmed, a server reconnecting)
        // keeps collecting into it instead of starting the wait and its placeholders over.
        if (_uiState.value is HomeUiState.Loaded) flushColdStartReveal()
        else if (!(coldStartReveal.active && sameContext)) beginColdStartReveal()
        startIndependentRows(refreshing, youtubeMode, youtubeAdoptFreshOrder, ::wants)
        if (restartTv && !systemOnly && liveTvRegistry.configured().isNotEmpty()) startTvPreview(youtubeMode == HomeYouTubeLoadMode.EXPLICIT)
        if ((jellyfinOnly || embyOnly || myMediaOnly) && !refreshing && _uiState.value !is HomeUiState.Loaded) {
            libraryLoading = true
            // Hydration and cached row construction run in launchLoad, off the UI thread.
        }
        if (jellyfinOnly) {
            if (!appPreferences.isJellyfinConfigured) { _uiState.value = HomeUiState.NotConfigured; return }
            launchLoad(explicitReload = youtubeMode == HomeYouTubeLoadMode.EXPLICIT) { cached ->
                if (connectForHome(cached, "jellyfin")) loadJellyfinLibrary()
                else { availability.unreachable("jellyfin"); failOrContinue(HomeUiState.Offline(activeServerName())) }
            }
            return
        }
        if (embyOnly) {
            if (!appPreferences.isEmbyConfigured) { _uiState.value = HomeUiState.NotConfigured; return }
            launchLoad(explicitReload = youtubeMode == HomeYouTubeLoadMode.EXPLICIT) { cached ->
                if (connectForHome(cached, "emby")) loadEmbyLibrary()
                else { availability.unreachable("emby"); failOrContinue(HomeUiState.Offline(activeServerName())) }
            }
            return
        }
        if (myMediaOnly) {
            if (!myMediaDatabase.exists()) { _uiState.value = HomeUiState.NotConfigured; return }
            // Local database: no connection, no wake, and USB drives work without a network.
            launchLoad(explicitReload = youtubeMode == HomeYouTubeLoadMode.EXPLICIT, requiresNetwork = false) { loadMyMediaRows() }
            return
        }
        if (!appPreferences.isConfigured && !appPreferences.isJellyfinConfigured && !appPreferences.isEmbyConfigured) {
            if (appPreferences.isTvheadendConfigured || trailerJob?.isActive == true || myMediaRowsJob?.isActive == true ||
                radioJob?.isActive == true || radioRows.isNotEmpty() ||
                telegramJob?.isActive == true || telegramRows.isNotEmpty() ||
                xJob?.isActive == true || xRows.isNotEmpty() ||
                youtubeJob?.isActive == true || youtubeRows.isNotEmpty() ||
                (appPreferences.youtubeEnabled && smartTubeEngine.available && appPreferences.homeRows.any {
                    it.enabled && it.system == HomeRowDefinition.SYSTEM_YOUTUBE
                })) {
                // The independent TV job publishes as soon as channels are ready.
                if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary
            } else {
                _uiState.value = HomeUiState.NotConfigured
            }
            return
        }
        // A refresh has just emptied the caches: publishing them would blank the rows on screen
        // (and drop focus) until the reload lands. Keep what is shown and swap it in place.
        // The same holds when returning from Detail: partially evicted caches would briefly
        // drop rows, and the row the user came from would lose its restored selection.
        libraryLoading = true
        // Keep existing rows until asynchronous cache hydration completes.
        // A retry from an error screen shows the startup progress, not the old error, while it runs.
        if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary
        // TVHeadend connects (and wakes) like the media servers; its rows load independently of this result.
        if (appPreferences.isTvheadendConfigured) viewModelScope.launch { connections.ensure("tvheadend", com.ambient.tv.connectivity.ConnectReason.START) }
        launchLoad(explicitReload = youtubeMode == HomeYouTubeLoadMode.EXPLICIT) { cached ->
            if (!appPreferences.isConfigured && !appPreferences.isJellyfinConfigured && appPreferences.isEmbyConfigured) {
                if (connectForHome(cached, "emby")) loadEmbyLibrary()
                else { availability.unreachable("emby"); failOrContinue(HomeUiState.Offline(activeServerName())) }
                return@launchLoad
            }
            if (!appPreferences.isConfigured && appPreferences.isJellyfinConfigured) {
                val connected = listOf(
                    async { connectForHome(cached, "jellyfin").also { if (it) loadJellyfinLibrary() else availability.unreachable("jellyfin") } },
                    async {
                        if (!appPreferences.isEmbyConfigured) false
                        else connectForHome(cached, "emby")
                            .also { if (it) loadEmbyLibrary() else availability.unreachable("emby") }
                    },
                ).awaitAll()
                if (connected.none { it }) failOrContinue(HomeUiState.Offline(activeServerName()))
                return@launchLoad
            }
            // While Jellyfin/Emby may still connect, a Plex failure must not take over the screen.
            val othersPending = !plexOnly && (appPreferences.isJellyfinConfigured || appPreferences.isEmbyConfigured)
            var plexFailure: HomeUiState? = null
            fun plexFailed(failure: HomeUiState) {
                availability.unreachable("plex")
                if (_uiState.value is HomeUiState.Loaded) return
                if (othersPending) plexFailure = failure else failOrContinue(failure)
            }
            val stateJob = launch {
                // Skip the replayed state: it belongs to an earlier attempt (e.g. a stale error).
                connectionManager.state.drop(1).collect { state ->
                    when (state) {
                        ServerConnectionState.NotConfigured -> if (!appPreferences.isConfigured && _uiState.value !is HomeUiState.Loaded) {
                            _uiState.value = HomeUiState.NotConfigured
                        }
                        ServerConnectionState.Checking,
                        ServerConnectionState.Connecting -> if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary
                        ServerConnectionState.SendingWakePacket -> if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.Waking(0)
                        is ServerConnectionState.Waking -> if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.Waking(state.elapsedSeconds)
                        ServerConnectionState.WakeTimedOut -> {
                            cached.await()
                            plexFailed(HomeUiState.WakeTimedOut(activeServerName()))
                        }
                        ServerConnectionState.Offline -> {
                            cached.await()
                            plexFailed(HomeUiState.Offline(activeServerName()))
                        }
                        is ServerConnectionState.Error -> {
                            cached.await()
                            plexFailed(HomeUiState.Error(state.message))
                        }
                        is ServerConnectionState.Online -> Unit
                    }
                }
            }
            val plexConnected = async { connectForHome(cached, "plex") }
            val jellyfinConnected = async {
                !plexOnly && appPreferences.isJellyfinConfigured && connectForHome(cached, "jellyfin")
                    .also { if (!it) availability.unreachable("jellyfin") }
            }
            val embyConnected = async {
                !plexOnly && appPreferences.isEmbyConfigured && connectForHome(cached, "emby")
                    .also { if (!it) availability.unreachable("emby") }
            }
            val providerLoads = listOf(
                async {
                    plexConnected.await() && loadLibrary { failure ->
                        // Same rules as a connection failure: other servers may still fill Home.
                        if (_uiState.value !is HomeUiState.Loaded) {
                            plexFailure = failure
                            if (!othersPending) failOrContinue(failure)
                        }
                    }
                },
                async { jellyfinConnected.await().also { if (it) appendJellyfinRows() } },
                async { embyConnected.await().also { if (it) appendEmbyRows() } },
            )
            if (providerLoads.awaitAll().none { it }) {
                failOrContinue(plexFailure ?: HomeUiState.Offline(activeServerName()))
            }
            stateJob.cancel()
        }
    }

    private var currentMediaIdentities: Map<String, String> = emptyMap()
    private var startSceneJob: Job? = null
    private var saveStartSceneJob: Job? = null
    private var savedStartSceneKey: String? = null

    /**
     * App Home opens on the backdrop it opened on last time, before any row is ready, so a cold
     * start begins with the ambient scene instead of grey placeholders. The first real paint
     * replaces it (usually with the same artwork). System overviews keep their own backdrop.
     */
    private fun showStartScene() {
        startSceneJob?.cancel()
        saveStartSceneJob?.cancel()
        savedStartSceneKey = null
        if (systemOnly || _uiState.value is HomeUiState.Loaded) return
        startSceneJob = viewModelScope.launch {
            val snapshot = homeRowSnapshots.readStartScene() ?: return@launch
            val scope = currentStartSceneScope(snapshot.scene.key, display = true) ?: return@launch
            if (scope != snapshot.scope) return@launch
            savedStartSceneKey = snapshot.scene.key
            if (_uiState.value !is HomeUiState.Loaded && _heroContent.value == null)
                _heroContent.value = snapshot.scene.asHero()
        }
    }

    /**
     * The start scene is display data tied to the source which supplied it. [display] checks a
     * saved scene without starting the YouTube engine on the first frame; saving resolves it.
     */
    private suspend fun currentStartSceneScope(key: String, display: Boolean = false): String? {
        val system = key.substringBefore(':')
        val identity = when (system) {
            "plex", "jellyfin", "emby" -> {
                val current = homeRowSnapshots.mediaIdentities()[system]
                current?.takeIf { it == currentMediaIdentities[system] }
            }
            "youtube" -> if (!appPreferences.youtubeEnabled || !smartTubeEngine.available) null
                else smartTubeEngine.lastBrowseScope()?.takeIf { display }
                    ?: suspendResult { smartTubeEngine.browseScope() }.getOrNull()
            "livetv" -> tvPreviewScope?.takeIf(String::isNotBlank)
            "trailers" -> system.takeIf { appPreferences.trailersEnabled && trailerRepository.configured }
            "radio" -> system.takeIf { appPreferences.radioEnabled }
            else -> null
        } ?: return null
        return homeRowSnapshots.startSceneScope(identity, context.resources.configuration.locales[0].toLanguageTag())
    }

    /** Remember the hero this visit opened on, with its source and current layout identity. */
    private fun rememberStartScene(hero: HomeHeroContent?) {
        if (systemOnly || hero == null || hero.key == savedStartSceneKey) return
        val scene = HomeStartScene.of(hero) ?: return
        saveStartSceneJob?.cancel()
        saveStartSceneJob = viewModelScope.launch {
            val scope = currentStartSceneScope(scene.key) ?: return@launch
            if (_heroContent.value?.key == scene.key) {
                savedStartSceneKey = scene.key
                homeRowSnapshots.saveStartScene(scene, scope)
            }
        }
    }

    /** Rows that do not depend on the media-server connection; [wants] limits a targeted reload. */
    private fun startIndependentRows(
        refreshing: Boolean,
        youtubeMode: HomeYouTubeLoadMode,
        youtubeAdoptFreshOrder: Boolean,
        wants: (Array<out String>) -> Boolean,
    ) {
        fun wanted(vararg keys: String) = wants(keys)
        if (wanted("files", "dlna")) loadPhotoRow()
        if (wanted("trailers")) loadTrailerRows()
        if (wanted("radio")) loadRadioRows(forceRefresh = refreshing)
        if (wanted("games")) loadGameRows()
        if (wanted("romm")) loadRommRows()
        // On its own overview the page load reads them (start → launchLoad).
        if (wanted("mymedia") && !systemOnly) launchMyMediaRows()
        if (wanted("moonlight")) {
            loadMoonlightRows()
            if (!systemOnly) prefetchMoonlightCatalogs(refreshing)
            else moonlightPrefetchJob?.cancel()
        }
        if (wanted("youtube")) loadYouTubeRows(youtubeMode, youtubeAdoptFreshOrder)
        if (wanted("telegram")) loadTelegramRows()
        if (wanted("x")) loadXRows(force = refreshing)
    }

    /**
     * A source recovered while Home is open (a woken server, the network). Only those sources
     * reload; the other rows, the focus and the hero stay where they are. Without visible rows
     * (an error page) the whole page is entered again as before.
     */
    internal fun reconnected(sources: Set<String>) {
        if (!hasEntered) return
        val targeted = sources.takeUnless { "*" in it }
            ?.takeIf { _uiState.value is HomeUiState.Loaded || coldStartReveal.active }
        start(plexOnly, jellyfinOnly, embyOnly, homeFocusStateKey, refreshing = false, only = targeted)
    }

    private suspend fun connectForHome(cached: Deferred<Unit>, provider: String): Boolean {
        val connected = StartupTrace.span("startup: Home connection") {
            connections.ensure(provider, com.ambient.tv.connectivity.ConnectReason.START)
        }
        // Keep the first fast response from racing saved rows or replacing them with an error.
        cached.await()
        return connected
    }

    /** Runs a library load; until it ends, an empty Home shows loading instead of "no libraries". */
    private fun launchLoad(
        explicitReload: Boolean = false,
        requiresNetwork: Boolean = true,
        block: suspend kotlinx.coroutines.CoroutineScope.(Deferred<Unit>) -> Unit,
    ) {
        val generation = ++loadGeneration
        explicitHomeReloadGeneration = if (explicitReload) generation else -1
        libraryLoading = true
        _refreshing.value = true
        val providers = browseProviders
        loadJob = viewModelScope.launch {
            val cached = async<Unit> {
                val restoreStarted = android.os.SystemClock.elapsedRealtime()
                StartupTrace.span("startup: media restore") {
                    coroutineScope {
                        if ("plex" in providers) launch { mediaRepository.restoreHomeCache(HOME_SOURCE_PREVIEW_LIMIT) }
                        if ("jellyfin" in providers) launch { jellyfinRepository.restoreHomeCache(JELLYFIN_HOME_PREVIEW_LIMIT) }
                        if ("emby" in providers) launch { embyRepository.restoreHomeCache(EMBY_HOME_PREVIEW_LIMIT) }
                    }
                }
                val restored = withContext(kotlinx.coroutines.Dispatchers.Default) { cachedRows() }.orEmpty()
                if (generation == loadGeneration) {
                    if (restored.isNotEmpty()) {
                        val visible = retainedHomeRows()
                        publishRows(sortCombinedRows(mergeColdStartHomeRows(visible, restored)))
                    }
                    timber.log.Timber.i("Home: media cache read in %d ms (%d rows)",
                        android.os.SystemClock.elapsedRealtime() - restoreStarted, restored.size)
                    coldStartReveal.mediaCacheRestored()
                }
            }
            if (requiresNetwork && !availability.hasNetwork()) {
                cached.await()
                failOrContinue(HomeUiState.Offline(activeServerName()))
                return@launch
            }
            StartupTrace.span("startup: Home provider load") { block(cached) }
            // These provider jobs retain old collection rows while enriching the replacement.
            // Their response belongs to this reload even though regular rows publish earlier.
            jellyfinCollectionJob?.join()
            embyCollectionJob?.join()
        }.also { job ->
            // Include all structured child requests, including cache hydration. A cancelled
            // predecessor cannot make a replacement reload appear complete.
            job.invokeOnCompletion {
                viewModelScope.launch {
                    if (generation != loadGeneration) return@launch
                    explicitHomeReloadGeneration = -1
                    _refreshing.value = false
                    libraryLoading = false
                    flushRefreshHold()
                    if (_uiState.value is HomeUiState.Loaded) republishHomeVisibility()
                }
            }
        }
    }

    val browseProviders: List<String>
        get() = homeBrowseProviders(
            appPreferences.isConfigured, appPreferences.isJellyfinConfigured, appPreferences.isEmbyConfigured,
            plexOnly, jellyfinOnly, embyOnly, myMediaOnly,
        )

    fun reconnectSources(plexOnly: Boolean, jellyfinOnly: Boolean, embyOnly: Boolean, myMediaOnly: Boolean = false): Set<String> = buildSet {
        addAll(homeBrowseProviders(
            appPreferences.isConfigured, appPreferences.isJellyfinConfigured, appPreferences.isEmbyConfigured,
            plexOnly, jellyfinOnly, embyOnly, myMediaOnly,
        ))
        if (!plexOnly && !jellyfinOnly && !embyOnly && !myMediaOnly) {
            addAll(liveTvRegistry.configured().map { it.source.system })
            // Reconnecting an account can restore its Home shortcuts as well as its own page.
            if (appPreferences.youtubeEnabled && smartTubeEngine.available && appPreferences.homeRows.any {
                it.enabled && it.system == HomeRowDefinition.SYSTEM_YOUTUBE
            }) add("youtube")
            if (appPreferences.spotifyEnabled && appPreferences.homeRows.any {
                it.enabled && it.system == HomeRowDefinition.SYSTEM_SPOTIFY
            }) add("spotify")
            if (configuredRow(HomeRowDefinition.SYSTEM_PHOTOS, "recent") != null) {
                add("files")
                add("dlna")
            }
            if (appPreferences.trailersEnabled && trailerRepository.configured) add("trailers")
            if (appPreferences.radioEnabled) add("radio")
            if (appPreferences.telegramEnabled) add("telegram")
            if (appPreferences.xEnabled) add("x")
            if (appPreferences.isRommConfigured) add("romm")
        }
    }

    /** Re-reads Home when a source failed although its server is reachable; true when it did. */
    fun retryOffline(): Boolean {
        if (!hasEntered || loadJob?.isActive == true || !availability.hasNetwork()) return false
        if (browseProviders.any { availability.browseUnconfirmed(it) && !availability.serverOffline(it) &&
                availability.reportedState(it) != com.ambient.tv.data.browse.SourceHealth.AUTH_REQUIRED }) {
            start(plexOnly, jellyfinOnly, embyOnly, homeFocusStateKey, refreshing = false)
            return true
        }
        return false
    }

    /**
     * Background refresh after playback or an action elsewhere. Visible rows stay as they are and
     * the refreshed rows replace them in one step when the reload completes (at most
     * [REFRESH_HOLD_MS] later), instead of tiles and rows visibly reloading one by one.
     */
    fun refresh() {
        beginRefreshHold()
        refresh(invalidateCache = true)
    }

    private var refreshHoldActive = false
    private var heldPublication: Pair<List<ContentRowData>, Boolean>? = null
    private var refreshHoldJob: Job? = null

    private fun beginRefreshHold() {
        val loaded = _uiState.value as? HomeUiState.Loaded ?: return
        if (loaded.rows.isEmpty()) return
        refreshHoldActive = true
        refreshHoldJob?.cancel()
        refreshHoldJob = viewModelScope.launch {
            delay(REFRESH_HOLD_MS)
            flushRefreshHold()
        }
    }

    private val coldStartReveal = HomeColdStartReveal()
    private var coldStartRevealJob: Job? = null

    /** Holds the very first Home paint until the saved shelves of all sources are together. */
    private fun beginColdStartReveal() {
        coldStartRevealJob?.cancel()
        heldPublication = null
        coldStartReveal.begin(mediaConfigured = appPreferences.isConfigured ||
            appPreferences.isJellyfinConfigured || appPreferences.isEmbyConfigured)
        coldStartRevealJob = viewModelScope.launch {
            if (!coldStartReveal.awaitReady()) return@launch
            StartupTrace.event("startup: Home reveal")
            val held = heldPublication?.first
            timber.log.Timber.i("Home cold start: first paint after %d ms (%s; %d rows held: %s)",
                coldStartReveal.elapsed, coldStartReveal.reason, held?.size ?: 0,
                held?.joinToString(limit = 12) { it.id }.orEmpty())
            flushColdStartReveal()
        }
    }

    /** Rows later publications build on: the visible ones, or those held for the first paint. */
    private fun retainedHomeRows(): List<ContentRowData> =
        (_uiState.value as? HomeUiState.Loaded)?.retainedRows
            ?: heldPublication?.first?.takeIf { coldStartReveal.active }.orEmpty()

    private fun flushColdStartReveal() {
        if (!coldStartReveal.active) return
        coldStartReveal.end()
        coldStartRevealJob?.cancel()
        coldStartRevealJob = null
        if (refreshHoldActive) return
        heldPublication?.let { (rows, hasRows) ->
            heldPublication = null
            publishRowsInternal(rows, hasRows)
        }
    }

    private fun flushRefreshHold() {
        if (!refreshHoldActive) return
        refreshHoldActive = false
        refreshHoldJob?.cancel()
        refreshHoldJob = null
        heldPublication?.let { (rows, hasRows) ->
            heldPublication = null
            publishRowsInternal(rows, hasRows)
        }
    }

    fun reload() {
        if (_refreshing.value) return
        trailerPlaybackReturn.clear()
        unreachableServers.allowWakeRetry()
        captureFocusForReturn()
        refresh(invalidateCache = true, youtubeMode = HomeYouTubeLoadMode.EXPLICIT)
    }

    /** Stop wake attempts from cold start and let other systems remain usable. */
    fun cancelStartupWake() {
        if (!unreachableServers.current().waking) return
        unreachableServers.cancelStartupWake()
        // SharedConnectRun owns the actual wake; cancelling just loadJob does not stop it.
        loadGeneration++
        loadJob?.cancel()
        jellyfinCollectionJob?.cancel()
        embyCollectionJob?.cancel()
        libraryLoading = false
        _refreshing.value = false
        republishHomeVisibility()
    }

    private fun refresh(invalidateCache: Boolean, youtubeMode: HomeYouTubeLoadMode = HomeYouTubeLoadMode.BACKGROUND) {
        if (!hasEntered) return
        loadGeneration++
        loadJob?.cancel()
        jellyfinCollectionJob?.cancel()
        embyCollectionJob?.cancel()
        if (invalidateCache) mediaRepository.refreshCaches()
        start(
            plexOnly = plexOnly,
            jellyfinOnly = jellyfinOnly,
            embyOnly = embyOnly,
            focusStateKey = homeFocusStateKey,
            refreshing = true,
            youtubeMode = youtubeMode,
        )
    }

    /** Collection rows only return with the later enrichment pass; keep the shown ones until then. */
    private fun keepPendingCollectionRows(system: String, rows: List<ContentRowData>, enrichment: Job?): List<ContentRowData> {
        val prefix = "$system.collection."
        if (enrichment?.isActive != true || rows.any { it.id.startsWith(prefix) }) return rows
        val shown = retainedHomeRows().filter { it.id.startsWith(prefix) }
        if (shown.isEmpty()) return rows
        val at = rows.indexOfFirst { it.id.startsWith("$system.library.") }.takeIf { it >= 0 } ?: rows.size
        return rows.subList(0, at) + shown + rows.subList(at, rows.size)
    }

    /** A failed source never replaces an already visible saved catalog. */
    private fun failOrContinue(failure: HomeUiState) {
        // Saved shelves still held for the first paint count as visible content.
        flushColdStartReveal()
        val loaded = _uiState.value as? HomeUiState.Loaded
        // An offline media server must not replace already visible cached Home feeds.
        // Recovery remains in the compact status above the unchanged shelves.
        if (loaded != null) {
            republishHomeVisibility()
            return
        }
        unreachableServers.refresh()
        val now = unreachableServers.current()
        if (now.canDismiss || now.offline.isNotEmpty()) publishRows(emptyList())
        else if (now.pending) _uiState.value = HomeUiState.LoadingLibrary
        else _uiState.value = failure
    }

    private fun activeServerName(): String = when {
        embyOnly || (!appPreferences.isConfigured && !appPreferences.isJellyfinConfigured && appPreferences.isEmbyConfigured) ->
            appPreferences.activeEmbyServerProfile()?.name?.takeIf { it.isNotBlank() }
                ?: appPreferences.embyHost.takeIf { it.isNotBlank() }
        jellyfinOnly || !appPreferences.isConfigured ->
            appPreferences.activeJellyfinServerProfile()?.name?.takeIf { it.isNotBlank() }
                ?: appPreferences.jellyfinHost.takeIf { it.isNotBlank() }
        else -> appPreferences.activeServerProfile()?.name?.takeIf { it.isNotBlank() }
            ?: appPreferences.host.takeIf { it.isNotBlank() }
    } ?: context.getString(R.string.home_server_generic_name)

    private fun cachedRows(): List<ContentRowData>? {
        val includePlex = !jellyfinOnly && !embyOnly && !myMediaOnly && (plexOnly || appPreferences.isConfigured)
        val includeJellyfin = !plexOnly && !embyOnly && !myMediaOnly && appPreferences.isJellyfinConfigured
        val includeEmby = !plexOnly && !jellyfinOnly && !myMediaOnly && appPreferences.isEmbyConfigured
        if (!includePlex && !includeJellyfin && !includeEmby) return null
        val plexRows = if (includePlex) {
            val sections = mediaRepository.cachedLibrarySections()?.filter { it.type != "photo" }
            if (sections == null) {
                if (!includeJellyfin && !includeEmby) return null
                emptyList()
            } else {
                val allSectionItems = sections.mapNotNull { section ->
                    (mediaRepository.cachedSectionPreview(section.key, "addedAt:desc", HOME_SOURCE_PREVIEW_LIMIT) ?: mediaRepository.cachedSectionItems(section.key))?.let { section to it }
                }
                buildLocalRows(mediaRepository.cachedOnDeck().orEmpty(), allSectionItems, allSectionItems.flatMap { it.second }, HomeRowDefinition.SYSTEM_PLEX, cachedRecentEpisodes(mediaRepository, sections), cachedRanked(mediaRepository, sections, HomeRowDefinition.SYSTEM_PLEX))
            }
        } else emptyList()
        val extra = buildList {
            if (includeJellyfin) {
                val hiddenJellyfinSections = appPreferences.jellyfinHiddenSectionKeys
                val jellyfinSections = jellyfinRepository.cachedLibrarySections().orEmpty()
                    .filterNot { it.key in hiddenJellyfinSections }
                val jellyfinItems = jellyfinSections.mapNotNull { section -> (jellyfinRepository.cachedSectionPreview(section.key, "addedAt:desc", JELLYFIN_HOME_PREVIEW_LIMIT) ?: jellyfinRepository.cachedSectionItems(section.key))?.let { section to it } }
                addAll(buildLocalRows(jellyfinRepository.cachedOnDeck().orEmpty(), jellyfinItems, jellyfinItems.flatMap { it.second }, HomeRowDefinition.SYSTEM_JELLYFIN, cachedRecentEpisodes(jellyfinRepository, jellyfinSections), cachedRanked(jellyfinRepository, jellyfinSections, HomeRowDefinition.SYSTEM_JELLYFIN)))
            }
            if (includeEmby) {
                val hiddenEmbySections = appPreferences.embyHiddenSectionKeys
                val embySections = embyRepository.cachedLibrarySections().orEmpty()
                    .filterNot { it.key in hiddenEmbySections }
                val embyItems = embySections.mapNotNull { section -> (embyRepository.cachedSectionPreview(section.key, "addedAt:desc", EMBY_HOME_PREVIEW_LIMIT) ?: embyRepository.cachedSectionItems(section.key))?.let { section to it } }
                addAll(buildLocalRows(embyRepository.cachedOnDeck().orEmpty(), embyItems, embyItems.flatMap { it.second }, HomeRowDefinition.SYSTEM_EMBY, cachedRecentEpisodes(embyRepository, embySections), cachedRanked(embyRepository, embySections, HomeRowDefinition.SYSTEM_EMBY)))
            }
        }
        return if (extra.isEmpty()) plexRows else sortCombinedRows(plexRows + extra)
    }

    /** False when the library list could not be loaded; [onFailure] decides what Home shows. */
    private suspend fun loadLibrary(onFailure: (HomeUiState) -> Unit): Boolean {
        if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary

        val sections = loadCoordinator.librarySections("plex", BrowseLoadPriority.HOME) {
            mediaRepository.getLibrarySections()
        }.getOrElse { error ->
            onFailure(HomeUiState.Error(error.message ?: context.getString(R.string.error_generic)))
            return false
        }.filter { it.type != "photo" }

        loadProviderRows(mediaRepository, sections, HomeRowDefinition.SYSTEM_PLEX, HOME_SOURCE_PREVIEW_LIMIT, HOME_RELEASE_PREVIEW_LIMIT)
        return true
    }

    private suspend fun appendJellyfinRows() { loadJellyfinRows() }

    private suspend fun loadJellyfinLibrary() {
        if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary
        loadJellyfinRows()
    }

    private suspend fun appendEmbyRows() { loadEmbyRows() }

    private suspend fun loadEmbyLibrary() {
        if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.LoadingLibrary
        loadEmbyRows()
    }

    /**
     * Source responses can arrive while the user is still moving between cached Home rows.
     * Their row merge and snapshot publication run on Main; hold only background publications
     * until the D-pad/scroll is quiet so they do not compete with an active LazyColumn glide.
     * An empty/cold Home must still display its first usable response immediately.
     */
    private suspend fun awaitBackgroundHomePublishWindow(explicitReload: Boolean = false) {
        if ((_uiState.value as? HomeUiState.Loaded)?.rowKeys?.isNotEmpty() != true) return
        // Explicit reload is user-visible demand, not speculative publication.
        if (explicitReload || explicitHomeReloadGeneration == loadGeneration) return
        com.ambient.tv.data.browse.BrowseWorkBudget.awaitQuietWindow(
            quietMs = 160L, maxWaitMs = 1_000L,
        )
    }

    /** Each response updates its rows immediately; slow recommendations never hold back titles. */
    private suspend fun loadProviderRows(
        repository: MediaRepository,
        sections: List<LibrarySection>,
        system: String,
        previewLimit: Int,
        releaseLimit: Int,
    ): List<ContentRowData> = coroutineScope {
        var onDeck = emptyList<MediaItem>()
        val previews = mutableMapOf<String, List<MediaItem>>()
        val releases = mutableMapOf<String, List<MediaItem>>()
        var episodes = emptyList<MediaItem>()
        var ranked = RankedData()
        // Partial API failures (server reachable, one request failing) would otherwise just drop
        // a row. A complete failure is left to the connection notice.
        val requested = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        val firstFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        fun Result<List<MediaItem>>.counted(fallback: List<MediaItem> = emptyList()): List<MediaItem> {
            requested.incrementAndGet()
            return getOrElse { error ->
                // A connection switch mid-load (local/remote address) or a cancelled call is no
                // server failure: the reload after the switch fetches these rows again.
                if (!homeFailureIsTransient(error)) { failed.incrementAndGet(); firstFailure.compareAndSet(null, error) }
                fallback
            }
        }
        fun sectionItems() = sections.mapNotNull { section -> previews[section.key]?.let { section to it } }
        fun rows() = buildLocalRows(onDeck, sectionItems(), sections.flatMap { releases[it.key].orEmpty() }, system, episodes, ranked)
        fun publishPartial() {
            val incoming = rows()
            if (incoming.isEmpty()) return
            // Keep cached/visible rows whose requests are still pending during a refresh.
            val current = retainedHomeRows()
            publishRows(sortCombinedRows(mergePartialHomeRows(
                current = current,
                incoming = incoming,
                system = system,
                previewsComplete = previews.size == sections.size,
                releasesComplete = releases.size == sections.size,
            )))
        }
        // Conflate bursts of independent server replies. First results appear immediately,
        // while later replies share publications instead of rebuilding every row each time.
        // Producer and publisher stay on Main, so the row maps remain single-threaded.
        val partialPublisher = HomePartialPublishQueue(this, awaitPublishWindow = { awaitBackgroundHomePublishWindow() }) {
            publishPartial()
        }
        coroutineScope {
            if (hasEnabledRow(system, "continue") || (allContinueRow() != null && system in appPreferences.allContinueSystems)) launch {
                val result = loadCoordinator.request(system, "home:ondeck", BrowseLoadPriority.HOME) {
                    repository.getOnDeck()
                }
                onDeck = result.counted(repository.cachedOnDeck().orEmpty())
                // Feeds the cross-system row; a failed answer keeps the last list of that server.
                if (result.isSuccess) continueBySystem[system] = onDeck
                // A successful answer is the server's truth; Watch Next follows it (videos only).
                if (result.isSuccess && launcherPublisher.channelPublishingEnabled) homeMediaSystem(system)?.let { mediaSystem ->
                    launcherPublisher.syncWatchNextFromServer(mediaSystem,
                        onDeck.filter { it.type == "movie" || it.type == "episode" }
                            .map { it.toLauncherTitle(com.ambient.tv.ui.common.MediaTileStyle.CONTINUE) })
                }
                partialPublisher.request()
            }
            if (listOf("recent", "collections", "libraries").any { hasEnabledRow(system, it) }) {
                sections.forEach { section -> launch {
                    previews[section.key] = limitedHomeFetch(system, "home:preview:${section.key}:addedAt:$previewLimit") {
                        repository.getSectionPreview(section.key, "addedAt:desc", previewLimit).counted(repository.cachedSectionPreview(section.key, "addedAt:desc", previewLimit).orEmpty())
                    }
                    partialPublisher.request()
                } }
            }
            if (hasEnabledRow(system, "recent")) {
                sections.forEach { section -> launch {
                    releases[section.key] = limitedHomeFetch(system, "home:preview:${section.key}:release:$releaseLimit") {
                        repository.getSectionPreview(section.key, "originallyAvailableAt:desc", releaseLimit).counted(repository.cachedSectionPreview(section.key, "originallyAvailableAt:desc", releaseLimit).orEmpty())
                    }
                    partialPublisher.request()
                } }
            }
            launch {
                episodes = loadRecentEpisodes(repository, sections, system)
                partialPublisher.request()
            }
            launch {
                ranked = loadRanked(repository, sections, system)
                partialPublisher.request()
            }
        }
        // The final complete snapshot follows; discard a pending partial update.
        partialPublisher.stop()
        if (failed.get() in 1 until requested.get()) {
            val reason = firstFailure.get()?.let { com.ambient.tv.notifications.failureReasonText(context, it) }
            com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                "home:rows:$system", if (reason != null) com.ambient.tv.R.string.notice_home_rows_failed_reason else com.ambient.tv.R.string.notice_home_rows_failed,
                systems = listOf(system), args = listOfNotNull(reason),
                phase = com.ambient.tv.notifications.NoticePhase.ERROR, kind = com.ambient.tv.notifications.NoticeKind.LIBRARY,
                interruptPlayback = false,
            ))
        }
        val released = sections.flatMap { releases[it.key].orEmpty() }
        val enrichment = when (system) {
            HomeRowDefinition.SYSTEM_JELLYFIN -> {
                scheduleJellyfinCollectionRows(onDeck, sectionItems(), released, episodes, ranked)
                jellyfinCollectionJob
            }
            HomeRowDefinition.SYSTEM_EMBY -> {
                scheduleEmbyCollectionRows(onDeck, sectionItems(), released, episodes, ranked)
                embyCollectionJob
            }
            else -> null
        }
        sections.take(2).forEach { metadataPrefetcher.section(it.key) }
        val fetchedRows = keepPendingCollectionRows(system, rows(), enrichment)
        val completed = if (failed.get() == 0) fetchedRows else {
            val oldRows = retainedHomeRows().filter { it.id.startsWith("$system.") }
            val ids = fetchedRows.mapTo(hashSetOf()) { it.id }
            fetchedRows + oldRows.filterNot { it.id in ids }
        }
        // The last authoritative response must not bypass the same navigation budget as
        // partial responses; otherwise its full snapshot causes exactly one late hitch.
        awaitBackgroundHomePublishWindow()
        val retained = retainedHomeRows().filterNot { it.id.startsWith("$system.") }
        publishRows(sortCombinedRows(completed + retained))
        completed
    }

    private suspend fun loadEmbyRows(): List<ContentRowData> {

        val sections = loadCoordinator.librarySections("emby", BrowseLoadPriority.HOME) {
            embyRepository.getLibrarySections()
        }.getOrElse { error ->

            if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.Error(error.message ?: context.getString(R.string.error_generic))
            return emptyList()
        }
            .filterNot { it.key in appPreferences.embyHiddenSectionKeys }
        return loadProviderRows(
            embyRepository, sections, HomeRowDefinition.SYSTEM_EMBY, EMBY_HOME_PREVIEW_LIMIT, EMBY_HOME_RELEASE_PREVIEW_LIMIT,
        )
    }

    private fun scheduleEmbyCollectionRows(
        onDeck: List<MediaItem>,
        sectionItems: List<Pair<com.ambient.tv.domain.model.LibrarySection, List<MediaItem>>>,
        released: List<MediaItem>,
        recentEpisodes: List<MediaItem>,
        ranked: RankedData,
    ) {
        if (configuredRow(HomeRowDefinition.SYSTEM_EMBY, "collections") == null ||
            sectionItems.isEmpty() || embyCollectionJob?.isActive == true
        ) return
        embyCollectionJob = viewModelScope.launch {
            embyRepository.enrichCollections(sectionItems.flatMap { it.second }).onSuccess { enriched ->
                val byId = enriched.associateBy(MediaItem::ratingKey)
                val enrichedSections = sectionItems.map { (section, items) ->
                    section to items.map { byId[it.ratingKey] ?: it }
                }
                val updated = buildLocalRows(onDeck, enrichedSections, released, HomeRowDefinition.SYSTEM_EMBY, recentEpisodes, ranked)
                if (_uiState.value !is HomeUiState.Loaded && !coldStartReveal.active) return@onSuccess
                val retained = retainedHomeRows().filterNot { it.id.startsWith("${HomeRowDefinition.SYSTEM_EMBY}.") }
                publishRows(sortCombinedRows(retained + updated))
            }
        }
    }

    private suspend fun loadJellyfinRows(): List<ContentRowData> {

        val sections = loadCoordinator.librarySections("jellyfin", BrowseLoadPriority.HOME) {
            jellyfinRepository.getLibrarySections()
        }.getOrElse { error ->

            if (_uiState.value !is HomeUiState.Loaded) _uiState.value = HomeUiState.Error(error.message ?: context.getString(R.string.error_generic))
            return emptyList()
        }
            .filterNot { it.key in appPreferences.jellyfinHiddenSectionKeys }
        return loadProviderRows(
            jellyfinRepository, sections, HomeRowDefinition.SYSTEM_JELLYFIN, JELLYFIN_HOME_PREVIEW_LIMIT, JELLYFIN_HOME_RELEASE_PREVIEW_LIMIT,
        )
    }

    private fun scheduleJellyfinCollectionRows(
        onDeck: List<MediaItem>,
        sectionItems: List<Pair<com.ambient.tv.domain.model.LibrarySection, List<MediaItem>>>,
        released: List<MediaItem>,
        recentEpisodes: List<MediaItem>,
        ranked: RankedData,
    ) {
        if (configuredRow(HomeRowDefinition.SYSTEM_JELLYFIN, "collections") == null ||
            sectionItems.isEmpty() || jellyfinCollectionJob?.isActive == true
        ) return
        jellyfinCollectionJob = viewModelScope.launch {
            jellyfinRepository.enrichCollections(sectionItems.flatMap { it.second }).onSuccess { enriched ->
                val byId = enriched.associateBy(MediaItem::ratingKey)
                val enrichedSections = sectionItems.map { (section, items) ->
                    section to items.map { byId[it.ratingKey] ?: it }
                }
                val updated = buildLocalRows(onDeck, enrichedSections, released, HomeRowDefinition.SYSTEM_JELLYFIN, recentEpisodes, ranked)
                if (_uiState.value !is HomeUiState.Loaded && !coldStartReveal.active) return@onSuccess
                val retained = retainedHomeRows().filterNot { it.id.startsWith("${HomeRowDefinition.SYSTEM_JELLYFIN}.") }
                publishRows(sortCombinedRows(retained + updated))
            }
        }
    }

    private fun sortCombinedRows(rows: List<ContentRowData>): List<ContentRowData> {
        // Provider landing pages use their own feed order; only Home follows the editor.
        if (systemOnly) return rows
        val order = appPreferences.homeRows.withIndex().associate { indexed ->
            "${indexed.value.system}.${indexed.value.contentKey}" to indexed.index
        }
        return rows.sortedBy { order[homeRowSource(it.id)] ?: Int.MAX_VALUE }
    }

    /** Newest episodes of every show library; only the "recent" widget's episode row needs them. */
    private suspend fun loadRecentEpisodes(
        repository: MediaRepository,
        sections: List<com.ambient.tv.domain.model.LibrarySection>,
        system: String,
    ): List<MediaItem> {
        if (configuredRow(system, "recent") == null) return emptyList()
        return coroutineScope {
            sections.filter { it.type in EPISODE_SECTION_TYPES }.map { section ->
                async {
                    limitedHomeFetch(system, "home:episodes:${section.key}:$HOME_EPISODE_PREVIEW_LIMIT") {
                        repository.getRecentEpisodes(section.key, HOME_EPISODE_PREVIEW_LIMIT).getOrElse { repository.cachedRecentEpisodes(section.key, HOME_EPISODE_PREVIEW_LIMIT).orEmpty() }
                    }
                }
            }.awaitAll().flatten()
        }
    }

    private fun cachedRecentEpisodes(
        repository: MediaRepository,
        sections: List<com.ambient.tv.domain.model.LibrarySection>,
    ): List<MediaItem> = sections.filter { it.type in EPISODE_SECTION_TYPES }
        .flatMap { repository.cachedRecentEpisodes(it.key, HOME_EPISODE_PREVIEW_LIMIT).orEmpty() }

    /** "Top in genre" rows of [system]: one per genre the Home editor lists for it. */
    private fun genreRows(system: String): List<HomeRowDefinition> =
        appPreferences.homeRows.filter { it.system == system && it.genre != null }
            .distinctBy { it.contentKey.lowercase() }
            .mapNotNull { configuredRow(system, it.contentKey) }

    private fun wantedRecommendations(system: String): List<LibraryRecommendation> = buildList {
        // "Because you watched" starts from what was watched last.
        if (hasEnabledRow(system, HomeRowDefinition.CONTENT_WATCHED) || hasEnabledRow(system, HomeRowDefinition.CONTENT_BECAUSE_WATCHED)) {
            add(LibraryRecommendation.RecentlyWatched)
        }
        if (hasEnabledRow(system, HomeRowDefinition.CONTENT_TOP_UNWATCHED)) add(LibraryRecommendation.TopUnwatched)
        genreRows(system).forEach { row -> row.genre?.let { add(LibraryRecommendation.TopGenre(it)) } }
    }

    private fun wantsHubs(system: String) =
        system == HomeRowDefinition.SYSTEM_PLEX && hasEnabledRow(system, HomeRowDefinition.CONTENT_HUBS)

    /** One list per recommendation across all libraries of a system. */
    private fun rankAcrossLibraries(recommendation: LibraryRecommendation, items: List<MediaItem>): List<MediaItem> = when (recommendation) {
        LibraryRecommendation.RecentlyWatched -> items.sortedByDescending { it.lastViewedAt ?: 0L }
            // One tile per series, as in "recently added episodes".
            .distinctBy { it.grandparentRatingKey ?: it.canonicalContentKey }
        // A title that was started belongs to "continue watching", not to the picks.
        LibraryRecommendation.TopUnwatched -> items
            .filter { !it.isWatched && (it.viewedLeafCount ?: 0) == 0 && (it.viewOffsetMs ?: 0L) == 0L }
            .sortedByDescending { it.recommendationScore }
            .distinctBy { it.canonicalContentKey }
        is LibraryRecommendation.TopGenre -> items.sortedByDescending { it.recommendationScore }
            .distinctBy { it.canonicalContentKey }
    }

    /** Titles to look up similar ones for: the series of an episode, otherwise the title itself. */
    private fun becauseSeeds(watched: List<MediaItem>): List<Pair<String, String>> =
        watched.map { (it.grandparentRatingKey ?: it.ratingKey) to it.posterTitle }
            .distinctBy { it.first }
            .take(BECAUSE_SEED_LIMIT)

    private suspend fun loadRanked(repository: MediaRepository, sections: List<LibrarySection>, system: String): RankedData = coroutineScope {
        val libraries = sections.filter { it.type in VIDEO_SECTION_TYPES }
        val lists = wantedRecommendations(system).map { recommendation ->
            async {
                val items = libraries.map { section ->
                    async {
                        limitedHomeFetch(system, "home:rank:${section.key}:$recommendation:$HOME_RANKED_LIMIT") {
                            repository.getRecommendation(section.key, recommendation, HOME_RANKED_LIMIT).getOrElse { repository.cachedRecommendation(section.key, recommendation, HOME_RANKED_LIMIT).orEmpty() }
                        }
                    }
                }.awaitAll().flatten()
                recommendation to rankAcrossLibraries(recommendation, items)
            }
        }
        val hubs = if (wantsHubs(system)) libraries.map { section ->
            async {
                limitedHomeFetch(system, "home:hubs:${section.key}:$HOME_ROW_LIMIT") {
                    repository.getHubs(section.key, HOME_ROW_LIMIT).getOrElse { repository.cachedHubs(section.key, HOME_ROW_LIMIT).orEmpty() }.take(HUB_ROWS_PER_LIBRARY).map { section.key to it }
                }
            }
        } else emptyList()
        val ranked = lists.awaitAll().toMap()
        val similar = if (hasEnabledRow(system, HomeRowDefinition.CONTENT_BECAUSE_WATCHED)) {
            becauseSeeds(ranked[LibraryRecommendation.RecentlyWatched].orEmpty()).map { (key, _) ->
                async {
                    limitedHomeFetch(system, "home:similar:$key") { key to repository.getSimilar(key).getOrElse { repository.cachedSimilar(key).orEmpty() } }
                }
            }.awaitAll().toMap()
        } else emptyMap()
        RankedData(ranked, similar, hubs.awaitAll().flatten())
    }

    private fun cachedRanked(repository: MediaRepository, sections: List<LibrarySection>, system: String): RankedData {
        val libraries = sections.filter { it.type in VIDEO_SECTION_TYPES }
        val ranked = wantedRecommendations(system).associateWith { recommendation ->
            rankAcrossLibraries(recommendation, libraries.flatMap { repository.cachedRecommendation(it.key, recommendation, HOME_RANKED_LIMIT).orEmpty() })
        }
        val similar = becauseSeeds(ranked[LibraryRecommendation.RecentlyWatched].orEmpty())
            .mapNotNull { (key, _) -> repository.cachedSimilar(key)?.let { key to it } }.toMap()
        val hubs = if (wantsHubs(system)) libraries.flatMap { section ->
            repository.cachedHubs(section.key, HOME_ROW_LIMIT).orEmpty().take(HUB_ROWS_PER_LIBRARY).map { section.key to it }
        } else emptyList()
        return RankedData(ranked, similar, hubs)
    }

    private fun rankedRows(system: String, ranked: RankedData): List<ContentRowData> = buildList {
        fun row(definition: HomeRowDefinition, title: String, items: List<MediaItem>, id: String = "$system.${definition.contentKey}") {
            if (items.isNotEmpty()) add(ContentRowData(title, items.take(HOME_ROW_LIMIT), definition.tileStyle(), id, showDescription = false))
        }
        configuredRow(system, HomeRowDefinition.CONTENT_TOP_UNWATCHED)?.let { definition ->
            row(definition, definition.title.ifBlank { context.getString(R.string.home_top_unwatched) }, ranked.lists[LibraryRecommendation.TopUnwatched].orEmpty())
        }
        genreRows(system).forEach { definition ->
            val genre = definition.genre ?: return@forEach
            row(definition, definition.title.ifBlank { context.getString(R.string.home_top_genre, genre) }, ranked.lists[LibraryRecommendation.TopGenre(genre)].orEmpty())
        }
        val watched = ranked.lists[LibraryRecommendation.RecentlyWatched].orEmpty()
        configuredRow(system, HomeRowDefinition.CONTENT_BECAUSE_WATCHED)?.let { definition ->
            // The most recently watched title the server knows something similar and unseen for.
            becauseSeeds(watched).firstNotNullOfOrNull { (key, title) ->
                ranked.similar[key]?.filterNot { it.isWatched }?.takeIf { it.isNotEmpty() }?.let { title to it }
            }?.let { (title, items) ->
                row(definition, definition.title.ifBlank { context.getString(R.string.home_because_watched, title) }, items)
            }
        }
        configuredRow(system, HomeRowDefinition.CONTENT_WATCHED)?.let { definition ->
            row(definition, definition.title.ifBlank { context.getString(R.string.home_recently_watched) }, watched)
        }
        configuredRow(system, HomeRowDefinition.CONTENT_HUBS)?.let { definition ->
            ranked.hubs.distinctBy { (sectionKey, hub) -> "$sectionKey.${hub.id}" }.take(MAX_HUB_ROWS).forEach { (sectionKey, hub) ->
                row(definition, hub.title, hub.items, "$system.hub.$sectionKey.${hub.id}")
            }
        }
    }

    private fun buildLocalRows(
        onDeck: List<MediaItem>,
        sectionItems: List<Pair<com.ambient.tv.domain.model.LibrarySection, List<MediaItem>>>,
        releasedSource: List<MediaItem>,
        system: String,
        recentEpisodeSource: List<MediaItem> = emptyList(),
        ranked: RankedData = RankedData(),
    ): List<ContentRowData> {
        val rows = mutableListOf<ContentRowData>()
        val allItems = sectionItems.flatMap { it.second }
            .distinctBy { it.canonicalContentKey }

        val continueRow = configuredRow(system, "continue")
        if (continueRow != null && onDeck.isNotEmpty()) {
            rows += ContentRowData(
                continueRow.title.ifBlank { context.getString(R.string.home_continue_watching) },
                onDeck.distinctBy { it.canonicalContentKey },
                continueRow.tileStyle(default = MediaTileStyle.CONTINUE),
                "$system.continue",
                showDescription = false,
            )
        }

        val recentRow = configuredRow(system, "recent")
        if (recentRow != null) {
            // Like Plex, "recently added" is one row of movies and one of single episodes.
            fun recentTitle(default: Int, kind: Int) = recentRow.title.takeIf { it.isNotBlank() }
                ?.let { "$it · ${context.getString(kind)}" } ?: context.getString(default)
            val recentMovies = allItems.filter { it.type == "movie" && it.addedAt != null }
                .sortedByDescending { it.addedAt }
                .take(HOME_ROW_LIMIT)
            if (recentMovies.isNotEmpty()) {
                rows += ContentRowData(recentTitle(R.string.home_recently_added_movies, R.string.search_movies), recentMovies, recentRow.tileStyle(), "$system.recentlyAddedMovies", showDescription = false)
            }

            // A freshly added season would otherwise fill the whole row with a single series.
            val recentEpisodes = recentEpisodeSource.filter { it.type == "episode" && it.addedAt != null }
                .sortedWith(compareByDescending<MediaItem> { it.addedAt }.thenByDescending { it.parentIndex ?: -1 }.thenByDescending { it.index ?: -1 })
                .distinctBy { it.grandparentRatingKey ?: it.grandparentTitle ?: it.ratingKey }
                .take(HOME_ROW_LIMIT)
            if (recentEpisodes.isNotEmpty()) {
                rows += ContentRowData(recentTitle(R.string.home_recently_added_episodes, R.string.search_episodes), recentEpisodes, recentRow.tileStyle(), "$system.recentlyAddedEpisodes", showDescription = false)
            }

            val recentlyReleased = releasedSource.distinctBy { it.canonicalContentKey }
                .filter { !it.originallyAvailableAt.isNullOrBlank() }
                .sortedByDescending { it.originallyAvailableAt }
                .take(HOME_ROW_LIMIT)
            if (recentlyReleased.isNotEmpty()) {
                rows += ContentRowData(context.getString(R.string.home_recently_released), recentlyReleased, recentRow.tileStyle(), "$system.recentlyReleased", showDescription = false)
            }
        }

        rows += rankedRows(system, ranked)

        val collectionRow = configuredRow(system, "collections")
        if (collectionRow != null) {
            val collections = allItems.flatMap { item -> item.collections.map { it to item } }
                .groupBy({ it.first.id ?: it.first.name.lowercase() }, { it.second })
                .mapValues { (_, items) -> items.distinctBy { it.canonicalContentKey } }
                .filterValues { it.size >= 2 }
                .entries
                .sortedByDescending { it.value.size }
                .take(MAX_COLLECTION_ROWS)
            collections.forEach { (key, items) ->
                val name = items.firstNotNullOfOrNull { item ->
                    item.collections.firstOrNull { (it.id ?: it.name.lowercase()) == key }?.name
                } ?: return@forEach
                rows += ContentRowData(
                    name,
                    items.take(HOME_ROW_LIMIT),
                    collectionRow.tileStyle(),
                    "$system.collection.$key",
                    showDescription = false,
                )
            }
        }

        val libraryRow = configuredRow(system, "libraries")
        if (libraryRow != null) {
            sectionItems.filter { it.second.isNotEmpty() }.forEach { (section, items) ->
                rows += ContentRowData(
                    section.title,
                    items.take(HOME_ROW_LIMIT),
                    libraryRow.tileStyle(),
                    "$system.library.${section.key}",
                    showDescription = false,
                )
            }
        }

        val order = appPreferences.homeRows.withIndex().associate { indexed ->
            "${indexed.value.system}.${indexed.value.contentKey}" to indexed.index
        }
        return if (systemOnly) rows else rows.sortedBy { order[homeRowSource(it.id)] ?: Int.MAX_VALUE }
    }

    /** Channel previews use saved metadata; only the central playback entry verifies a stream. */
    private fun startTvPreview(explicitReload: Boolean = false) {
        val generation = ++tvPreviewGeneration
        tvPreviewJob?.cancel()
        tvPreviewComplete = false
        tvPreviewJob = viewModelScope.launch {
            try {
                val preview = loadLiveTvPreview(explicitReload)
                awaitBackgroundHomePublishWindow(explicitReload)
                if (generation == tvPreviewGeneration) tvPreview = preview
            } finally {
                if (generation == tvPreviewGeneration) {
                    tvPreviewComplete = true
                    val current = _uiState.value as? HomeUiState.Loaded
                    if (current != null || coldStartReveal.active) publishRows(retainedHomeRows())
                    else if (tvPreview.live.isNotEmpty() || tvPreview.recent.isNotEmpty() ||
                        (!appPreferences.isConfigured && !appPreferences.isJellyfinConfigured && !appPreferences.isEmbyConfigured))
                        publishRows(emptyList())
                }
            }
        }
    }

    private suspend fun loadLiveTvPreview(explicitReload: Boolean): HomeTvPreview = kotlinx.coroutines.coroutineScope {
        val repositories = liveTvRegistry.configured().filter {
            hasEnabledRow(it.source.system, "live") || hasEnabledRow(it.source.system, "recent_channels")
        }
        val previews = repositories.map { repo -> async {
            val previous = HomeTvPreview(
                tvPreview.live.filter { it.channel.sourceId == repo.source.id }.map { it.copy(event = it.event?.takeIf { event -> event.isLive(System.currentTimeMillis() / 1000L) }) },
                tvPreview.recent.filter { it.channel.sourceId == repo.source.id }.map { it.copy(event = it.event?.takeIf { event -> event.isLive(System.currentTimeMillis() / 1000L) }) },
            )
            suspendResult {
                val historyScope = if (repo.source.system == "tvheadend") appPreferences.tvheadendHistoryScope else repo.source.id
                val recent = appPreferences.recentTvChannelIds(historyScope)
                val showLive = hasEnabledRow(repo.source.system, "live")
                val showRecent = hasEnabledRow(repo.source.system, "recent_channels")
                val headers = repo.authHeaders()
                val sharedBrowse = liveTvRegistry.browseState(repo)
                val currentTime = System.currentTimeMillis() / 1000L
                val cachedEvents = sharedBrowse.dashboard?.events.orEmpty().asSequence()
                    .filter { it.isLive(currentTime) }.associateBy { it.channelUuid }
                val previousEvents = (tvPreview.live + tvPreview.recent)
                    .filter { it.channel.sourceId == repo.source.id && it.event?.isLive(currentTime) == true }
                    .associate { it.channel.uuid to it.event }
                fun item(channel: TvhChannel) = HomeLiveTvItem(channel,
                    previousEvents[channel.uuid] ?: cachedEvents[channel.uuid], headers, repo.source.name)
                fun preview(channels: List<TvhChannel>) = HomeTvPreview(
                    if (showLive) channels.take(HOME_LIVE_TV_LIMIT).map(::item) else emptyList(),
                    if (showRecent) recent.mapNotNull { id -> channels.firstOrNull { it.uuid == id }?.let(::item) } else emptyList())
                suspend fun publish(preview: HomeTvPreview) {
                    // Like media-provider rows, avoid changing the cyclic row order while
                    // the user is actively moving through the Home viewport.
                    awaitBackgroundHomePublishWindow(explicitReload)
                    if (liveTvRegistry.displayCacheIdentity(repo) == null) return
                    tvPreview = HomeTvPreview(
                        tvPreview.live.filterNot { it.channel.sourceId == repo.source.id } + preview.live,
                        tvPreview.recent.filterNot { it.channel.sourceId == repo.source.id } + preview.recent,
                    )
                    publishRows(retainedHomeRows())
                }
                val namespace = com.ambient.tv.livetv.liveTvDisplayNamespace(displaySnapshots, repo, liveTvRegistry)
                    ?: return@suspendResult HomeTvPreview()
                val cachedChannels = liveTvRegistry.browseState(repo).dashboard?.channels
                    ?: displaySnapshots.read<com.ambient.tv.livetv.LiveTvDashboard>(namespace, "dashboard")?.channels
                    ?: displaySnapshots.read<List<TvhChannel>>(namespace, "channels")
                if (liveTvRegistry.displayCacheIdentity(repo) == null) return@suspendResult HomeTvPreview()
                if (!cachedChannels.isNullOrEmpty()) {
                    savedTvSourceIds += repo.source.id
                    publish(preview(cachedChannels))
                }
                val channelResult = suspendResult {
                    val source = com.ambient.tv.livetv.liveTvHostSource(repo.source.id, repo.source.system)
                    val force = availability.browseUnconfirmed(source)
                    val started = availability.accessGeneration(source)
                    loadCoordinator.request(repo.source.id, "home:channels", BrowseLoadPriority.HOME) { repo.channels(force) }
                        .also {
                            if (force && !repo.servingCachedData && liveTvRegistry.displayCacheIdentity(repo) != null)
                                availability.confirmBrowseRead(source, started)
                        }
                }
                val channels = channelResult.getOrElse {
                    savedTvSourceIds += repo.source.id
                    cachedChannels ?: return@suspendResult previous
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (liveTvRegistry.displayCacheIdentity(repo) == null) return@suspendResult HomeTvPreview()
                val storedChannels = channelResult.isFailure || repo.servingCachedData
                if (storedChannels) savedTvSourceIds += repo.source.id else savedTvSourceIds -= repo.source.id
                if (!storedChannels) displaySnapshots.write("livetv:${repo.source.id}", namespace, "channels", channels)
                val preview = preview(channels)
                // Publish usable channel cards before waiting for EPG.
                publish(preview)
                if (storedChannels) return@suspendResult preview
                val nowResult = suspendResult {
                    loadCoordinator.request(repo.source.id, "home:now-events", BrowseLoadPriority.HOME) {
                        repo.nowEvents()
                    }
                }
                if (liveTvRegistry.displayCacheIdentity(repo) == null) return@suspendResult HomeTvPreview()
                if (nowResult.isFailure || repo.servingCachedData) return@suspendResult preview
                val freshEvents = nowResult.getOrThrow()
                sharedBrowse.rememberNowEvents(freshEvents)
                val events = freshEvents.associateBy { it.channelUuid }
                HomeTvPreview(preview.live.map { it.copy(event = events[it.channel.uuid]) },
                    preview.recent.map { it.copy(event = events[it.channel.uuid]) })
            }.getOrElse {
                if (liveTvRegistry.displayCacheIdentity(repo) != null) {
                    savedTvSourceIds += repo.source.id
                    previous
                } else HomeTvPreview()
            }
        } }.map { it.await() }
        HomeTvPreview(previews.flatMap { it.live }, previews.flatMap { it.recent })
    }

    private fun loadPhotoRow() {
        val generation = ++photoRowGeneration
        photoJob?.cancel()
        photoRowPending = false
        val definition = if (systemOnly) null else configuredRow(HomeRowDefinition.SYSTEM_PHOTOS, "recent")
        if (definition == null) { photoRow = null; return }
        photoRowPending = true
        photoJob = viewModelScope.launch {
            try {
            val photos = loadCoordinator.request("photos", "home:recent", BrowseLoadPriority.HOME) {
                photoRepository.recent()
            }
            if (generation != photoRowGeneration) return@launch
            photoRow = photos.takeIf { it.isNotEmpty() }?.let { entries ->
                ContentRowData(
                    title = definition.displayTitle(context),
                    items = entries.map { it.toHomeItem() },
                    style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                    id = PHOTO_ROW_ID,
                    showDescription = false,
                )
            }
            } finally {
                if (generation == photoRowGeneration) {
                    photoRowPending = false
                    val current = _uiState.value as? HomeUiState.Loaded
                    if (current != null && !_uiState.value.isFailurePage()) publishRows(current.retainedRows)
                }
            }
        }
    }

    /** Preserve SmartTube's actual source group so Player Next stays in the selected Home feed. */
    fun youtubePlaybackToken(rowId: String, videoId: String): Long? {
        val key = rowId.takeIf { it.startsWith("youtube.") }?.removePrefix("youtube.") ?: return null
        val original = youtubeSourceRows[key]?.takeIf { source -> source.items.any { it.videoId == videoId } } ?: return null
        val source = (_uiState.value as? HomeUiState.Loaded)?.rows?.firstOrNull { it.id == rowId } ?: return null
        val scope = "feed:$key"
        return youtubePlaybackContext.start(scope, original, videoId)?.also { token ->
            playbackOrigin = HomePlaybackOrigin(HomePlaybackProvider.YOUTUBE, homeFocusStateKey, scope, token, source)
            trailerPlaybackReturn.startItem(source, HOME_YOUTUBE_ITEM_PREFIX + videoId)
        }
    }

    /** TMDB Home cards play directly and keep manual Next/Previous inside their exact row. */
    fun trailerPlaybackToken(rowId: String, videoId: String): Long? {
        val source = (_uiState.value as? HomeUiState.Loaded)?.rows?.firstOrNull { it.id == rowId } ?: return null
        val queue = homeTrailerPlaybackRow(source, videoId) ?: return null
        val scope = "home-trailers:$homeFocusStateKey"
        return youtubePlaybackContext.start(scope, queue, videoId, isTrailer = true)?.also { token ->
            playbackOrigin = HomePlaybackOrigin(HomePlaybackProvider.TRAILERS, homeFocusStateKey, scope, token, source)
            trailerPlaybackReturn.start(source, videoId)
        }
    }

    /** SmartTube feeds are regular video rows on Home, not one large category action button. */
    private fun updateHomeYouTubeRow(generation: Int, definition: HomeRowDefinition, source: YouTubeRow?) {
        if (generation != youtubeRowsGeneration) return
        val key = definition.contentKey
        val id = "youtube.$key"
        youtubeRows = youtubeRows.filterNot { it.id == id }
        if (source == null || source.items.isEmpty()) {
            youtubeSourceRows.remove(key)
        } else {
            youtubeSourceRows[key] = source
            youtubeRows = youtubeRows + ContentRowData(
                title = definition.displayTitle(context),
                items = source.items.map { it.asHomeMediaItem() },
                // YouTube artwork is 16:9. The editor's old 'poster' default must not crop it.
                style = MediaTileStyle.LANDSCAPE,
                id = id,
                showDescription = false,
            )
        }
        if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
    }

    /**
     * [mode] OPEN shows the newest cached feeds and then keeps them still; BACKGROUND loads never
     * change visible YouTube tiles and only update the cache; EXPLICIT applies fresh rows at once.
     */
    private fun loadYouTubeRows(
        youtubeMode: HomeYouTubeLoadMode = HomeYouTubeLoadMode.BACKGROUND,
        adoptFreshOrder: Boolean = false,
    ) {
        val generation = ++youtubeRowsGeneration
        youtubeJob?.cancel()
        youtubeRowsPending = false
        val definitions = if (systemOnly || !appPreferences.youtubeEnabled ||
            !smartTubeEngine.available) emptyList() else appPreferences.homeRows
            .filter { it.enabled && it.system == HomeRowDefinition.SYSTEM_YOUTUBE }
            .distinctBy { it.contentKey }

        val enabledKeys = definitions.mapTo(hashSetOf()) { it.contentKey }
        youtubeRows = youtubeRows.filter { it.id.removePrefix("youtube.") in enabledKeys }
        youtubeSourceRows.keys.retainAll(enabledKeys)
        if (definitions.isEmpty()) {
            youtubeRows = emptyList()
            youtubeSourceRows.clear()
            return
        }

        // Start local preparation before displaying cached SmartTube cards.
        smartTubeEngine.requestPlaybackWarmup()
        youtubeRowsPending = true
        youtubeJob = viewModelScope.launch {
            try {
                // The same account-scoped cache as the SmartTube screen: no duplicate model.
                if (suspendResult { youtubeContentCache.restore() }.isFailure) return@launch
                if (generation != youtubeRowsGeneration) return@launch
                val restoredRevision = youtubeContentCache.revision()
                if (youtubeCacheRevision != null && youtubeCacheRevision != restoredRevision) {
                    // Switching SmartTube accounts/languages must never retain the old user's
                    // cached channel and video tiles on Home.
                    youtubeRows = emptyList()
                    youtubeSourceRows.clear()
                    if (!_uiState.value.isFailurePage()) {
                        publishRows(retainedHomeRows())
                    }
                }
                // A new account or language takes its fresh rows immediately.
                val mode = if (youtubeCacheRevision != null && youtubeCacheRevision != restoredRevision)
                    HomeYouTubeLoadMode.EXPLICIT else youtubeMode
                youtubeCacheRevision = restoredRevision
                youtubeHomePins.startLoad(mode)
                // Publish this account's cached Home feeds before service discovery/network
                // checks. Otherwise another provider fills Home while these rows remain missing.
                // Rows pinned for this visit stay exactly as they are during background loads.
                definitions.forEach { definition ->
                    val key = definition.contentKey
                    // Keep the current Home row until an explicit refresh has a complete result.
                    if (key == "home" && mode == HomeYouTubeLoadMode.EXPLICIT && key in youtubeSourceRows) return@forEach
                    if (!youtubeHomePins.mayShowCached(key, mode, key in youtubeSourceRows)) return@forEach
                    // Without this, background loads only reconciled into the old order: videos
                    // that YouTube kept recommending stayed in front for the whole app session.
                    if (adoptFreshOrder && mode == HomeYouTubeLoadMode.OPEN) youtubeContentCache.adoptFreshOrder("feed:$key")
                    homeYouTubeSourceRow(youtubeContentCache.get("feed:$key").orEmpty(), HOME_ROW_LIMIT)
                        ?.let {
                            updateHomeYouTubeRow(generation, definition, it)
                            youtubeHomePins.cachedShown(key, mode)
                        }
                }
                val supportedResult = suspendResult {
                    loadCoordinator.request("youtube", "supported-feeds", BrowseLoadPriority.HOME) {
                        smartTubeEngine.supportedFeedKeys()
                    }
                }
                // If the probe failed (rather than reporting an explicit signed-out state),
                // retain the cached feeds and retry later; do not erase them as "unsupported".
                val supported = supportedResult.getOrElse { definitions.mapTo(hashSetOf()) { it.contentKey } }
                if (generation != youtubeRowsGeneration) return@launch
                val available = definitions.filter { it.contentKey in supported }
                // A configured personalized feed disappearing after the auth probe must not
                // silently look like an empty Home. Don't report unsupported public tabs.
                if (supportedResult.isSuccess &&
                    definitions.any { smartTubeFeedNeedsAccount(it.contentKey) } &&
                    available.none { smartTubeFeedNeedsAccount(it.contentKey) } &&
                    smartTubeEngine.hasSavedAccounts() &&
                    !suspendResult { smartTubeEngine.isSignedIn() }.getOrDefault(true)
                ) smartTubeEngine.reportAccountAttention()
                val supportedKeys = available.mapTo(hashSetOf()) { it.contentKey }
                youtubeRows = youtubeRows.filter { it.id.removePrefix("youtube.") in supportedKeys }
                youtubeSourceRows.keys.retainAll(supportedKeys)
                val revision = youtubeContentCache.revision()
                // Two feeds at a time; never fetch every Home feed or every item eagerly.
                val permits = Semaphore(2)
                coroutineScope {
                    available.map { definition -> async {
                        permits.withPermit {
                            val cacheKey = "feed:${definition.contentKey}"
                            var partialRows = emptyList<YouTubeRow>()
                            // The YouTube screen opens on these rows: fill its top rows now, so
                            // they do not appear short there and grow a moment later.
                            val topRows = com.ambient.tv.youtube.YouTubeTopRowPrefill { rowId -> smartTubeEngine.continueRow(cacheKey, rowId) }
                            var result = suspendResult {
                                loadCoordinator.request("youtube", "home-feed:${definition.contentKey}:$revision", BrowseLoadPriority.HOME) {
                                topRows.filled(smartTubeEngine.feed(definition.contentKey) { partial ->
                                    partialRows = partial
                                    // Reactive SmartTube can take a while to finish: publish the
                                    // first usable group if Home did not have that feed cached.
                                    withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                        if (generation == youtubeRowsGeneration &&
                                            definition.contentKey !in youtubeSourceRows
                                        ) homeYouTubeSourceRow(partial, HOME_ROW_LIMIT)?.let {
                                            updateHomeYouTubeRow(generation, definition, it)
                                        }
                                    }
                                })
                                }
                            }
                            // An empty first Home response can be an upstream warmup artifact.
                            // One bounded second attempt avoids diagnosing that as a bad login.
                            if (generation == youtubeRowsGeneration &&
                                definition.contentKey == "home" && result.getOrNull()?.isEmpty() == true) {
                                kotlinx.coroutines.delay(600L)
                                result = suspendResult {
                                    loadCoordinator.request("youtube", "home-feed:home:$revision:retry", BrowseLoadPriority.HOME) {
                                        topRows.filled(smartTubeEngine.feed("home"))
                                    }
                                }
                            }
                            val failure = result.exceptionOrNull()
                            if (generation == youtubeRowsGeneration && result.isSuccess &&
                                youtubeContentCache.revision() == revision) {
                                val rows = result.getOrThrow()
                                val hadCachedRows = youtubeContentCache.get(cacheKey).orEmpty()
                                    .any { it.items.isNotEmpty() }
                                if (rows.isEmpty() && smartTubeEmptyFeedNeedsAttention(
                                        definition.contentKey, signedIn = true, hadRows = hadCachedRows)) {
                                    // Keep cached tiles instead of treating a suspicious empty
                                    // personalized feed as a genuine deletion of all its entries.
                                    smartTubeEngine.reportAccountAttention()
                                    return@withPermit
                                }
                                if (definition.contentKey == "home" &&
                                    rows.any { it.items.isNotEmpty() }) smartTubeEngine.clearAccountAttention()
                                // The common SmartTube cache reconciles by ID, preserving
                                // the positions of focused tiles while fresh results arrive.
                                val visible = if (youtubeContentCache.revision() == revision)
                                    youtubeContentCache.replace(cacheKey, rows, revision,
                                        preferIncomingOrder = definition.contentKey == "home" && mode == HomeYouTubeLoadMode.EXPLICIT) else rows
                                // The YouTube screen opens on these tiles instead of loading the same feed again.
                                if (rows.any { it.items.isNotEmpty() }) com.ambient.tv.ui.youtube.YouTubeFreshThisRun.preloaded(cacheKey)
                                val selected = homeYouTubeSourceRow(visible, HOME_ROW_LIMIT)
                                // A successful empty feed removes expired Home tiles. A failed
                                // refresh keeps the previously shown cached source instead.
                                // Pinned tiles stay; the next opening of Home shows the new ones.
                                if (youtubeHomePins.mayApplyFresh(definition.contentKey, definition.contentKey in youtubeSourceRows)) {
                                    updateHomeYouTubeRow(generation, definition, selected)
                                } else {
                                    timber.log.Timber.tag("youtube-rows").d("Home %s refreshed in background; visible tiles stay until the next opening", cacheKey)
                                }
                            } else if (generation == youtubeRowsGeneration && failure is IncompleteYouTubeFeedException &&
                                partialRows.isNotEmpty() && youtubeContentCache.revision() == revision
                            ) {
                                // The rows that did arrive are fresh. Recommendations lead with them in
                                // YouTube's order (shown now on an explicit reload, otherwise at the
                                // next opening); rows that did not arrive stay behind them.
                                val home = definition.contentKey == "home"
                                timber.log.Timber.tag("youtube-rows").i(failure, "Home %s stopped early; keeping %d partial rows as display state", cacheKey, partialRows.size)
                                val stored = youtubeContentCache.persistPartial(cacheKey, partialRows, revision,
                                    preferIncomingOrder = home && mode == HomeYouTubeLoadMode.EXPLICIT,
                                    deferSourceOrder = home)
                                if (youtubeHomePins.mayApplyFresh(definition.contentKey, definition.contentKey in youtubeSourceRows)) {
                                    homeYouTubeSourceRow(stored, HOME_ROW_LIMIT)?.let { updateHomeYouTubeRow(generation, definition, it) }
                                }
                            }
                            if (generation == youtubeRowsGeneration && failure != null) {
                                if (smartTubeAuthRejected(failure)) smartTubeEngine.reportAccountAttention()
                            }
                        }
                    } }.awaitAll()
                }
            } finally {
                if (generation == youtubeRowsGeneration) {
                    youtubeRowsPending = false
                    if (!_uiState.value.isFailurePage()) {
                        publishRows(retainedHomeRows())
                    }
                }
            }
        }
    }

    /** Local favorites/recents do not depend on Radio Browser's public API. */
    private fun radioHomeRow(definition: HomeRowDefinition, stations: List<RadioStation>): ContentRowData? =
        stations.take(HOME_ROW_LIMIT).takeIf { it.isNotEmpty() }?.let { entries ->
            ContentRowData(
                title = definition.displayTitle(context),
                items = entries.map { it.toHomeItem() },
                style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                id = "radio.${definition.contentKey}",
                showDescription = false,
            )
        }

    /**
     * Telegram is account-private: never persist these rows in the shared Home snapshot cache.
     * Home passes its exact source row, including on touch where no tile has focus. The queue
     * is that row as shown; Home rows are not continued past their loaded posts.
     */
    fun telegramPlaybackToken(rowId: String, itemKey: String): Long? {
        val source = telegramRows.firstOrNull { it.id == rowId } ?: return null
        val scope = "home:$rowId"
        return telegramPlaybackContext.start(scope, source.items, itemKey, sourceRows = listOf(source))?.also { token ->
            playbackOrigin = HomePlaybackOrigin(HomePlaybackProvider.TELEGRAM, homeFocusStateKey, scope, token, source)
            trailerPlaybackReturn.startItem(source, itemKey)
        }
    }

    /** Monogram's YouTube link posts play through SmartTube: without it they are left out. */
    private fun smartTubeUsableForMonogram(): Boolean = appPreferences.youtubeEnabled && smartTubeEngine.available

    private fun loadTelegramRows() {
        // Like Radio/SmartTube: a cancelled older load must not clear the newer one's pending
        // state or publish its rows from its finally block.
        val generation = ++telegramRowsGeneration
        telegramJob?.cancel()
        telegramRowsPending = false
        if (systemOnly || !com.ambient.tv.modules.SystemModuleAvailability.monogramOffered || !appPreferences.telegramEnabled ||
            !telegramRepository.available) {
            telegramRows = emptyList()
            return
        }
        val definitions = appPreferences.homeRows.filter {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_TELEGRAM &&
                it.contentKey in HomeRowDefinition.TELEGRAM_ROW_KEYS &&
                // YouTube link posts need SmartTube to play.
                (it.contentKey != "youtube" || smartTubeUsableForMonogram())
        }
        if (definitions.isEmpty()) {
            telegramRows = emptyList()
            return
        }
        telegramRowsPending = true
        telegramJob = viewModelScope.launch {
            try {
                // Cached private account rows paint before any MTProto I/O. The live rows
                // replace them without changing row IDs or remembered focus.
                val cached = coroutineScope {
                    definitions.map { definition ->
                        async {
                            val items = if (definition.contentKey == "channels") {
                                telegramRepository.cachedChannels().map { it.toBrowseItem() }
                            } else {
                                com.ambient.tv.ui.telegram.telegramRows(
                                    definition.contentKey,
                                    telegramRepository.cachedBrowse(definition.contentKey),
                                    includeYouTubeLinks = smartTubeUsableForMonogram(),
                                ).flatMap { it.items }.distinctBy(MediaItem::ratingKey)
                            }
                            if (items.isEmpty()) null else ContentRowData(
                                id = "telegram.${definition.contentKey}",
                                title = definition.displayTitle(context),
                                style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                                items = items,
                            )
                        }
                    }.awaitAll().filterNotNull()
                }
                if (generation != telegramRowsGeneration) return@launch
                if (cached.isNotEmpty() && telegramRepository.available) {
                    telegramRows = cached
                    if (!_uiState.value.isFailurePage())
                        publishRows(retainedHomeRows())
                }
                // Each live row replaces its cached one as soon as it arrives: a slow
                // category no longer holds back the others.
                val previous = telegramRows.associateBy(ContentRowData::id)
                val live = HashMap<String, ContentRowData?>()
                var floodSeconds = 0
                fun publishLive() {
                    if (generation != telegramRowsGeneration) return
                    telegramRows = definitions.mapNotNull { definition ->
                        val id = "telegram.${definition.contentKey}"
                        if (id in live) live[id] else previous[id]
                    }
                    if (!_uiState.value.isFailurePage())
                        publishRows(retainedHomeRows())
                }
                coroutineScope {
                    definitions.map { definition ->
                        async {
                            val items = loadCoordinator.request("telegram", "home:${definition.contentKey}:${telegramRepository.catalogRevision.value}", BrowseLoadPriority.HOME) {
                            if (definition.contentKey == "channels") {
                                telegramRepository.channels().map { channel -> channel.toBrowseItem() }
                            } else {
                                val entries = telegramRepository.browse(definition.contentKey, HOME_ROW_LIMIT) {
                                    floodSeconds = maxOf(floodSeconds, it)
                                }
                                com.ambient.tv.ui.telegram.telegramRows(definition.contentKey, entries,
                                    includeYouTubeLinks = smartTubeUsableForMonogram())
                                    .flatMap { it.items }.distinctBy(MediaItem::ratingKey)
                            }
                            }
                            live["telegram.${definition.contentKey}"] = if (items.isEmpty()) null else ContentRowData(
                                id = "telegram.${definition.contentKey}",
                                title = definition.displayTitle(context),
                                style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                                items = items,
                            )
                            publishLive()
                        }
                    }.awaitAll()
                }
                // The rows stay on their cached state: say why instead of failing silently.
                if (floodSeconds > 0 && generation == telegramRowsGeneration) com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                    key = "telegram-flood-wait", message = com.ambient.tv.R.string.monogram_notice_flood_wait,
                    phase = com.ambient.tv.notifications.NoticePhase.INFO, kind = com.ambient.tv.notifications.NoticeKind.LIBRARY,
                    args = listOf(floodSeconds.toString()),
                ))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Preserve previous authenticated rows for transient network failures.
            } finally {
                if (generation == telegramRowsGeneration) {
                    telegramRowsPending = false
                    if (!_uiState.value.isFailurePage())
                        publishRows(retainedHomeRows())
                }
            }
        }
    }

    /** Cached ROM metadata only: no automatic network wake or directory listing on Home. */
    private fun loadGameRows() {
        val revision = ++gameRowsGeneration
        gameRowsJob?.cancel()
        fun clearRows() {
            val changed = gameRows.isNotEmpty()
            gameRows = emptyList()
            if (changed && !_uiState.value.isFailurePage()) {
                publishRows(retainedHomeRows())
            }
        }
        if (systemOnly) {
            clearRows()
            return
        }
        val definitions = appPreferences.homeRows.filter {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_GAMES
        }
        if (definitions.isEmpty() || !gameLibrary.hasConfiguredFolders() || !com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable) {
            clearRows()
            return
        }
        gameRowsJob = viewModelScope.launch {
            val rows = try {
                com.ambient.tv.games.library.interruptibleCatalogRead {
                    definitions.distinctBy(HomeRowDefinition::contentKey).flatMap { definition ->
                        val games = gameLibrary.games(com.ambient.tv.games.library.GameLibraryQuery(
                            section = definition.contentKey, limit = HOME_ROW_LIMIT,
                        ))
                        gameHomeRows(context, listOf(definition), games, HOME_ROW_LIMIT)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                timber.log.Timber.w(error, "Game Home index unavailable")
                return@launch
            }
            if (revision != gameRowsGeneration) return@launch
            gameRows = rows
            if (rows.isNotEmpty()) gameMetadata.get().startCoverRecovery()
            if (!_uiState.value.isFailurePage())
                publishRows(retainedHomeRows())
        }
    }

    /** Low-priority catalog prefetch does not delay Home or trigger WOL. */
    private fun prefetchMoonlightCatalogs(force: Boolean) {
        if (!com.ambient.tv.moonlight.MoonlightFeature.configured(appPreferences)) return
        moonlightPrefetchJob?.cancel()
        moonlightPrefetchJob = viewModelScope.launch {
            kotlinx.coroutines.coroutineScope {
                appPreferences.moonlightHosts.forEach { host -> launch {
                    try {
                        if (moonlightStore.peerIdentity(host.id) != null && (force || !moonlightStore.isCatalogFresh(host.id) || !moonlightStore.isRecentlyOnline(host.id)))
                            moonlightCatalog.refresh(host, com.ambient.tv.data.browse.BrowseLoadPriority.HOME, forceCatalog = force)
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { /* Cached rows remain usable offline. */ }
                } }
            }
        }
    }

    /**
     * My Media's rows on Home and on its own overview, built like a media server's: continue
     * watching, recently added, the ranked rows, collections and one row per library. Local
     * database, so no connection or wake; the rows replace the previous "mymedia." ones.
     */
    private fun launchMyMediaRows() {
        myMediaRowsJob?.cancel()
        // On its own overview the page load (launchLoad) reads them; the collector reloads here.
        if (systemOnly && !myMediaOnly) return
        myMediaRowsJob = viewModelScope.launch { loadMyMediaRows() }
    }

    private suspend fun loadMyMediaRows(): List<ContentRowData> {
        val repository = myMedia.get()
        val wanted = myMediaOnly || appPreferences.homeRows.any { it.enabled && it.system == HomeRowDefinition.SYSTEM_MY_MEDIA }
        val sections = if (!wanted || !myMediaDatabase.exists()) emptyList()
            else repository.getLibrarySections().getOrNull().orEmpty().filterNot { it.key in appPreferences.myMediaHiddenSectionKeys }
        if (sections.isEmpty()) {
            val retained = retainedHomeRows()
            if (retained.any { it.id.startsWith("${HomeRowDefinition.SYSTEM_MY_MEDIA}.") })
                publishRows(retained.filterNot { it.id.startsWith("${HomeRowDefinition.SYSTEM_MY_MEDIA}.") })
            // Nothing else fills this page (its overview, or Home without any server): leave the loading state.
            else if (_uiState.value !is HomeUiState.Loaded && (myMediaOnly ||
                    (!appPreferences.isConfigured && !appPreferences.isJellyfinConfigured && !appPreferences.isEmbyConfigured)))
                publishRows(emptyList())
            return emptyList()
        }
        return loadProviderRows(repository, sections, HomeRowDefinition.SYSTEM_MY_MEDIA, MY_MEDIA_HOME_PREVIEW_LIMIT, MY_MEDIA_HOME_RELEASE_PREVIEW_LIMIT)
    }

    /** Saved Sunshine titles, never synchronous network discovery or WOL during Home paint. */
    private fun loadMoonlightRows() {
        val generation = ++moonlightRowsGeneration
        moonlightRowsJob?.cancel()
        val definitions = appPreferences.homeRows.filter {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_MOONLIGHT
        }
        if (systemOnly || definitions.isEmpty() ||
            !com.ambient.tv.moonlight.MoonlightFeature.configured(appPreferences)) {
            val changed = moonlightRows.isNotEmpty()
            moonlightRows = emptyList()
            if (changed && !_uiState.value.isFailurePage())
                publishRows(retainedHomeRows())
            return
        }
        moonlightRowsJob = viewModelScope.launch {
            val rows = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    moonlightHomeRows(context, definitions, appPreferences.moonlightHosts,
                        moonlightStore, HOME_ROW_LIMIT)
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (error: Exception) {
                timber.log.Timber.w(error, "Moonlight Home cache unavailable")
                return@launch
            }
            if (generation != moonlightRowsGeneration) return@launch
            moonlightRows = rows
            if (!_uiState.value.isFailurePage())
                publishRows(retainedHomeRows())
        }
    }

    /** RomM's Recent, Favorites and All from the catalog on this device, in the game cards. */
    private fun loadRommRows() {
        rommRowsJob?.cancel()
        val definitions = appPreferences.homeRows.filter {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_ROMM
        }
        if (systemOnly || definitions.isEmpty() || !appPreferences.isRommConfigured || !com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable) {
            val changed = rommRows.isNotEmpty()
            rommRows = emptyList()
            if (changed && !_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
            return
        }
        rommRowsJob = viewModelScope.launch {
            val titleStyle = gameLibrary.titleStyle()
            val rows = try {
                kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                    definitions.distinctBy(HomeRowDefinition::contentKey).flatMap { definition ->
                        val games = rommLibrary.games(section = definition.contentKey, titleStyle = titleStyle)
                        gameHomeRows(context, listOf(definition), games, HOME_ROW_LIMIT, HomeRowDefinition.SYSTEM_ROMM)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                timber.log.Timber.w(error, "RomM Home rows unavailable")
                return@launch
            }
            rommRows = rows
            if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
        }
    }

    private fun loadRadioRows(forceRefresh: Boolean = false) {
        val generation = ++radioRowsGeneration
        radioJob?.cancel()
        radioRowsPending = false
        if (systemOnly || !appPreferences.radioEnabled) {
            radioRows = emptyList()
            radioSourceRows.clear()
            return
        }
        val definitions = appPreferences.homeRows.filter { row ->
            row.enabled && row.system == HomeRowDefinition.SYSTEM_RADIO &&
                (row.contentKey in setOf("home", HomeRowDefinition.RADIO_POPULAR,
                    HomeRowDefinition.RADIO_FAVORITES, HomeRowDefinition.RADIO_RECENT) ||
                    row.contentKey.startsWith("${HomeRowDefinition.RADIO_GENRE}:") ||
                    row.contentKey.startsWith("${HomeRowDefinition.RADIO_COUNTRY}:") ||
                    row.contentKey.startsWith("${HomeRowDefinition.RADIO_LANGUAGE}:"))
        }.distinctBy { it.contentKey.lowercase() }
        val enabledIds = definitions.mapTo(hashSetOf()) { "radio.${it.contentKey}" }
        radioRows = radioRows.filter { it.id in enabledIds }
        radioSourceRows.keys.removeIf { it !in enabledIds }
        if (definitions.isEmpty()) {
            radioRows = emptyList()
            radioSourceRows.clear()
            return
        }

        radioRowsPending = true
        radioJob = viewModelScope.launch {
            try {
                val cached = suspendResult { homeRowSnapshots.read("radio", enabledIds) }.getOrDefault(emptyList())
                if (generation != radioRowsGeneration) return@launch
                val lastRows = (cached + radioRows).associateBy { it.id }
                radioRows = definitions.mapNotNull { definition ->
                    lastRows["radio.${definition.contentKey}"]?.copy(
                        title = definition.displayTitle(context),
                        style = definition.tileStyle(MediaTileStyle.LANDSCAPE),
                    )
                }
                // Put locally stored stations on screen immediately, without waiting for
                // the popular/genre/country/language network calls.
                definitions.filter { it.contentKey in setOf(HomeRowDefinition.RADIO_FAVORITES, HomeRowDefinition.RADIO_RECENT) }
                    .forEach { definition ->
                        val id = "radio.${definition.contentKey}"
                        val entries = if (definition.contentKey == HomeRowDefinition.RADIO_FAVORITES)
                            appPreferences.radioFavorites else appPreferences.recentRadioStations
                        val row = radioHomeRow(definition, entries)
                        if (row != null) radioSourceRows[id] = entries.take(HOME_ROW_LIMIT)
                        else radioSourceRows.remove(id)
                        radioRows = radioRows.filterNot { it.id == id } + listOfNotNull(row)
                        homeRowSnapshots.save("radio", id, row)
                    }
                if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())

                // Coalesce the independent API replies into one Home publish. A dozen
                // filter rows must not repeatedly rebuild the Home focus/layout tree.
                val updates = coroutineScope {
                    definitions.filterNot {
                        it.contentKey in setOf(HomeRowDefinition.RADIO_FAVORITES, HomeRowDefinition.RADIO_RECENT)
                    }.map { definition -> async {
                        val result = suspendResult {
                            when {
                                definition.contentKey in setOf("home", HomeRowDefinition.RADIO_POPULAR) ->
                                    radioRepository.popular(HOME_ROW_LIMIT, forceRefresh, BrowseLoadPriority.HOME)
                                definition.contentKey.startsWith("${HomeRowDefinition.RADIO_GENRE}:") ->
                                    radioRepository.search(tag = definition.contentKey.substringAfter(':'), limit = HOME_ROW_LIMIT, forceRefresh = forceRefresh, priority = BrowseLoadPriority.HOME).items
                                definition.contentKey.startsWith("${HomeRowDefinition.RADIO_COUNTRY}:") ->
                                    radioRepository.search(countryCode = definition.contentKey.substringAfter(':'), limit = HOME_ROW_LIMIT, forceRefresh = forceRefresh, priority = BrowseLoadPriority.HOME).items
                                definition.contentKey.startsWith("${HomeRowDefinition.RADIO_LANGUAGE}:") ->
                                    radioRepository.search(language = definition.contentKey.substringAfter(':'), limit = HOME_ROW_LIMIT, forceRefresh = forceRefresh, priority = BrowseLoadPriority.HOME).items
                                else -> emptyList()
                            }
                        }
                        if (result.isFailure) null
                        else {
                            val stations = result.getOrThrow()
                            Triple("radio.${definition.contentKey}", radioHomeRow(definition, stations),
                                stations.take(HOME_ROW_LIMIT))
                        }
                    } }.awaitAll().filterNotNull()
                }
                if (generation == radioRowsGeneration && updates.isNotEmpty()) {
                    updates.forEach { (id, row, stations) ->
                        // Commit station metadata alongside exactly this Home row snapshot.
                        // A stale request never installs a queue for another generation.
                        if (row != null) radioSourceRows[id] = stations else radioSourceRows.remove(id)
                        // A failure retains its previous snapshot; a successful empty result
                        // records a tombstone so deleted feeds do not reappear on cold start.
                        homeRowSnapshots.save("radio", id, row)
                        radioRows = radioRows.filterNot { it.id == id } + listOfNotNull(row)
                    }
                    if (!_uiState.value.isFailurePage()) {
                        publishRows(retainedHomeRows())
                    }
                }
            } finally {
                if (generation == radioRowsGeneration) {
                    radioRowsPending = false
                    if (!_uiState.value.isFailurePage()) {
                        publishRows(retainedHomeRows())
                    }
                }
            }
        }
    }

    private fun RadioStation.toHomeItem(): MediaItem {
        val displayLocale = context.resources.configuration.locales[0]
        return MediaItem(
            ratingKey = RADIO_HOME_ITEM_PREFIX + id,
            title = name,
            type = "track",
            index = null,
            thumbUrl = artworkUrl,
            artUrl = artworkUrl,
            year = null,
            summary = buildList {
                country?.takeIf { it.isNotBlank() }?.let(::add)
                localizedLanguageNames(displayLocale).take(2).forEach(::add)
                tags.take(3).forEach(::add)
            }.distinct().joinToString(" · ").takeIf(String::isNotBlank),
            tagline = null,
            durationMs = null,
            viewOffsetMs = null,
            parentTitle = null,
            parentRatingKey = null,
            grandparentTitle = null,
            grandparentRatingKey = null,
            contentRating = null,
            rating = null,
            studio = "Radio Browser",
            genres = tags,
            mediaVersions = listOf(
                com.ambient.tv.domain.model.MediaVersion(
                    streamUrl = streamUrl,
                    resolution = null,
                    videoCodec = null,
                    audioCodec = codec,
                    container = null,
                    bitrateKbps = bitrateKbps,
                ),
            ),
        )
    }

    private fun loadTrailerRows() {
        val generation = ++trailerRowsGeneration
        trailerJob?.cancel()
        trailerRowsPending = false
        if (systemOnly || !appPreferences.trailersEnabled || !trailerRepository.configured) {
            trailerRows = emptyList()
            return
        }
        val definitions = appPreferences.homeRows.filter { it.enabled && it.system == HomeRowDefinition.SYSTEM_TRAILERS }
            .distinctBy { it.contentKey }
        val enabledIds = definitions.mapTo(HashSet()) { "trailers.${it.contentKey}" }
        trailerRows = trailerRows.filter { it.id in enabledIds }
        if (definitions.isEmpty()) return
        trailerRowsPending = true
        trailerJob = viewModelScope.launch {
            try {
                val cached = suspendResult { homeRowSnapshots.read("trailers", enabledIds) }.getOrDefault(emptyList())
                if (generation != trailerRowsGeneration) return@launch
                val lastRows = (cached + trailerRows).associateBy { it.id }
                trailerRows = definitions.mapNotNull { definition ->
                    val id = "trailers.${definition.contentKey}"
                    trailerPlaybackReturn.row(id, lastRows[id])?.copy(
                        title = definition.displayTitle(context),
                        style = homeRowTileStyle(definition.displayMode, MediaTileStyle.LANDSCAPE),
                    )
                }
                if (!_uiState.value.isFailurePage()) {
                    publishRows(retainedHomeRows())
                }
                val locale = context.resources.configuration.locales[0]
                for (definition in definitions) {
                    val feed = com.ambient.tv.trailers.TrailerFeed.entries.firstOrNull { it.name == definition.contentKey } ?: continue
                    val language = when (appPreferences.trailerLanguage) { "de" -> "de-DE"; "en" -> "en-US"; else -> locale.toLanguageTag() }
                    val result = loadCoordinator.request("trailers", "home:${feed.name}:$language:${locale.country}", BrowseLoadPriority.HOME) {
                        trailerRepository.feed(feed, language, locale.country.ifBlank { "US" })
                    }
                    if (generation != trailerRowsGeneration) return@launch
                    if (result.isFailure) continue
                    val entries = result.getOrThrow()
                    val id = "trailers.${feed.name}"
                    val row = entries.takeIf { it.isNotEmpty() }?.let { hits ->
                        ContentRowData(
                            title = definition.displayTitle(context),
                            items = hits.distinctBy { it.videos.first().key }.map { entry ->
                                MediaItem(ratingKey = "trailer-video:${entry.videos.first().key}", title = entry.title.displayTitle,
                                    type = "trailer", index = null, thumbUrl = entry.title.posterUrl ?: entry.title.imageUrl, artUrl = entry.title.imageUrl,
                                    year = entry.title.year, summary = entry.title.overview, tagline = null, durationMs = null,
                                    viewOffsetMs = null, parentTitle = null, parentRatingKey = null, grandparentTitle = null,
                                    grandparentRatingKey = null, contentRating = null, rating = null, studio = "TMDB")
                            },
                            style = homeRowTileStyle(definition.displayMode, MediaTileStyle.LANDSCAPE),
                            id = id,
                            showDescription = false,
                        )
                    }
                    homeRowSnapshots.save("trailers", id, row)
                    trailerRows = trailerRows.filterNot { it.id == id } + listOfNotNull(trailerPlaybackReturn.row(id, row))
                    if (!_uiState.value.isFailurePage()) publishRows(retainedHomeRows())
                }
            } finally {
                if (generation == trailerRowsGeneration) {
                    trailerRowsPending = false
                    if (!_uiState.value.isFailurePage()) {
                        publishRows(retainedHomeRows())
                    }
                }
            }
        }
    }

    private fun HomeUiState.isFailurePage(): Boolean {
        val failure = this is HomeUiState.Offline || this is HomeUiState.Error || this is HomeUiState.WakeTimedOut
        // A cached independent feed can recover Home from a media-server error page,
        // without making that server appear online or hiding its wake/reconnect entry.
        return failure && radioRows.isEmpty() && youtubeRows.isEmpty() && telegramRows.isEmpty() && xRows.isEmpty() && trailerRows.isEmpty() && photoRow == null
    }

    private fun com.ambient.tv.data.photos.PhotoEntry.toHomeItem() = MediaItem(
        ratingKey = com.ambient.tv.ui.photos.PhotoLaunch.HOME_PREFIX + id,
        title = title, type = "photo", index = null,
        thumbUrl = imageModel(640, 480) as? String, artUrl = imageModel(1920, 1080) as? String,
        year = null, summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
        parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
        contentRating = null, rating = null, studio = null, addedAt = addedAt?.div(1000),
    )

    // Whether there is anything to show is decided before the cross-system row is added, so an
    // offline Home (no rows) still leaves the launcher's channels alone.
    private fun publishRows(rows: List<ContentRowData>, immediate: Boolean = false) {
        val offlineSystems = homeUnavailableSystems()
        publishRowsInternal(
            withAllContinueRow(applyOverviewStyle(rows), homeHiddenSystems(offlineSystems)),
            hasRows = rows.isNotEmpty() || radioRows.isNotEmpty() || gameRows.isNotEmpty() || rommRows.isNotEmpty() || moonlightRows.isNotEmpty() || youtubeRows.isNotEmpty() || telegramRows.isNotEmpty() || xRows.isNotEmpty(),
            offlineSystems = offlineSystems,
            immediate = immediate,
        )
    }

    /** Re-applies the system overview's page view. Rows already carry a resolved tile style. */
    private fun applyOverviewStyle(rows: List<ContentRowData>): List<ContentRowData> {
        if (systemOverviewPageMode() == null) return rows
        return rows.map { row ->
            val source = homeRowSource(row.id)
            val dot = source.indexOf('.')
            if (dot <= 0) return@map row
            val definition = configuredRow(source.substring(0, dot), source.substring(dot + 1)) ?: return@map row
            val default = if (source.substring(dot + 1) == "continue") MediaTileStyle.CONTINUE else MediaTileStyle.POSTER
            val style = definition.tileStyle(default)
            if (style == row.style) row else row.copy(style = style)
        }
    }

    fun setOverviewViewMode(mode: String) {
        if (systemOverviewPageMode() == null || mode !in com.ambient.tv.data.local.OVERVIEW_VIEW_MODES) return
        val system = when {
            plexOnly -> HomeRowDefinition.SYSTEM_PLEX
            jellyfinOnly -> HomeRowDefinition.SYSTEM_JELLYFIN
            myMediaOnly -> HomeRowDefinition.SYSTEM_MY_MEDIA
            else -> HomeRowDefinition.SYSTEM_EMBY
        }
        if (mode == appPreferences.overviewViewMode(system)) return
        appPreferences.setOverviewViewMode(system, mode)
        _overviewViewMode.value = mode
        (_uiState.value as? HomeUiState.Loaded)?.let { publishRows(it.retainedRows) }
    }

    /** Null away from a system overview, so the app home keeps each row's own display mode. */
    private fun systemOverviewPageMode(): String? {
        val system = when {
            plexOnly -> HomeRowDefinition.SYSTEM_PLEX
            jellyfinOnly -> HomeRowDefinition.SYSTEM_JELLYFIN
            embyOnly -> HomeRowDefinition.SYSTEM_EMBY
            myMediaOnly -> HomeRowDefinition.SYSTEM_MY_MEDIA
            else -> return null
        }
        return appPreferences.overviewViewMode(system)
    }

    /** The Home editor's "Continue watching · all systems" row, when enabled (not on a system's own page). */
    private fun allContinueRow(): HomeRowDefinition? =
        if (systemOnly) null else configuredRow(HomeRowDefinition.SYSTEM_ALL, "continue")

    /**
     * Adds (or refreshes) the cross-system continue row: every server's in-progress titles in one
     * row, most recently watched first, the same title from two available servers once.
     * Offline sources retain their cached lists but do not contribute playable Home cards.
     */
    private fun withAllContinueRow(rows: List<ContentRowData>, offlineSystems: Set<String>): List<ContentRowData> {
        val others = rows.filterNot { it.id == ALL_CONTINUE_ROW_ID }
        val definition = allContinueRow() ?: return others
        val sources = listOf(
            HomeRowDefinition.SYSTEM_PLEX to mediaRepository,
            HomeRowDefinition.SYSTEM_JELLYFIN to jellyfinRepository,
            HomeRowDefinition.SYSTEM_EMBY to embyRepository,
            HomeRowDefinition.SYSTEM_MY_MEDIA to myMedia.get(),
        ).filter { (system, _) -> system in appPreferences.allContinueSystems && homeSystemActive(system) }
        val itemsBySystem = sources.associate { (system, repository) ->
            system to (continueBySystem[system]
                ?: if (rows.any { it.id.startsWith("$system.") }) runCatching { repository.cachedOnDeck() }.getOrNull().orEmpty() else emptyList()
            )
        }
        val items = homeContinueItems(itemsBySystem, offlineSystems, HOME_ROW_LIMIT)
        if (items.isEmpty()) return others
        val row = ContentRowData(
            definition.displayTitle(context),
            items,
            definition.tileStyle(default = MediaTileStyle.CONTINUE),
            ALL_CONTINUE_ROW_ID,
            showDescription = false,
        )
        return sortCombinedRows(others + row)
    }

    /** Home visibility is independent of the global connection dialog and its pending siblings. */
    private fun homeUnavailableSystems(): Set<String> {
        if (systemOnly) return emptySet()
        val gate = unreachableServers.current()
        val internet = onlineServices.state.value.unavailableServices(com.ambient.tv.data.browse.ONLINE_SERVICE_KEYS)
        val managed = gate.unreachable + (if (availability.serverOffline("romm")) setOf("romm") else emptySet())
        // A missing LAN is definitive for sources not already in a wake/check handoff.
        val disconnected = if (!availability.hasNetwork())
            (browseProviders.toSet() + setOf("tvheadend", "romm")) - gate.pendingSystems else emptySet()
        return managed + internet + disconnected
    }

    private fun republishHomeVisibility() {
        val retained = heldPublication?.first ?: (_uiState.value as? HomeUiState.Loaded)?.retainedRows
            ?: lastPublication?.first.orEmpty()
        publishRows(retained, immediate = true)
    }

    /**
     * Saved channel rows stay on Home while their server is offline or waking, like every
     * server's saved shelves: only programme claims depend on the connection ([savedChannel]).
     */
    private fun homeTvHidden(sourceId: String): Boolean {
        if (systemOnly) return false
        return sourceId.substringBefore(':') == "tvheadend" && !appPreferences.isTvheadendConfigured
    }

    /** Other live TV hosts (Plex/Jellyfin/Emby Live TV, IPTV) report their own reachability. */
    private fun homeTvHostOffline(sourceId: String): Boolean {
        val system = sourceId.substringBefore(':')
        return system != "tvheadend" && (!availability.hasNetwork() ||
            availability.serverOffline(com.ambient.tv.livetv.liveTvHostSource(sourceId, system)))
    }

    private fun homeTvReadUnconfirmed(sourceId: String): Boolean =
        availability.browseUnconfirmed(com.ambient.tv.livetv.liveTvHostSource(sourceId, sourceId.substringBefore(':')))

    private fun publishRowsInternal(
        rows: List<ContentRowData>,
        hasRows: Boolean,
        offlineSystems: Set<String> = homeUnavailableSystems(),
        immediate: Boolean = false,
    ) {
        lastPublication = rows to hasRows
        if (coldStartReveal.active) {
            // First paint after a cold start: collect the saved shelves, show them together.
            coldStartReveal.published()
            heldPublication = rows to hasRows
            return
        }
        if (refreshHoldActive && !immediate) {
            heldPublication = rows to hasRows
            return
        }
        if (immediate && refreshHoldActive) heldPublication = rows to hasRows
        val tvReadStates = tvReadAvailability.capture(
            sequenceOf(tvPreview.live, tvPreview.recent, liveTvPlaybackReturn?.liveTvSource?.items.orEmpty())
                .flatten().map { it.channel.sourceId }.asIterable(),
            ::homeTvReadUnconfirmed,
        )
        // Saved rows are previews. Their IDs and positions survive connection changes.
        val visibleMediaRows = rows
        // On handhelds there is no Android TV launcher. On TVs, convert potentially
        // hundreds of metadata records only after the debounce expires, on the IO worker.
        val mediaConfigured = appPreferences.isConfigured || appPreferences.isJellyfinConfigured || appPreferences.isEmbyConfigured
        if ((hasRows || !mediaConfigured) && launcherPublisher.channelPublishingEnabled) {
            val launcherRows = visibleMediaRows.filter { it.id.substringBefore('.') !in offlineSystems }
            val continueRows = launcherRows.filter { it.id == ALL_CONTINUE_ROW_ID }
                .ifEmpty { launcherRows.filter { it.id.endsWith(".continue") } }
            val recentRows = launcherRows.filter { ".recentlyAdded" in it.id }
            val live = launcherLiveTv(offlineSystems).takeIf { content ->
                val wantedSources = if (systemOnly) emptyList()
                    else liveTvRegistry.configured().filter { repo ->
                        appPreferences.homeRows.any { it.enabled && it.system == repo.source.system &&
                            it.contentKey in setOf("live", "recent_channels") }
                    }
                val tvheadendFailed = when (tvheadendConnectionManager.state.value) {
                    ServerConnectionState.Offline, ServerConnectionState.WakeTimedOut -> true
                    is ServerConnectionState.Error -> true
                    else -> false
                }
                // While a wake/preview is pending, retain the previous Android TV launcher
                // programs. Once every configured source is *confirmed* offline, publish
                // an empty program list to remove stale Live TV tiles there as well.
                val allOffline = allHomeTvSourcesOffline(
                    wantedSources.map { it.source.system }, offlineSystems, tvheadendFailed,
                )
                wantedSources.isEmpty() || (tvPreviewComplete && (content.titles.isNotEmpty() || allOffline))
            }
            launcherPublisher.scheduleChannelsWhenIdle {
                fun channel(selected: List<ContentRowData>, newestFirst: Boolean) =
                    com.ambient.tv.launcher.LauncherChannelContent(
                        name = selected.singleOrNull()?.title,
                        titles = selected.flatMap { row -> row.items.map { it to row.style } }
                            .let { pairs -> if (newestFirst) pairs.sortedByDescending { it.first.addedAt ?: 0L } else pairs }
                            .map { (item, style) -> item.toLauncherTitle(style) },
                    )
                Triple(channel(continueRows, false), channel(recentRows, true), live)
            }
        }
        @Suppress("NAME_SHADOWING")
        val combinedRows = visibleMediaRows.filterNot {
            it.id == PHOTO_ROW_ID || it.id.startsWith("trailers.") || it.id.startsWith("radio.") ||
                it.id.startsWith("youtube.") || it.id.startsWith("telegram.") || it.id.startsWith("x.") || it.id.startsWith("games.") ||
                it.id.startsWith("romm.") || it.id.startsWith("moonlight.") || it.id == HOME_PROGRAMME_REMINDER_ROW
        } + listOfNotNull(photoRow) + trailerRows + radioRows + gameRows + rommRows + moonlightRows + youtubeRows + telegramRows + xRows +
            listOfNotNull(if (!systemOnly && programmeReminderStore.homeVisible.value)
                programmeReminderHomeRow(context, programmeReminderStore.reminders.value) else null)
        val playedRow = trailerPlaybackReturn.source?.takeIf {
            playbackRowEnabled(it) || (it.items.none { item -> homeTrailerVideoId(item.ratingKey) != null ||
                homeYouTubeVideoId(item.ratingKey) != null || item.ratingKey.startsWith(com.ambient.tv.data.telegram.TELEGRAM_MEDIA_PREFIX) })
        }
        val retainedRows = if (playedRow == null) combinedRows else combinedRows
            .filterNot { it.id == playedRow.id } + playedRow
        // Keep the backing rows for partial refresh and recovery; only expose eligible shelves.
        // A server's saved shelves stay in place while it is offline or waking (they carry an
        // offline title and open their saved details); only web feeds without internet hide.
        val hiddenSystems = homeHiddenSystems(offlineSystems)
        val activeSystems = retainedRows.map { it.id.substringBefore('.') }.distinct().filter(::homeSystemActive).toSet()
        val rows = retainedRows.filter { row ->
            row.items.isNotEmpty() && homeRowVisible(row.id, hiddenSystems) { it in activeSystems }
        }
        // Re-evaluate on every publish, not just when the preview was fetched: the server
        // can go offline while Home is still open and its cached preview is still in memory.
        val tvheadendOnline = tvheadendConnectionManager.state.value is ServerConnectionState.Online
        val nowEpochSeconds = System.currentTimeMillis() / 1_000L
        fun savedChannel(item: HomeLiveTvItem): HomeLiveTvItem = item.copy(event = item.event?.takeIf {
            homeTvSourceReachable(item.channel.sourceId, offlineSystems, tvheadendOnline) &&
                !homeTvHostOffline(item.channel.sourceId) &&
                tvReadStates[item.channel.sourceId] != true && it.isLive(nowEpochSeconds)
        })
        val liveTvItems = tvPreview.live.filterNot { homeTvHidden(it.channel.sourceId) }.map(::savedChannel)
        val recentTvItems = tvPreview.recent.filterNot { homeTvHidden(it.channel.sourceId) }.map(::savedChannel)
        val savedLiveSources = (liveTvItems + recentTvItems).filter { item ->
            item.channel.sourceId in savedTvSourceIds || tvReadStates[item.channel.sourceId] == true
        }.associate { it.channel.sourceId to it.sourceName.ifBlank { it.channel.sourceId.substringBefore(':') } }
        val previous = _uiState.value as? HomeUiState.Loaded
        val shortcuts = if (systemOnly) emptyList() else appPreferences.homeRows.filter { row ->
            row.enabled && row.system !in hiddenSystems && homeSystemActive(row.system) && when (row.system) {
                HomeRowDefinition.SYSTEM_YOUTUBE ->
                    !youtubeRowsPending && youtubeRows.none { it.id == "youtube.${row.contentKey}" }
                HomeRowDefinition.SYSTEM_SPOTIFY -> true
                HomeRowDefinition.SYSTEM_TELEGRAM -> false
                HomeRowDefinition.SYSTEM_X -> false
                HomeRowDefinition.SYSTEM_RADIO -> false
                HomeRowDefinition.SYSTEM_TVHEADEND -> row.contentKey !in setOf("live", "recent_channels")
                else -> false
            }
        }
        // A system's own page keeps the order its rows were built in; only Home follows the editor.
        val refreshedTvRows = appPreferences.homeRows.filter { it.enabled && it.contentKey in setOf("live", "recent_channels") }.mapNotNull { row ->
            val recent = row.contentKey == "recent_channels"
            val items = (if (recent) recentTvItems else liveTvItems).filter { it.channel.sourceId.substringBefore(':') == row.system }
            val key = (if (recent) "recent-tv" else "live-tv") + if (row.system == "tvheadend") "" else ":${row.system}"
            if (items.isEmpty()) null else key to HomeTvRow(items, row.displayTitle(context))
        }.toMap()
        val returnedTvRow = liveTvPlaybackReturn?.takeIf {
            trailerPlaybackReturn.target?.rowId == it.target.rowId
        }?.takeIf {
            if (livePlaybackReturnVisible(it)) true else {
                trailerPlaybackReturn.clear()
                liveTvPlaybackReturn = null
                false
            }
        }
        val tvRows = if (returnedTvRow == null) refreshedTvRows else refreshedTvRows +
            (checkNotNull(returnedTvRow.target.rowId) to checkNotNull(returnedTvRow.liveTvSource).let { row ->
                row.copy(items = row.items.filterNot { homeTvHidden(it.channel.sourceId) }.map(::savedChannel))
            })
        val homeDefinitions = if (systemOnly) emptyList() else appPreferences.homeRows
        val tvRowSources = tvRows.keys.filter { ':' in it }.associateWith { key -> "${key.substringAfter(':')}.${if (key.startsWith("recent")) "recent_channels" else "live"}" }
        // Every available shelf is published immediately in editor order. A missing shelf
        // must never hold back an unrelated cached or online system.
        val rowKeys = orderedHomeRowKeys(homeDefinitions, rows.map { it.id },
            shortcuts, tvRows.containsKey("live-tv"), tvRows.containsKey("recent-tv"), tvRowSources)
        val defaultItem = rows.firstNotNullOfOrNull { it.items.firstOrNull() }
        // Initial focus belongs to the first row on screen, which follows rowKeys (the editor
        // order), not the provider order of `rows`.
        val firstContentRow = rows.firstOrNull { it.id == rowKeys.firstOrNull() && it.items.isNotEmpty() }
        var savedFocus = trailerPlaybackReturn.pendingTarget ?: if (activeFocusKnown) {
            HomeFocusSnapshot(activeFocusedRatingKey, activeFocusedRowId)
        } else {
            HomeFocusSnapshot(
                previous?.focusedRatingKey ?: persistedHomeFocusKey,
                previous?.focusedRowId ?: persistedHomeFocusRowId,
            )
        }
        var focusRecovery = previous?.focusRecovery
        if (previous != null && savedFocus.ratingKey != null && homeFocusRowId(rows, tvRows, savedFocus) == null) {
            val newRow = rows.firstOrNull { it.id == savedFocus.rowId && it.items.isNotEmpty() }
                ?: rowKeys.firstNotNullOfOrNull { key -> rows.firstOrNull { it.id == key && it.items.isNotEmpty() } }
            val firstRemaining = newRow?.items?.firstOrNull()?.ratingKey
            savedFocus = HomeFocusSnapshot(firstRemaining, newRow?.id)
            focusRecovery = savedFocus
            activeFocusedRatingKey = firstRemaining
            activeFocusedRowId = newRow?.id
        }
        val savedContentFocusExists = homeFocusRowId(rows, tvRows, savedFocus) != null
        // A view with no snapshot starts at the top-left item. Once that concrete view has its
        // own snapshot, recreating its destination restores it instead of sharing Home's focus.
        val needsInitialTopLeft = ((previous == null || previous.rowKeys.isEmpty()) && !savedContentFocusExists) ||
            (focusRecovery != null && focusRecovery.ratingKey == null && rowKeys.isNotEmpty())
        // Resolve the initial target while loading; the first actual focus event consumes it.
        val initialFocusTarget = if (trailerPlaybackReturn.target != null) {
            HomeInitialFocusTarget.NONE
        } else if (needsInitialTopLeft || previous?.initialFocusTarget?.let { it != HomeInitialFocusTarget.NONE } == true) {
            when {
                rowKeys.firstOrNull()?.startsWith("live-tv") == true -> HomeInitialFocusTarget.LIVE_TV
                rowKeys.firstOrNull()?.startsWith("recent-tv") == true -> HomeInitialFocusTarget.RECENT_TV
                rowKeys.firstOrNull() == null -> HomeInitialFocusTarget.NONE
                else -> if (rowKeys.first().startsWith("shortcut:")) HomeInitialFocusTarget.SHORTCUT else HomeInitialFocusTarget.CONTENT
            }
        } else {
            HomeInitialFocusTarget.NONE
        }
        val focusedKey = when (initialFocusTarget) {
            HomeInitialFocusTarget.RESOLVING, HomeInitialFocusTarget.LIVE_TV, HomeInitialFocusTarget.RECENT_TV, HomeInitialFocusTarget.SHORTCUT -> null
            HomeInitialFocusTarget.CONTENT -> firstContentRow?.items?.first()?.ratingKey ?: defaultItem?.ratingKey
            HomeInitialFocusTarget.NONE -> savedFocus.ratingKey ?: defaultItem?.ratingKey
        }
        val focusedRowId = firstContentRow?.id?.takeIf { initialFocusTarget == HomeInitialFocusTarget.CONTENT }
            ?: homeFocusRowId(rows, tvRows, HomeFocusSnapshot(focusedKey, savedFocus.rowId))
        val plexHero = focusedRowId?.let { rowId -> rows.firstOrNull { it.id == rowId } }
            ?.items?.firstOrNull { focusedKey in it.allRatingKeys }
            ?: rows.firstNotNullOfOrNull { it.items.firstOrNull() }
        val focusedTvHero = tvRows[focusedRowId]?.items?.firstOrNull { homeLiveTvFocusKey(it) == focusedKey }
            ?.toHeroContent()
        val refreshedProviderHero = (_heroContent.value?.key ?: previous?.hero?.key)?.let { previousHeroKey ->
            when {
                previousHeroKey.startsWith("livetv:") -> (liveTvItems + recentTvItems).firstOrNull { item ->
                    previousHeroKey.startsWith("livetv:${item.channel.sourceId}:${item.channel.uuid}:")
                }?.toHeroContent()
                previousHeroKey.startsWith("shortcut:") -> shortcuts.firstOrNull { row ->
                    previousHeroKey == "shortcut:${row.id}"
                }?.toHeroContent()
                else -> null
            }
        }
        val hero = when {
            initialFocusTarget == HomeInitialFocusTarget.LIVE_TV -> tvRows[rowKeys.firstOrNull()]?.items?.firstOrNull()?.toHeroContent()
            initialFocusTarget == HomeInitialFocusTarget.RECENT_TV -> tvRows[rowKeys.firstOrNull()]?.items?.firstOrNull()?.toHeroContent()
            initialFocusTarget == HomeInitialFocusTarget.SHORTCUT -> shortcuts.firstOrNull()?.toHeroContent()
            initialFocusTarget == HomeInitialFocusTarget.NONE && focusedTvHero != null -> focusedTvHero
            initialFocusTarget == HomeInitialFocusTarget.NONE && refreshedProviderHero != null -> refreshedProviderHero
            plexHero != null -> plexHero.toHeroContent()
            liveTvItems.isNotEmpty() -> liveTvItems.first().toHeroContent()
            recentTvItems.isNotEmpty() -> recentTvItems.first().toHeroContent()
            else -> shortcuts.firstOrNull()?.toHeroContent()
        }
        activeFocusKnown = true
        activeFocusedRatingKey = focusedKey
        activeFocusedRowId = focusedRowId
        startSceneJob?.cancel()
        _heroContent.value = hero
        if (initialFocusTarget != HomeInitialFocusTarget.NONE) rememberStartScene(hero)
        _uiState.value = HomeUiState.Loaded(
            rows = rows,
            retainedRows = retainedRows,
            playbackReturnRevision = trailerPlaybackReturn.revision,
            playbackReturnToken = previous?.playbackReturnToken,
            focusRecovery = focusRecovery, focusedRatingKey = focusedKey, focusedRowId = focusedRowId, hero = hero,
            tvRows = tvRows, liveTvItems = liveTvItems, shortcuts = shortcuts, recentTvItems = recentTvItems, rowKeys = rowKeys,
            savedLiveSources = savedLiveSources,
            liveTvTitle = configuredRow(HomeRowDefinition.SYSTEM_TVHEADEND, "live")?.displayTitle(context).orEmpty(),
            recentTvTitle = configuredRow(HomeRowDefinition.SYSTEM_TVHEADEND, "recent_channels")?.displayTitle(context).orEmpty(),
            initialFocusTarget = initialFocusTarget,
            // Rows restored from disk are usable during a wake: only an entirely empty
            // Home stays in the skeleton state while providers have not answered.
            loading = homeAwaitingFirstResults(
                hasVisibleRows = rowKeys.isNotEmpty(),
                libraryPending = libraryLoading,
                radioPending = radioRowsPending,
                liveTvPending = !tvPreviewComplete && tvPreviewJob?.isActive == true,
                photoPending = photoRowPending,
                trailerPending = trailerRowsPending,
                youtubePending = youtubeRowsPending,
                telegramPending = telegramRowsPending || xRowsPending,
            ),
        )
        // Artwork is decoded only by visible cards. Speculation warms metadata, never bitmaps.
    }

    /** All Home provider requests share a process budget with sidebar and speculative loads. */
    private suspend fun <T> limitedHomeFetch(
        provider: String, resource: String, block: suspend () -> T,
    ): T = loadCoordinator.request(provider, resource, BrowseLoadPriority.HOME, block)

    fun onItemFocused(rowId: String, item: MediaItem) {
        trailerPlaybackReturn.focused(rowId, item.ratingKey)
        if (!item.ratingKey.startsWith(HOME_YOUTUBE_ITEM_PREFIX) && !item.ratingKey.startsWith(HOME_PROGRAMME_REMINDER_PREFIX)) metadataPrefetcher.detail(item.ratingKey)
        val current = _uiState.value as? HomeUiState.Loaded ?: return
        val focusChanged = !activeFocusKnown || activeFocusedRatingKey != item.ratingKey || activeFocusedRowId != rowId
        val mustReleaseInitialFocus = current.initialFocusTarget != HomeInitialFocusTarget.NONE
        if (!focusChanged && !mustReleaseInitialFocus) return
        activeFocusKnown = true
        activeFocusedRatingKey = item.ratingKey
        activeFocusedRowId = rowId
        if (current.focusRecovery != null) _uiState.value = current.copy(focusRecovery = null)
        queueHomeFocusPersistence(item.ratingKey, rowId)
        _heroContent.value = item.toHeroContent()
        if (mustReleaseInitialFocus) {
            // Consume the initial request even when publishRows already selected this item.
            // Later provider updates must not move focus to a newly inserted row.
            _uiState.value = current.copy(
                focusedRatingKey = item.ratingKey,
                focusedRowId = rowId,
                hero = _heroContent.value,
                initialFocusTarget = HomeInitialFocusTarget.NONE,
            )
        }
    }

    /**
     * Focus has landed in Home without an item callback (the Live TV guide/channels tile). The
     * start request is consumed: rows that arrive later (a media server's shelves above Live TV)
     * must not move the view and its focus to a new first row, which dropped focus entirely.
     */
    fun releaseInitialFocus() {
        val current = _uiState.value as? HomeUiState.Loaded ?: return
        if (current.initialFocusTarget == HomeInitialFocusTarget.NONE) return
        _uiState.value = current.copy(initialFocusTarget = HomeInitialFocusTarget.NONE)
    }

    fun onLiveTvFocused(rowId: String, item: HomeLiveTvItem) {
        val key = homeLiveTvFocusKey(item)
        trailerPlaybackReturn.focused(rowId, key)
        val returned = trailerPlaybackReturn.target?.takeIf { it.rowId == rowId && it.ratingKey == key }
        val current = _uiState.value as? HomeUiState.Loaded ?: return
        val nextHero = item.toHeroContent()
        val mustReleaseInitialFocus = current.initialFocusTarget != HomeInitialFocusTarget.NONE
        val focusChanged = !activeFocusKnown || activeFocusedRatingKey != returned?.ratingKey ||
            activeFocusedRowId != returned?.rowId || _heroContent.value?.key != nextHero.key
        if (!focusChanged && !mustReleaseInitialFocus) return
        activeFocusKnown = true
        activeFocusedRatingKey = returned?.ratingKey
        activeFocusedRowId = returned?.rowId
        homeFocusPersistenceJob?.cancel()
        _heroContent.value = nextHero
        if (mustReleaseInitialFocus) {
            _uiState.value = current.copy(
                focusedRatingKey = returned?.ratingKey,
                focusedRowId = returned?.rowId,
                hero = nextHero,
                initialFocusTarget = HomeInitialFocusTarget.NONE,
            )
        }
    }

    fun onShortcutFocused(row: HomeRowDefinition) {
        trailerPlaybackReturn.focused(null, null)
        val current = _uiState.value as? HomeUiState.Loaded ?: return
        val nextHero = row.toHeroContent()
        val mustReleaseInitialFocus = current.initialFocusTarget != HomeInitialFocusTarget.NONE
        val focusChanged = !activeFocusKnown || activeFocusedRatingKey != null || activeFocusedRowId != null || _heroContent.value?.key != nextHero.key
        if (!focusChanged && !mustReleaseInitialFocus) return
        activeFocusKnown = true
        activeFocusedRatingKey = null
        activeFocusedRowId = null
        homeFocusPersistenceJob?.cancel()
        _heroContent.value = nextHero
        if (mustReleaseInitialFocus) {
            _uiState.value = current.copy(
                focusedRatingKey = null,
                focusedRowId = null,
                hero = nextHero,
                initialFocusTarget = HomeInitialFocusTarget.NONE,
            )
        }
    }

    private fun queueHomeFocusPersistence(ratingKey: String, rowId: String) {
        homeFocusPersistenceJob?.cancel()
        if (ratingKey == persistedHomeFocusKey && rowId == persistedHomeFocusRowId) return
        homeFocusPersistenceJob = viewModelScope.launch {
            delay(HOME_FOCUS_PERSIST_DEBOUNCE_MS)
            if (activeFocusedRatingKey == ratingKey && activeFocusedRowId == rowId) {
                appPreferences.setSectionFocusSnapshot(homeFocusStateKey, ratingKey, rowId)
                persistedHomeFocusKey = ratingKey
                persistedHomeFocusRowId = rowId
            }
        }
    }

    fun retry() {
        unreachableServers.allowWakeRetry()
        start(
            plexOnly = plexOnly,
            jellyfinOnly = jellyfinOnly,
            embyOnly = embyOnly,
            focusStateKey = homeFocusStateKey,
            refreshing = false,
        )
    }

    /**
     * The launcher's Live TV channel: recently watched channels first, then the live row, only
     * from systems whose Home TV rows are enabled and whose server is not hidden as unreachable.
     */
    private fun launcherLiveTv(offlineSystems: Set<String>): com.ambient.tv.launcher.LauncherChannelContent {
        val enabled = appPreferences.homeRows.filter { it.enabled && it.contentKey in setOf("live", "recent_channels") }
        fun allowed(item: HomeLiveTvItem, key: String): Boolean {
            val system = item.channel.sourceId.substringBefore(':').ifBlank { HomeRowDefinition.SYSTEM_TVHEADEND }
            return enabled.any { it.system == system && it.contentKey == key }
        }
        val tvheadendOnline = tvheadendConnectionManager.state.value is ServerConnectionState.Online
        val items = (tvPreview.recent.filter { allowed(it, "recent_channels") } + tvPreview.live.filter { allowed(it, "live") })
            .filter { homeTvSourceReachable(it.channel.sourceId, offlineSystems, tvheadendOnline) }
            .distinctBy { it.channel.sourceId to it.channel.uuid }
        return com.ambient.tv.launcher.LauncherChannelContent(
            name = null,
            titles = items.map { item ->
                val channel = item.channel
                com.ambient.tv.launcher.LauncherTitle(
                    key = "${channel.sourceId}:${channel.uuid}",
                    title = listOfNotNull(channel.numberLabel, channel.name).joinToString(" "),
                    subtitle = item.event?.title,
                    description = item.event?.let { it.subtitle ?: it.summary ?: it.description },
                    artworkUrl = channel.iconUrl ?: item.event?.imageUrl,
                    artworkHeaders = item.imageHeaders,
                    landscapeArtwork = true,
                    liveChannel = com.ambient.tv.launcher.LiveChannelRef(channel.uuid, channel.sourceId),
                )
            },
        )
    }

    private fun homeMediaSystem(system: String): com.ambient.tv.ui.common.MediaSystem? = when (system) {
        HomeRowDefinition.SYSTEM_PLEX -> com.ambient.tv.ui.common.MediaSystem.PLEX
        HomeRowDefinition.SYSTEM_JELLYFIN -> com.ambient.tv.ui.common.MediaSystem.JELLYFIN
        HomeRowDefinition.SYSTEM_EMBY -> com.ambient.tv.ui.common.MediaSystem.EMBY
        else -> null
    }

    private fun homeSystemActive(system: String): Boolean {
        // Configuration keeps the source eligible for saved previews and later refreshes.
        return homeSystemReady(
        system,
        plexReady = plexOnly || appPreferences.isConfigured,
        jellyfinReady = jellyfinOnly || appPreferences.isJellyfinConfigured,
        tvheadendReady = appPreferences.isTvheadendConfigured,
        youtubeReady = appPreferences.youtubeEnabled && smartTubeEngine.available,
        spotifyReady = appPreferences.spotifyEnabled && spotifyProvider.get().let { it.nativeAvailable && it.webAuthorized },
        radioReady = appPreferences.radioEnabled,
        gamesReady = gameLibrary.hasConfiguredFolders() && com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable,
        rommReady = appPreferences.isRommConfigured && com.ambient.tv.ui.games.LibretroFrontendAvailability.isAvailable,
        moonlightReady = com.ambient.tv.moonlight.MoonlightFeature.configured(appPreferences),
        telegramReady = appPreferences.telegramEnabled && telegramRepository.available,
        xReady = xReady(),
        myMediaReady = myMediaOnly || (myMediaDatabase.exists() && myMedia.get().hasLibraries()),
        embyReady = embyOnly || appPreferences.isEmbyConfigured,
        photosReady = photoRepository.hasAnyPhotoSource(),
        trailersReady = appPreferences.trailersEnabled && trailerRepository.configured,
        )
    }

    private fun configuredRow(system: String, contentKey: String): HomeRowDefinition? {
        if (!homeSystemActive(system)) return null
        val ownPage = (plexOnly && system == HomeRowDefinition.SYSTEM_PLEX) ||
            (jellyfinOnly && system == HomeRowDefinition.SYSTEM_JELLYFIN) ||
            (embyOnly && system == HomeRowDefinition.SYSTEM_EMBY) ||
            (myMediaOnly && system == HomeRowDefinition.SYSTEM_MY_MEDIA)
        // A system's own page shows every kind of row unless it was switched off for that system.
        if (ownPage && "$system.${homeRowType(contentKey)}" in appPreferences.systemHomeHiddenRows) return null
        val configured = appPreferences.homeRows.firstOrNull {
            it.enabled && it.system == system && it.contentKey == contentKey
        }
        if (configured != null) return configured
        return if (ownPage) {
            HomeRowDefinition(
                system = system,
                contentKey = contentKey,
                displayMode = HomeRowDefinition.DISPLAY_POSTER,
            )
        } else {
            null
        }
    }

    private fun hasEnabledRow(system: String, contentKey: String): Boolean = configuredRow(system, contentKey) != null

    private fun MediaItem.toHeroContent() = toHomeHeroContent()

    private fun HomeLiveTvItem.toHeroContent() = toHomeHeroContent(liveTvArtwork.titleArt.value)

    private fun HomeRowDefinition.toHeroContent() = HomeHeroContent(
        key = "shortcut:$id",
        title = displayTitle(context),
        providerLabel = when (system) {
            HomeRowDefinition.SYSTEM_YOUTUBE -> "SmartTube"
            HomeRowDefinition.SYSTEM_SPOTIFY -> "Spotify"
            HomeRowDefinition.SYSTEM_RADIO -> MediaSystem.RADIO.customName ?: context.getString(MediaSystem.RADIO.label)
            HomeRowDefinition.SYSTEM_TVHEADEND -> "TV"
            HomeRowDefinition.SYSTEM_PLEX -> "Plex"
            HomeRowDefinition.SYSTEM_EMBY -> "Emby"
            else -> system.replaceFirstChar(Char::uppercase)
        },
    )

    private fun HomeRowDefinition.tileStyle(default: MediaTileStyle = MediaTileStyle.POSTER): MediaTileStyle =
        homeRowTileStyle(displayMode, default, overviewPageMode = systemOverviewPageMode())

    private companion object {
        const val ALL_CONTINUE_ROW_ID = "all.continue"
        const val HOME_FOCUS_STATE_KEY = "home"
        private const val HOME_FOCUS_PERSIST_DEBOUNCE_MS = 320L
        const val HOME_ROW_LIMIT = 24
        /** X rows are read again on Home entry only after this long (X rate-limits requests). */
        const val X_ROWS_FRESH_MS = 5 * 60 * 1000L
        const val HOME_SOURCE_PREVIEW_LIMIT = 72
        const val HOME_RELEASE_PREVIEW_LIMIT = 32
        const val HOME_EPISODE_PREVIEW_LIMIT = 96
        const val HOME_RANKED_LIMIT = 48
        val VIDEO_SECTION_TYPES = setOf("movie", "show", "mixed")
        const val BECAUSE_SEED_LIMIT = 3
        // A library offers around ten hubs; several libraries would bury every row below them.
        const val HUB_ROWS_PER_LIBRARY = 5
        const val MAX_HUB_ROWS = 10
        val EPISODE_SECTION_TYPES = setOf("show", "mixed")
        const val JELLYFIN_HOME_PREVIEW_LIMIT = 48
        const val JELLYFIN_HOME_RELEASE_PREVIEW_LIMIT = 32
        const val EMBY_HOME_PREVIEW_LIMIT = 48
        const val EMBY_HOME_RELEASE_PREVIEW_LIMIT = 32
        const val MY_MEDIA_HOME_PREVIEW_LIMIT = 48
        const val MY_MEDIA_HOME_RELEASE_PREVIEW_LIMIT = 32
        const val MAX_COLLECTION_ROWS = 6
        /** Parallel Home metadata fetches (section/ranked/hubs) across backends. */
        const val HOME_LIVE_TV_LIMIT = 12
    }

}

/** Rows whose placeholders are drawn during cold cache hydration, in on-screen order. */
private fun homeLoadingRowDefinitions(
    definitions: List<HomeRowDefinition>,
    overviewSystem: String?,
    systemHomeHiddenRows: Set<String>,
): List<HomeRowDefinition> =
    // Home uses the editor order. A system's own overview uses its own default rows even
    // when the user did not add them to Home, with the saved overview presentation applied.
    if (overviewSystem == null) {
        definitions.filter { it.enabled }
    } else {
        systemHomeRowTypes(overviewSystem).filterNot { contentKey ->
            "$overviewSystem.${homeRowType(contentKey)}" in systemHomeHiddenRows
        }.map { contentKey ->
            definitions.firstOrNull {
                it.enabled && it.system == overviewSystem && it.contentKey == contentKey
            } ?: HomeRowDefinition(system = overviewSystem, contentKey = contentKey)
        }
    }

/** Parallel to [homeLoadingRowStyles]: which placeholder rows stand in for Monogram rows. */
internal fun homeLoadingRowsMonogram(
    definitions: List<HomeRowDefinition>,
    overviewSystem: String? = null,
    systemHomeHiddenRows: Set<String> = emptySet(),
): List<Boolean> =
    homeLoadingRowDefinitions(definitions, overviewSystem, systemHomeHiddenRows)
        .map { it.system == HomeRowDefinition.SYSTEM_TELEGRAM }.take(3)

/** Styles expected during cold cache hydration, before the rows themselves exist. */
internal fun homeLoadingRowStyles(
    definitions: List<HomeRowDefinition>,
    overviewSystem: String? = null,
    overviewPageMode: String? = null,
    systemHomeHiddenRows: Set<String> = emptySet(),
): List<MediaTileStyle> {
    val rows = homeLoadingRowDefinitions(definitions, overviewSystem, systemHomeHiddenRows)
    val visible = rows.asSequence().map { definition ->
        when {
            definition.isLiveTvChannelRow -> MediaTileStyle.LANDSCAPE
            // SmartTube rows are always 16:9 (updateHomeYouTubeRow); a poster stand-in jumps.
            definition.system == HomeRowDefinition.SYSTEM_YOUTUBE -> MediaTileStyle.LANDSCAPE
            else -> homeRowTileStyle(
                definition.displayMode,
                default = if (definition.contentKey == "continue") MediaTileStyle.CONTINUE else MediaTileStyle.POSTER,
                overviewPageMode = overviewPageMode,
            )
        }
    }.take(3).toList()
    val fallback = homeRowTileStyle(HomeRowDefinition.DISPLAY_POSTER, overviewPageMode = overviewPageMode)
    return visible.ifEmpty { List(3) { fallback } }
}

internal fun homeRowTileStyle(
    displayMode: String,
    default: MediaTileStyle = MediaTileStyle.POSTER,
    overviewPageMode: String? = null,
): MediaTileStyle {
    // A system overview's page view replaces the poster default. A row the Home editor set to
    // landscape or list keeps that choice.
    val mode = when {
        overviewPageMode == null -> displayMode
        displayMode == HomeRowDefinition.DISPLAY_LANDSCAPE || displayMode == HomeRowDefinition.DISPLAY_LIST -> displayMode
        overviewPageMode in HomeRowDefinition.DISPLAY_MODES -> overviewPageMode
        else -> displayMode
    }
    return when (mode) {
        HomeRowDefinition.DISPLAY_POSTER -> MediaTileStyle.POSTER
        HomeRowDefinition.DISPLAY_LIST -> MediaTileStyle.LANDSCAPE
        HomeRowDefinition.DISPLAY_LANDSCAPE ->
            if (default == MediaTileStyle.CONTINUE) MediaTileStyle.CONTINUE else MediaTileStyle.LANDSCAPE
        else -> default
    }
}

/** Upper bound for keeping visible Home rows while a background refresh completes. */
private const val REFRESH_HOLD_MS = 4_000L
/** Upper bound for the ordered cold-start reveal; afterwards every loaded row shows. */
private const val PHOTO_ROW_ID = "photos.recent"

/** Home row key of an offline server's wake entry: prefix + system key. */
const val HOME_OFFLINE_ROW_PREFIX = "offline:"

/** Independent home providers can finish in any order; first empty response is not the final result. */
internal fun homeAwaitingFirstResults(
    hasVisibleRows: Boolean,
    libraryPending: Boolean,
    radioPending: Boolean,
    liveTvPending: Boolean,
    photoPending: Boolean,
    trailerPending: Boolean,
    youtubePending: Boolean = false,
    telegramPending: Boolean = false,
): Boolean = !hasVisibleRows && (libraryPending || radioPending || liveTvPending || photoPending || trailerPending || youtubePending || telegramPending)

/** Failures of a home row request that must not raise "some rows could not be loaded". */
internal fun homeFailureIsTransient(error: Throwable): Boolean =
    error is kotlinx.coroutines.CancellationException ||
        error is com.ambient.tv.data.repository.MediaSourceChangedException ||
        (error is java.io.IOException && error.message.equals("Canceled", ignoreCase = true))
