package com.ambient.tv.ui.player

import com.ambient.tv.util.suspendResult
import com.ambient.tv.notifications.notifyResult
import com.ambient.tv.notifications.NoticeKind

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.BuildConfig
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.LanguagePreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.jellyfin.JellyfinBackend
import com.ambient.tv.data.emby.EmbyBackend
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.VideoNeighbors
import com.ambient.tv.domain.model.MediaTrack
import com.ambient.tv.domain.model.MediaTrackType
import com.ambient.tv.domain.playback.PlaybackMode
import com.ambient.tv.domain.playback.PlaybackPlanner
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.ui.player.backend.MpvBackendAvailability
import com.ambient.tv.connectivity.PlaybackServerUnreachable
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

sealed interface PlayerUiState {
    data object Loading : PlayerUiState
    data class Ready(
        val streamUrl: String,
        val playbackMode: PlaybackMode,
        val playbackReason: String,
        val title: String,
        val artworkUrl: String?,
        val posterArtUrl: String? = null,
        val panelArtworkUrl: String?,
        val panelArtworkFallbackUrls: List<String>,
        val mediaType: String,
        val parentTitle: String?,
        val grandparentTitle: String?,
        val seasonIndex: Int?,
        val episodeIndex: Int?,
        val year: Int?,
        /** IMDb id from the server's GUIDs, for an online subtitle search. */
        val imdbId: String? = null,
        val summary: String?,
        val tagline: String?,
        val startPositionMs: Long,
        val durationMs: Long?,
        val videoCodec: String?,
        val videoDynamicRange: String?,
        val videoBitDepth: Int?,
        val videoProfile: String?,
        val audioCodec: String?,
        val container: String?,
        val sourceBitrateKbps: Int?,
        val audioTracks: List<MediaTrack>,
        val subtitleTracks: List<MediaTrack>,
        val hardwareVideoDecoder: Boolean,
        val hardwareAudioDecoder: Boolean,
        val timelineOffsetMs: Long,
        val nextEpisode: MediaItem?,
        val nextCollectionItem: MediaItem?,
        val nextAudioTrack: MediaItem?,
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
        val subtitlesEnabled: Boolean,
        val forcedSubtitlesEnabled: Boolean,
        val sourceRatingKey: String,
        val sourceMediaIndex: Int,
        val selectedVersionIndex: Int,
        val autoVersionSelection: Boolean,
        val companionVersions: List<Pair<String, String>> = emptyList(),
        val streamHeaders: Map<String, String>,
        val playbackBackendKey: String,
        val seekJumpMs: Long,
        val audioVisualizerModeKey: String,
        val audioPassthroughEnabled: Boolean,
        val projectmPresetIntervalSeconds: Int,
        val projectmTransitionSeconds: Int,
        val projectmQualityKey: String,
        val projectmPresetCategoryKey: String,
        val sourceAspectRatioHint: Float? = null,
        val sourceWidth: Int? = null,
        val sourceHeight: Int? = null,
        val runtimeHdrStandard: HdrStandard? = null,
        val runtimeHdrKnown: Boolean = false,
        val timelineSeekToken: Long = 0,
        val timelineSeekMs: Long? = null,
        val requestedRatingKey: String = sourceRatingKey,
        val serverAudioStreamId: Long? = null,
        val serverAudioConversionCodec: String? = null,
        val playbackRoute: String? = null,
        val successorsLoading: Boolean = false,
        /**
         * Gapless music: the stream and start the running Media3 engine was created with. Set
         * after the engine moved on to this item by itself, so the screen keeps that engine.
         */
        val engineStreamUrl: String? = null,
        val engineStartPositionMs: Long = 0,
        /** The metadata this state was built from, kept for the player's details dialog (no new request). */
        val item: MediaItem? = null,
        val sourceAccessIdentity: String? = null,
        val forceMpvSoftware: Boolean = false,
        val previousVideoKey: String? = null,
    ) : PlayerUiState {
        val nextStackPart: Int? get() = MediaVersionSelection.nextPart(item?.mediaVersions.orEmpty(), selectedVersionIndex)
        val nextVideoItem: MediaItem? get() = nextEpisode ?: nextCollectionItem
        /** What the engine was built from: the item's own stream, or the first of a gapless chain. */
        val playerStreamUrl: String get() = engineStreamUrl ?: streamUrl
        val playerStartPositionMs: Long get() = if (engineStreamUrl != null) engineStartPositionMs else startPositionMs
    }
    data class Error(val message: String) : PlayerUiState
}


/** Gapless needs a song played directly by Media3 without a server audio conversion. */
internal fun gaplessEligible(mediaType: String, mode: PlaybackMode, onMedia3: Boolean, serverAudioConversion: String?): Boolean =
    (mediaType.equals("track", ignoreCase = true) || mediaType.equals("audio", ignoreCase = true)) &&
        mode == PlaybackMode.DIRECT_PLAY && onMedia3 && serverAudioConversion == null

internal fun audioOnlyPlaybackHint(sourceRatingKey: String, mediaType: String, videoCodec: String?): Boolean {
    val sourceMayHaveVideoWithoutCodecMetadata =
        com.ambient.tv.data.files.FileKeys.owns(sourceRatingKey) ||
            com.ambient.tv.data.mymedia.MyMediaKeys.owns(sourceRatingKey) ||
            com.ambient.tv.data.shared.SharedMediaRepository.owns(sourceRatingKey) ||
            com.ambient.tv.data.dlna.DlnaKeys.owns(sourceRatingKey)
    if (mediaType.equals("track", ignoreCase = true) || mediaType.equals("audio", ignoreCase = true)) return true
    return !libraryVideoExpected(mediaType, videoCodec) && !sourceMayHaveVideoWithoutCodecMetadata && videoCodec.isNullOrBlank()
}

/** A missing/failed decoder must not reclassify a known video as a music item. */
internal fun libraryVideoExpected(mediaType: String, videoCodec: String?): Boolean =
    !mediaType.equals("track", ignoreCase = true) && !mediaType.equals("audio", ignoreCase = true) &&
        (!videoCodec.isNullOrBlank() || mediaType.lowercase() in setOf("movie", "episode", "video", "clip", "recording", "trailer"))

internal fun usesProviderStreamHeaders(ratingKey: String): Boolean =
    !com.ambient.tv.data.shared.SharedMediaRepository.owns(ratingKey) && !com.ambient.tv.x.XKeys.owns(ratingKey) &&
        !com.ambient.tv.data.files.FileKeys.owns(ratingKey) &&
        !com.ambient.tv.data.mymedia.MyMediaKeys.owns(ratingKey) &&
        !com.ambient.tv.data.dlna.DlnaKeys.owns(ratingKey)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val savedStateHandle: SavedStateHandle,
    private val mediaRepository: MediaRepository,
    private val playbackAvailability: com.ambient.tv.data.browse.PlaybackAvailability,
    private val sourceAvailability: com.ambient.tv.data.browse.SourceAvailability,
    private val codecCapabilities: DeviceCodecCapabilities,
    private val appPreferences: AppPreferences,
    private val performanceProfileResolver: com.ambient.tv.ui.performance.PerformanceProfileResolver,
    private val tokenStore: TokenStore,
    private val displayVersionSelector: DisplayVersionSelector,
    private val companionMapper: com.ambient.tv.companion.CompanionMediaMapper,
) : ViewModel() {

    fun displayRefreshAdjustmentKey(): String = appPreferences.displayRefreshAdjustmentKey
    fun preferredDisplayModeKey(): String = appPreferences.preferredDisplayModeKey
    fun displayModeWhitelist(): Set<String> = appPreferences.displayModeWhitelist
    fun allowDoubleRefreshRate(): Boolean = appPreferences.allowDoubleRefreshRate
    fun allowThreeTwoPulldown(): Boolean = appPreferences.allowThreeTwoPulldown
    fun displaySwitchPauseMs(): Int = appPreferences.displaySwitchPauseMs

    private var ratingKey: String = checkNotNull(savedStateHandle["ratingKey"])
    private var requestSourceIdentity = playbackAvailability.mediaIdentity(ratingKey)
    private var mediaIndex: Int = savedStateHandle.get<String>("mediaIndex")?.toIntOrNull() ?: 0
    /** Set only by a tap/OK on a specific version row; ordinary Play keeps Auto. */
    private val explicitVersion get() = savedStateHandle.get<Boolean>("explicitVersion") == true
    private val versionSourceKey get() = savedStateHandle.get<String>("versionSourceKey")?.takeIf { it.isNotBlank() }
    private val versionSourceIndex get() = savedStateHandle.get<Int>("versionSourceIndex")?.takeIf { it >= 0 }
    private val versionSourceId get() = savedStateHandle.get<String>("versionSourceId")?.takeIf { it.isNotBlank() }
    private var restartFromBeginning: Boolean = savedStateHandle.get<Boolean>("restart") ?: false
    private val savedResumeRequest = SavedResumeRequest()
    private val collectionId: String? = savedStateHandle.get<String>("collectionId")?.takeIf { it.isNotBlank() }
    private val collectionSort: String? = savedStateHandle.get<String>("collectionSort")?.takeIf { it.isNotBlank() }
    private val folderVideos = FolderVideoQueue.find(collectionId)
    val hasFolderVideos get() = folderVideos != null
    val reopenRoute get() = com.ambient.tv.ui.navigation.Destinations.player(
        ratingKey,
        mediaIndex,
        collectionId = collectionId,
        collectionSort = collectionSort,
        explicitVersion = explicitVersion,
        versionSourceKey = versionSourceKey,
        versionSourceIndex = versionSourceIndex,
        versionSourceId = versionSourceId,
    )
    private fun titleSource(ratingKey: String = this.ratingKey): String = when {
        com.ambient.tv.data.shared.SharedMediaRepository.owns(ratingKey) || com.ambient.tv.x.XKeys.owns(ratingKey) -> "shared"
        com.ambient.tv.data.dlna.DlnaKeys.owns(ratingKey) -> "dlna"
        com.ambient.tv.data.files.FileKeys.owns(ratingKey) -> "files"
        com.ambient.tv.data.mymedia.MyMediaKeys.owns(ratingKey) -> "mymedia"
        EmbyBackend.owns(ratingKey) -> "emby"
        JellyfinBackend.owns(ratingKey) -> "jellyfin"
        else -> "plex"
    }
    internal fun ownsCompanionMedia(media: com.ambient.tv.companion.CompanionMedia?) = com.ambient.tv.companion.samePlaybackMedia(companionMedia, media)
    private val companionMedia get() = runCatching { companionMapper.fromRoute(reopenRoute) }.getOrNull()
    private var parentMediaIds: List<String> = emptyList()
    private var videoScope: PlaybackVideoScope? = null

    /**
     * Server, season, series and collections of [item]; episodes take the collections of their series.
     * Playback waits at most [VIDEO_SCOPE_COLLECTIONS_WAIT_MS] for collections; a slower lookup finishes in the
     * background (cached for the next play), and a timeout or failure is never cached as "no collections".
     */
    private suspend fun loadVideoScope(item: MediaItem): PlaybackVideoScope? {
        val source = titleSource()
        if (source !in setOf("plex", "jellyfin", "emby")) return null
        val serverId = when (source) {
            "plex" -> appPreferences.activeServerId
            "jellyfin" -> appPreferences.activeJellyfinServerId
            else -> appPreferences.activeEmbyServerId
        }
        val owner = videoScopeOwner(item)
        val movie = item.type.equals("movie", ignoreCase = true)
        // Jellyfin/Emby fetch memberships separately (once per server, then cached by the repository).
        suspend fun withCollections(media: MediaItem): List<com.ambient.tv.domain.model.MediaTag>? =
            media.collections.ifEmpty {
                if (source == "plex") emptyList()
                else mediaRepository.enrichCollections(listOf(media)).getOrNull()?.firstOrNull()?.collections ?: return null
            }
        val collections = owner?.let { id ->
            if (movie && item.collections.isNotEmpty()) return@let item.collections
            SeriesCollectionsCache.get("$source:${serverId.orEmpty().length}:${serverId.orEmpty()}:$id", VIDEO_SCOPE_COLLECTIONS_WAIT_MS) {
                if (movie) withCollections(item) else mediaRepository.getMetadata(id).getOrNull()?.let { withCollections(it) }
            }
        }.orEmpty()
        return playbackVideoScope(item, serverId, collections)
    }
    suspend fun loadTimeline(sourceKey: String, sourceIndex: Int) =
        mediaRepository.getPlaybackTimeline(sourceKey, sourceIndex).getOrDefault(com.ambient.tv.domain.model.PlaybackTimeline())

    private var requestedPart: Int? = null
    private var forcedVersion: Int? = null
    private var versionResumeMs: Long? = null
    private var conversionRestart: AudioConversionRestart? = null
    private var restoreConversionSettings = false
    fun selectCompanionVersion(key: String) {
        if (changingItem) return
        val state = _uiState.value as? PlayerUiState.Ready ?: return
        val index = key.toIntOrNull() ?: return
        if (state.companionVersions.none { it.first == key } || index == state.selectedVersionIndex) return
        cancelServerAudioFallback()
        cancelRecovery()
        resetVideoRecovery()
        BackgroundPlaybackSession.cancelResumeRewind()
        requestedPart = null
        forcedVersion = index
        versionResumeMs = if (state.item?.mediaVersions?.any { it.stackPart != null } == true) 0L
            else (BackgroundPlaybackSession.currentStatus()?.positionMs ?: state.startPositionMs) + state.timelineOffsetMs
        _uiState.value = PlayerUiState.Loading
        // A still-running load of the previous version must not finish over the new one.
        playbackLoadJob?.cancel()
        playbackLoadJob = viewModelScope.launch { loadPlayback() }
    }

    /** Movies and episodes in direct play only: an added subtitle file cannot reach a server transcode. */
    private fun subtitleSearchInfo(state: PlayerUiState.Ready): SubtitleSearchInfo? {
        if (state.playbackMode != PlaybackMode.DIRECT_PLAY) return null
        val type = state.mediaType.lowercase()
        if (type != "movie" && type != "episode") return null
        val fileKey = state.requestedRatingKey.takeIf { com.ambient.tv.data.files.FileKeys.owns(it) }
        val episode = type == "episode"
        val title = if (episode) state.grandparentTitle?.takeIf(String::isNotBlank) ?: state.title
            else if (fileKey != null) state.title.substringBeforeLast('.') else state.title
        return SubtitleSearchInfo(title = title, year = state.year, season = state.seasonIndex.takeIf { episode },
            episode = state.episodeIndex.takeIf { episode }, imdbId = state.imdbId, fileMediaId = fileKey)
    }

    fun metadata(state: PlayerUiState.Ready): PlaybackMetadata = metadata(state, parentMediaIds)

    private fun metadata(state: PlayerUiState.Ready, parentMediaIds: List<String>): PlaybackMetadata {
        val ratingKey = state.requestedRatingKey
        val reopenRoute = state.playbackRoute ?: reopenRoute
        val companionMedia = runCatching { companionMapper.fromRoute(reopenRoute) }.getOrNull()
        val nextEpisode = state.nextEpisode?.takeIf { state.mediaType.equals("episode", ignoreCase = true) }
        val next = nextEpisode ?: state.nextCollectionItem?.takeIf { state.mediaType.equals("movie", ignoreCase = true) }
        val copy = miniPlayerCopy(state.mediaType, state.title, state.grandparentTitle)
        val art = miniPlayerArtwork(
            mediaType = state.mediaType,
            posterArtUrl = state.posterArtUrl,
            thumbUrl = state.artworkUrl,
            panelArtworkUrl = state.panelArtworkUrl,
            panelFallbacks = state.panelArtworkFallbackUrls,
        )
        return PlaybackMetadata(
            route = reopenRoute,
            title = copy.title,
            subtitle = copy.subtitle,
            source = titleSource(ratingKey),
            mediaId = ratingKey,
            sourceAccessIdentity = state.sourceAccessIdentity,
            companionMedia = companionMedia,
            parentMediaIds = parentMediaIds,
            videoScope = videoScope,
            companionNext = state.nextAudioTrack?.toNextUpCandidate(source = titleSource(ratingKey), headers = state.streamHeaders),
            hasVideo = !audioOnlyPlaybackHint(ratingKey, state.mediaType, state.videoCodec) &&
                !state.mediaType.equals("photo", ignoreCase = true),
            artworkUrl = art.url,
            artworkHeaders = state.streamHeaders,
            artworkFallbackUrls = art.fallbacks,
            artworkAspectRatio = art.aspectRatio,
            sourceAspectRatioHint = state.sourceAspectRatioHint,
            sourceWidth = state.sourceWidth,
            sourceHeight = state.sourceHeight,
            timelineOffsetMs = state.timelineOffsetMs,
            durationMs = state.durationMs ?: 0,
            resumeState = state,
            subtitleTracks = state.subtitleTracks + OnlineSubtitleTracks.forRoute(reopenRoute),
            externalSubtitlesAllowed = state.playbackMode == PlaybackMode.DIRECT_PLAY,
            subtitleSearch = subtitleSearchInfo(state),
            timelineSeekToken = state.timelineSeekToken,
            timelineSeekMs = state.timelineSeekMs,
            handheldHdrStandard = if (state.runtimeHdrKnown) state.runtimeHdrStandard else if (state.playbackMode != PlaybackMode.TRANSCODE)
                HdrSupport.sourceStandard(state.videoCodec, state.videoDynamicRange) else null,
            dolbyVisionSource = RendererCapabilityPolicy.isDolbyVision(state.videoCodec, state.videoDynamicRange,
                state.videoProfile, state.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
                videoTranscoded = state.playbackMode == PlaybackMode.TRANSCODE),
            hdrBaseLayer = if (state.playbackMode != PlaybackMode.TRANSCODE) dolbyVisionBaseLayer(state.videoDynamicRange) else null,
            creditsSkipMode = if (state.mediaType.equals("episode", ignoreCase = true) || state.mediaType.equals("movie", ignoreCase = true)) appPreferences.creditsSkipMode else "off",
            introSkipMode = if (state.mediaType.equals("episode", ignoreCase = true)) appPreferences.introSkipMode else "off",
            successorsLoading = state.successorsLoading,
            nextUp = next?.let { item ->
                item.toNextUpCandidate(source = titleSource(ratingKey), headers = state.streamHeaders)
            },
            nextUpConfig = NextUpConfig(
                enabled = appPreferences.nextUpEnabled,
                leadSeconds = appPreferences.nextUpLeadSeconds,
                creditsDelaySeconds = appPreferences.nextUpCreditsDelaySeconds,
                autoplay = if (state.mediaType.equals("episode", ignoreCase = true)) appPreferences.nextUpAutoplayEpisodes
                else appPreferences.nextUpAutoplayCollections,
                stillWatchingEvery = appPreferences.nextUpStillWatchingEpisodes,
                confirmationTimeoutSeconds = appPreferences.nextUpConfirmationTimeoutSeconds,
                showOverlay = appPreferences.nextUpOverlayEnabled,
                minimal = appPreferences.nextUpMinimalEnabled,
            ),
        )
    }

    fun nextUpEnabled(): Boolean = appPreferences.nextUpEnabled
    fun setNextUpAutoplay(mediaType: String, enabled: Boolean) {
        if (mediaType.equals("episode", ignoreCase = true)) appPreferences.nextUpAutoplayEpisodes = enabled
        else appPreferences.nextUpAutoplayCollections = enabled
    }
    fun setIntroSkipMode(value: String) {
        appPreferences.introSkipMode = value
    }
    fun setCreditsSkipMode(value: String) {
        appPreferences.creditsSkipMode = value
    }
    var changingItem by mutableStateOf(false)
        private set
    private var itemTransitionToken: Long? = null
    private var playbackLoadJob: Job? = null
    private var successorsJob: Job? = null
    private var recoveryJob: Job? = null
    private val recoveryRequests = PlaybackRecoveryRequests()
    private var recoveryTicket: PlaybackRecoveryRequests.Ticket? = null
    private var lastPlaybackReady: PlayerUiState.Ready? = null

    /** Keep the fullscreen destination and its OSD; only replace the playback request. */
    fun playNext(nextId: String) {
        if (changingItem || nextId == ratingKey) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (nextId != current.nextAudioTrack?.ratingKey && nextId != current.nextVideoItem?.ratingKey) return
        advance(current, nextId, null)
    }

    fun swipeFolderVideo(currentId: String, direction: Int) {
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (changingItem || current.requestedRatingKey != currentId || ratingKey != currentId) return
        val target = folderVideos?.neighbor(currentId, direction) ?: return
        advance(current, target, null)
    }

    fun playPrevious(previousId: String) {
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (changingItem || current.requestedRatingKey != ratingKey || previousId == ratingKey ||
            previousId.isBlank() || current.previousVideoKey != previousId) return
        advance(current, previousId, null)
    }

    fun playNextPart(): Boolean {
        val current = _uiState.value as? PlayerUiState.Ready ?: return false
        val next = current.nextStackPart ?: return false
        if (changingItem || current.sourceAccessIdentity != playbackAvailability.mediaIdentity(ratingKey)) return false
        advance(current, ratingKey, next)
        return true
    }

    private fun advance(current: PlayerUiState.Ready, nextId: String, part: Int?) {
        if (current.sourceAccessIdentity != playbackAvailability.mediaIdentity(ratingKey)) return
        requestedPart = part
        cancelServerAudioFallback()
        cancelRecovery()
        changingItem = true
        clearGaplessNext()
        itemTransitionToken = BackgroundPlaybackSession.beginItemTransition()
        resetVideoRecovery()
        playbackLoadJob?.cancel()
        successorsJob?.cancel()
        timelineSeekJob?.cancel()
        ratingKey = nextId
        requestSourceIdentity = playbackAvailability.mediaIdentity(nextId)
        mediaIndex = 0
        restartFromBeginning = false
        savedResumeRequest.skip()
        // The version picked in Details identifies a file of the outgoing title only.
        if (part == null && explicitVersion) {
            savedStateHandle["explicitVersion"] = false
            savedStateHandle.remove<String>("versionSourceKey")
            savedStateHandle.remove<Int>("versionSourceIndex")
            savedStateHandle.remove<String>("versionSourceId")
        }
        savedStateHandle["ratingKey"] = nextId
        savedStateHandle["mediaIndex"] = "0"
        savedStateHandle["restart"] = false
        forcedVersion = null
        versionResumeMs = if (part != null) 0L else null
        conversionRestart = null
        restoreConversionSettings = false
        audioFallbackBackends.clear()
        serverUnreachableRetryAttempted = false
        videoFallbackAttempted = false
        localDvFallbackBackends.clear()
        lastReadyForAudioRecovery = null
        playbackLoadJob = viewModelScope.launch {
            try {
                loadPlayback(reuseActive = part == null)
                (_uiState.value as? PlayerUiState.Error)?.let { error ->
                    itemTransitionToken?.takeIf(BackgroundPlaybackSession::isSourceReplacement)?.let {
                        BackgroundPlaybackSession.pause()
                        BackgroundPlaybackSession.failSourceReplacement(it, error.message)
                    }
                }
            } finally { changingItem = false }
        }
    }

    private val audioFallbackBackends = mutableSetOf<String>()
    private var serverAudioFallbackCodec: String? = null
    /** Server refused the conversion URL for this load; try the original/local paths instead. */
    private var serverAudioConversionRejected = false
    private val serverAudioRequests = ServerAudioRequestOwner()
    private val serverAudioFallbackInFlight: Boolean get() = serverAudioRequests.inFlight
    private var serverAudioJob: Job? = null

    private fun cancelServerAudioFallback() {
        serverAudioRequests.invalidate()
        val previous = serverAudioJob
        serverAudioJob = null
        previous?.cancel()
    }
    private var lastReadyForAudioRecovery: PlayerUiState.Ready? = null
    private var lastAudioRecoveryPositionMs = 0L
    private var serverUnreachableRetryAttempted = false
    private var videoFallbackAttempted = false
    private val localDvFallbackBackends = mutableSetOf<String>()
    private var localDvFallbackSource: Triple<String, Int, String?>? = null
    private var videoFallbackJob: kotlinx.coroutines.Job? = null

    private fun cancelVideoFallback() {
        videoFallbackJob?.cancel()
        videoFallbackJob = null
    }

    private fun resetVideoRecovery() {
        cancelVideoFallback()
        videoFallbackAttempted = false
        localDvFallbackBackends.clear()
        localDvFallbackSource = null
    }

    private val _uiState = MutableStateFlow<PlayerUiState>(PlayerUiState.Loading)
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    private var lastReadyRatingKey: String? = null
    private var lastReadyMediaType: String? = null

    /**
     * Item that was actually playing when the player closes. Next up keeps the same screen, so
     * this follows the episode on screen, and an error after playback still remembers it.
     */
    fun playbackExit(): Pair<String?, String?> {
        val ready = _uiState.value as? PlayerUiState.Ready
        return (ready?.requestedRatingKey ?: lastReadyRatingKey) to (ready?.mediaType ?: lastReadyMediaType)
    }

    // Declared before the first init block: reopening a running title reaches
    // prepareGaplessNext() from loadPlayback() before that coroutine suspends for the first time,
    // i.e. still inside this constructor. Declared further down these fields were null then.
    private val _gaplessNext = kotlinx.coroutines.flow.MutableStateFlow<GaplessNext?>(null)
    val gaplessNext: kotlinx.coroutines.flow.StateFlow<GaplessNext?> = _gaplessNext
    private var gaplessJob: Job? = null

    init {
        viewModelScope.launch {
            _uiState.collect { state ->
                if (state is PlayerUiState.Ready) {
                    lastPlaybackReady = state
                    lastReadyRatingKey = state.requestedRatingKey
                    lastReadyMediaType = state.mediaType
                }
            }
        }
        // A lost network/proof blocks new starts. An existing buffered stream runs until its
        // own engine reports failure; an unrelated metadata/VPN check must not interrupt it.
        viewModelScope.launch { BackgroundPlaybackSession.snapshot.collect { cancelStaleRecovery() } }

        playbackLoadJob = viewModelScope.launch { loadPlayback() }
    }

    private suspend fun loadPlayback(mayPublish: () -> Boolean = { true }, reuseActive: Boolean = true) {
        if (!mayPublish()) return
        cancelServerAudioFallback()
        val ratingKey = ratingKey
        val reopenRoute = reopenRoute
        val transitionToken = itemTransitionToken
        if (requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) {
            _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
            return
        }
        if (reuseActive && !restartFromBeginning && forcedVersion == null) {
            (BackgroundPlaybackSession.cached(reopenRoute).takeIf {
                BackgroundPlaybackSession.snapshot.value.active && BackgroundPlaybackSession.snapshot.value.status.error == null
            } as? PlayerUiState.Ready)?.takeIf {
                it.sourceAccessIdentity == playbackAvailability.mediaIdentity(ratingKey) && playbackAvailability.isMediaVerified(it.sourceRatingKey)
            }?.let {
                savedResumeRequest.skip()
                _uiState.value = it.copy(playbackBackendKey = BackgroundPlaybackSession.snapshot.value.backend)
                if (it.successorsLoading) {
                    val item = mediaRepository.getMetadata(ratingKey).getOrNull()
                    currentCoroutineContext().ensureActive()
                    if (item != null) loadSuccessors(item)
                    else _uiState.update { current ->
                        if (current is PlayerUiState.Ready) current.copy(successorsLoading = false) else current
                    }
                } else {
                    // Reopened while playing: this screen takes the queued next song over again.
                    parentMediaIds = BackgroundPlaybackSession.snapshot.value.metadata?.parentMediaIds ?: parentMediaIds
                    prepareGaplessNext(it.nextAudioTrack)
                }
                return
            }
        } else if (reuseActive && forcedVersion == null && BackgroundPlaybackSession.snapshot.value.metadata?.route == reopenRoute) {
            BackgroundPlaybackSession.stop()
        }
        val expectedOwner = BackgroundPlaybackSession.recoveryOwner()
        fun currentLoad() = mayPublish() && expectedOwner.matches(BackgroundPlaybackSession.recoveryOwner())
        val sourceIdentity = requestSourceIdentity
        if (sourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) {
            _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
            return
        }
        val access = playbackAvailability.checkMedia(ratingKey)
        if (!currentLoad()) return
        if (!access.allowed) {
            _uiState.value = PlayerUiState.Error(accessFailureMessage(access))
            return
        }
        serverAudioFallbackCodec = null
        serverAudioConversionRejected = false
        mediaRepository.getMetadata(ratingKey).fold(
            onSuccess = { item ->
                currentCoroutineContext().ensureActive()
                if (!currentLoad()) return@fold
                if (sourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) {
                    _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
                    return@fold
                }
                if (item == null) {
                    sourceAvailability.notifyBlocked()
                    _uiState.value = PlayerUiState.Error(context.getString(R.string.player_media_not_found))
                    return@fold
                }
                videoScope = loadVideoScope(item)
                currentCoroutineContext().ensureActive()
                if (!currentLoad()) return@fold
                // An explicit version picker click wins over display Auto and codec preference.
                // Match the source after metadata refresh, rather than trusting a shifted list index.
                val stacked = item.mediaVersions.any { it.stackPart != null }
                var selectedVersionIndex = requestedPart?.let { part -> item.mediaVersions.indexOfFirst { it.stackPart == part } }
                    ?: forcedVersion ?: if (explicitVersion) {
                    MediaVersionSelection.explicitIndex(
                        item.mediaVersions, mediaIndex, item.ratingKey,
                        versionSourceKey, versionSourceIndex, versionSourceId,
                    )
                } else if (stacked) {
                    MediaVersionSelection.stackIndex(item.mediaVersions, restartFromBeginning)
                } else displayVersionSelector.selectIndex(item.mediaVersions, mediaIndex)
                var version = item.mediaVersions.getOrNull(selectedVersionIndex)
                if (version == null) {
                    _uiState.value = PlayerUiState.Error(context.getString(R.string.player_version_not_found))
                    return@fold
                }

                var assessment = codecCapabilities.assess(version)
                if (
                    routedAudioOptions().localFallback == "off" &&
                    appPreferences.playbackBackendKey == "media3" &&
                    appPreferences.autoSelectDisplayVersion && forcedVersion == null && !explicitVersion &&
                    !stacked && assessment.audioOnlyFallbackRecommended
                ) {
                    val selectedPixels = version.pixelCount
                    val compatible = item.mediaVersions
                        .mapIndexed { index, candidate -> Triple(index, candidate, codecCapabilities.assess(candidate)) }
                        .filter { (_, _, candidateAssessment) ->
                            candidateAssessment.videoSupported && candidateAssessment.audioSupported
                        }
                        .filter { (_, candidate, _) ->
                            selectedPixels <= 0L || candidate.pixelCount <= 0L || candidate.pixelCount <= selectedPixels
                        }
                        .maxWithOrNull(
                            compareBy<Triple<Int, com.ambient.tv.domain.model.MediaVersion, DeviceCodecCapabilities.Assessment>> {
                                it.second.pixelCount
                            }.thenBy { it.second.bitrateKbps ?: 0 },
                        )
                    if (compatible != null && compatible.first != selectedVersionIndex) {
                        Timber.i(
                            "Media3 version compatibility: replacing version %d (%s/%s) with %d (%s/%s)",
                            selectedVersionIndex,
                            assessment.videoCodec,
                            assessment.audioCodec,
                            compatible.first,
                            compatible.third.videoCodec,
                            compatible.third.audioCodec,
                        )
                        selectedVersionIndex = compatible.first
                        version = compatible.second
                        assessment = compatible.third
                    }
                }

                val playbackRatingKey = version.sourceRatingKey ?: ratingKey
                // Merged titles can select a different physical source after the entry guard.
                val physicalAccess = playbackAvailability.checkMedia(playbackRatingKey)
                if (!currentLoad()) return@fold
                if (!physicalAccess.allowed) {
                    _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
                    return@fold
                }
                if (item.mediaVersions.size > 1) {
                    val check = mediaRepository.checkPlaybackVersion(playbackRatingKey, version.sourceId)
                    currentCoroutineContext().ensureActive()
                    if (!currentLoad()) return@fold
                    if (check.isFailure) {
                        sourceAvailability.notifyBlocked()
                        _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
                        return@fold
                    }
                }
                val playbackMediaIndex = version.sourceMediaIndex
                Timber.i(
                    "Version selection: requested=%d selected=%d display=%s auto=%s sourceKey=%s sourceMedia=%d",
                    mediaIndex,
                    selectedVersionIndex,
                    displayVersionSelector.displayLabel(),
                    appPreferences.autoSelectDisplayVersion,
                    playbackRatingKey,
                    playbackMediaIndex,
                )
                Timber.i(
                    "Codec preflight: video=%s supported=%s hw=%s, audio=%s supported=%s hw=%s",
                    assessment.videoCodec,
                    assessment.videoSupported,
                    assessment.hardwareVideoDecoder,
                    assessment.audioCodec,
                    assessment.audioSupported,
                    assessment.hardwareAudioDecoder,
                )

                // An item switch is a fresh launch. A checkpoint from a prior decoder failure
                // belongs to that retry and must not override the incoming item's saved progress.
                val recoveryPosition = if (restartFromBeginning || transitionToken != null) {
                    BackgroundPlaybackSession.clearRecoveryPosition(reopenRoute, sourceIdentity)
                    null
                } else BackgroundPlaybackSession.recoveryPosition(reopenRoute, sourceIdentity)
                val savedPositionMs = recoveryPosition ?: versionResumeMs ?: if (restartFromBeginning ||
                    (stacked && !version.resumePart)) 0L else savedMediaResumePositionMs(item)
                // Work on the absolute media position before server conversion creates a
                // relative stream timeline. Engine/version reloads retain their exact clock.
                val startPositionMs = savedResumeRequest.position(
                    savedPositionMs,
                    appPreferences.resumeRewindSeconds,
                    eligible = recoveryPosition == null && versionResumeMs == null && !restartFromBeginning && savedPositionMs > 0L &&
                        !audioOnlyPlaybackHint(ratingKey, item.type, version.videoCodec) &&
                        !item.type.equals("photo", ignoreCase = true),
                )
                val route = AudioPassthroughPolicy.probeCached(context)
                val conversionMetadata = PlaybackMetadata(reopenRoute, "", source = titleSource(), mediaId = ratingKey,
                    sourceWidth = version.width, sourceHeight = version.height, videoScope = videoScope)
                val conversionSettings = conversionRestart?.settings ?: TitleVideoSettingsStore.load(context, conversionMetadata)?.audio
                    ?: ResolutionVideoProfileStore.load(context, conversionMetadata)?.audio ?: appPreferences.audioSettings
                val conversionOptions = conversionSettings.currentForRoute(route.profile)
                val conversionSelection = com.ambient.tv.data.local.audioConversionSelection(version.tracks,
                    appPreferences.playbackAudioLanguage, conversionSettings.tracks, conversionRestart?.streamId)
                val preferredAudio = conversionSelection.track
                // Android's MediaCodec inventory is not the codec inventory of libmpv/libVLC.
                // Resolve the original source renderer before requesting any server video conversion.
                val requestedRenderer = TitleVideoSettingsStore.rendererFor(context,
                    conversionMetadata, ResolutionVideoProfileStore.rendererFor(context, version.width,
                        appPreferences.playbackBackendKey)).also { requestedBackendKey = it }
                val sourceVideoProfile = version.tracks.firstOrNull { it.type == MediaTrackType.VIDEO }?.profile
                val audioOnly = audioOnlyPlaybackHint(ratingKey, item.type, version.videoCodec)
                val selectedAudioCodec = preferredAudio?.codec ?: assessment.audioCodec
                val selectedAudioChannels = preferredAudio?.channels ?: version.selectedAudioTrack?.channels
                val selectedAudioSupported = if (selectedAudioCodec == assessment.audioCodec &&
                    selectedAudioChannels == version.selectedAudioTrack?.channels) assessment.audioSupported
                else codecCapabilities.audioSupported(selectedAudioCodec, selectedAudioChannels)
                val originalBackend = resolvedPlaybackBackend(audioOnly, requestedRenderer, selectedAudioCodec,
                    selectedAudioChannels, selectedAudioSupported, version.videoCodec,
                    version.videoDynamicRange, sourceVideoProfile, videoTranscoded = false)
                val av1Dv = RendererCapabilityPolicy.nativeDolbyVisionAllowed(version.videoCodec, version.videoDynamicRange, sourceVideoProfile)
                val directBackend = if (av1Dv && MpvBackendAvailability.isAvailable &&
                    (assessment.videoFallbackRecommended || !assessment.hardwareVideoDecoder) && originalBackend !in setOf("mpv", "vlc")) "mpv"
                else nativeVideoPreflightBackend(requestedRenderer, originalBackend,
                    assessment.videoFallbackRecommended || (!assessment.hardwareVideoDecoder &&
                        RendererCapabilityPolicy.nativeDolbyVisionAllowed(version.videoCodec, version.videoDynamicRange, sourceVideoProfile)),
                    MpvBackendAvailability.isAvailable,
                    RendererCapabilityPolicy.effectiveBackend("mpv", version.videoCodec, version.videoDynamicRange,
                        sourceVideoProfile) == "mpv")
                var plan = when {
                    com.ambient.tv.data.shared.SharedMediaRepository.owns(ratingKey) || com.ambient.tv.x.XKeys.owns(ratingKey) ||
                        com.ambient.tv.data.files.FileKeys.owns(ratingKey) || com.ambient.tv.data.dlna.DlnaKeys.owns(ratingKey) ||
                        com.ambient.tv.data.mymedia.MyMediaKeys.owns(ratingKey) -> PlaybackPlanner.directPlay(version)
                    assessment.videoFallbackRecommended && !av1Dv && directBackend !in setOf("mpv", "vlc") -> {
                        videoFallbackAttempted = true
                        videoFallbackChannels = videoFallbackAudioChannels(conversionOptions, route, preferredAudio?.channels)
                        mediaRepository.getVideoCompatibleStreamUrl(playbackRatingKey, playbackMediaIndex, startPositionMs, videoFallbackChannels)
                            .fold(
                                onSuccess = { PlaybackPlanner.videoFallback(it, assessment.videoCodec) },
                                onFailure = {
                                    Timber.w(it, "Video fallback URL could not be created; trying Direct Play")
                                    PlaybackPlanner.directPlay(version)
                                },
                            )
                    }
                    // Keep the original stream until a specific audio-only recovery is needed.
                    else -> PlaybackPlanner.directPlay(version)
                }

                val conversionRoute = rendererAudioRoute(route, directBackend, conversionOptions.normalized())
                val conversionSourceSupported = serverAudioPreflightSupported(directBackend, selectedAudioSupported,
                    com.ambient.tv.ui.player.audio.localSourceDecoderAvailable(selectedAudioCodec))
                var convertedStreamId: Long? = null
                if (plan?.mode == PlaybackMode.DIRECT_PLAY && supportsServerAudioConversion(playbackRatingKey) &&
                    ((conversionRestart?.wasServerConverted == true && conversionOptions.conversionLocation == "server" && conversionOptions.localFallback != "off") ||
                    shouldConvertAudioOnServer(conversionOptions, selectedAudioCodec,
                        selectedAudioChannels, conversionRoute, conversionSourceSupported, appPreferences.mediaAudioPassthroughEnabled))) {
                    val codec = serverAudioTarget(conversionOptions, conversionRoute, selectedAudioChannels, appPreferences.mediaAudioPassthroughEnabled)
                    val channels = serverAudioChannels(conversionOptions, conversionRoute, selectedAudioChannels, codec)
                    Timber.i("Server audio conversion target=%s channels=%d", codec, channels)
                    val result = mediaRepository.getAudioCompatibleStreamUrl(playbackRatingKey, playbackMediaIndex,
                        startPositionMs, codec, conversionSelection.streamId, channels)
                    if (!currentLoad()) return@fold
                    if (result.isFailure) {
                        // This plan is still the original Direct Play URL. Keep the video/HDR
                        // and the absolute timeline; runtime recovery can try local renderers.
                        serverAudioConversionRejected = true
                        Timber.w(result.exceptionOrNull(), "Server audio conversion refused; keeping Direct Play")
                        postAudioRecoveryNotice(R.string.notice_audio_conversion_failed, failed = true)
                    } else {
                        plan = PlaybackPlanner.audioFallback(result.getOrThrow(), selectedAudioCodec, codec)
                        serverAudioFallbackCodec = codec
                        convertedStreamId = conversionSelection.streamId
                    }
                }

                val selectedPlan = plan
                if (!currentLoad()) return@fold
                _uiState.value = if (selectedPlan != null) {
                    if (selectedPlan.mode == PlaybackMode.DIRECT_PLAY) {
                        mediaRepository.preparePlayback(playbackRatingKey, playbackMediaIndex)
                    }
                    val panelArtwork = PlaybackPanelArtworkResolver.resolve(
                        backdropUrl = item.artUrl,
                        thumbnailUrl = item.thumbUrl,
                        highQualityAssets = performanceProfileResolver.effectiveHighQualityAssets(),
                    )
                    parentMediaIds = listOfNotNull(item.parentRatingKey, item.grandparentRatingKey).distinct()
                    currentCoroutineContext().ensureActive()
                    if (!currentLoad()) return@fold
                    if (sourceIdentity != playbackAvailability.mediaIdentity(ratingKey) ||
                        !playbackAvailability.isMediaVerified(playbackRatingKey)) {
                        _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
                        return@fold
                    }
                    if (transitionToken != null && !BackgroundPlaybackSession.isSourceReplacement(transitionToken)) return
                    itemTransitionToken = null
                    PlayerUiState.Ready(
                        item = item,
                        sourceAccessIdentity = sourceIdentity,
                        streamUrl = selectedPlan.url,
                        playbackMode = selectedPlan.mode,
                        playbackReason = selectedPlan.reason,
                        title = item.title,
                        artworkUrl = item.thumbUrl,
                        posterArtUrl = item.posterArtUrl,
                        panelArtworkUrl = panelArtwork.primaryUrl,
                        panelArtworkFallbackUrls = panelArtwork.fallbackUrls,
                        mediaType = item.type,
                        parentTitle = item.parentTitle,
                        grandparentTitle = item.grandparentTitle,
                        seasonIndex = item.parentIndex,
                        episodeIndex = item.index,
                        year = item.year,
                        imdbId = (item.guids + listOfNotNull(item.guid)).firstNotNullOfOrNull { Regex("""imdb://(tt\d+)""").find(it)?.groupValues?.get(1) },
                        summary = item.summary,
                        tagline = item.tagline,
                        startPositionMs = if (selectedPlan.mode == PlaybackMode.DIRECT_PLAY) startPositionMs else 0L,
                        durationMs = item.durationMs.takeIf { version.stackPart == null },
                        videoCodec = version.videoCodec,
                        videoDynamicRange = version.videoDynamicRange,
                        videoBitDepth = version.tracks.firstOrNull { it.type == MediaTrackType.VIDEO }?.bitDepth,
                        videoProfile = version.tracks.firstOrNull { it.type == MediaTrackType.VIDEO }?.profile,
                        audioCodec = serverAudioFallbackCodec ?: assessment.audioCodec,
                        serverAudioStreamId = convertedStreamId,
                        serverAudioConversionCodec = serverAudioFallbackCodec,
                        container = version.container,
                        sourceBitrateKbps = version.bitrateKbps,
                        audioTracks = version.tracks.filter { it.type == MediaTrackType.AUDIO },
                        subtitleTracks = version.tracks.filter { it.type == MediaTrackType.SUBTITLE },
                        hardwareVideoDecoder = assessment.hardwareVideoDecoder,
                        hardwareAudioDecoder = assessment.hardwareAudioDecoder,
                        timelineOffsetMs = if (selectedPlan.mode == PlaybackMode.DIRECT_PLAY) 0L else startPositionMs,
                        successorsLoading = true,
                        requestedRatingKey = ratingKey,
                        playbackRoute = reopenRoute,
                        nextEpisode = null,
                        nextCollectionItem = null,
                        nextAudioTrack = null,
                        preferredAudioLanguage = appPreferences.playbackAudioLanguage,
                        preferredSubtitleLanguage = appPreferences.preferredSubtitleLanguage,
                        subtitlesEnabled = appPreferences.subtitlesEnabled,
                        forcedSubtitlesEnabled = appPreferences.forcedSubtitlesEnabled,
                        sourceRatingKey = playbackRatingKey,
                        sourceMediaIndex = playbackMediaIndex,
                        selectedVersionIndex = selectedVersionIndex,
                        autoVersionSelection = forcedVersion == null && !explicitVersion && appPreferences.autoSelectDisplayVersion,
                        companionVersions = item.mediaVersions.mapIndexed { index, v -> index.toString() to listOfNotNull(v.resolution, v.videoCodec, v.audioCodec, v.bitrateKbps?.let { "$it kb/s" }).joinToString(" · ").ifBlank { "${index + 1}" } },
                        streamHeaders = streamHeaders(),
                        playbackBackendKey = if (selectedPlan.mode == PlaybackMode.DIRECT_PLAY) directBackend
                        else resolvedPlaybackBackend(
                            audioOnly = audioOnly,
                            requested = if (selectedPlan.mode == PlaybackMode.DIRECT_STREAM && directBackend == "mpv") "mpv" else requestedRenderer,
                            audioCodec = serverAudioFallbackCodec ?: assessment.audioCodec,
                            audioChannels = version.selectedAudioTrack?.channels,
                            media3CanDecode = serverAudioFallbackCodec != null || assessment.audioSupported,
                            videoCodec = version.videoCodec,
                            dynamicRange = version.videoDynamicRange,
                            videoProfile = sourceVideoProfile,
                            videoTranscoded = selectedPlan.mode == PlaybackMode.TRANSCODE,
                        ),
                        seekJumpMs = appPreferences.bigSeekJumpSeconds * 1000L,
                        audioVisualizerModeKey = appPreferences.audioVisualizerModeKey,
                        audioPassthroughEnabled = serverAudioTargetIsEncoded(serverAudioFallbackCodec) || appPreferences.mediaAudioPassthroughEnabled,
                        projectmPresetIntervalSeconds = appPreferences.projectmPresetIntervalSeconds,
                        projectmTransitionSeconds = appPreferences.projectmTransitionSeconds,
                        projectmQualityKey = appPreferences.projectmQualityKey,
                        projectmPresetCategoryKey = appPreferences.projectmPresetCategoryKey,
                        sourceAspectRatioHint = sourceAspectRatioHint(version.width, version.height),
                        sourceWidth = version.width?.takeIf { it > 0 },
                        sourceHeight = version.height?.takeIf { it > 0 },
                    )
                } else {
                    PlayerUiState.Error(context.getString(R.string.player_no_playable_url))
                }
                if (_uiState.value is PlayerUiState.Ready) loadSuccessors(item)
            },
            onFailure = { error ->
                currentCoroutineContext().ensureActive()
                if (!currentLoad()) return@fold
                sourceAvailability.notifyBlocked()
                _uiState.value = PlayerUiState.Error(error.message ?: context.getString(R.string.player_load_failed))
            },
        )
    }

    /** Next-up metadata must not delay opening the actual stream. */
    private fun loadSuccessors(item: MediaItem) {
        successorsJob?.cancel()
        val ratingKey = ratingKey
        successorsJob = viewModelScope.launch {
            val neighbors = when {
                item.type == "episode" -> mediaRepository.getEpisodeNeighbors(ratingKey).getOrNull()
                item.type == "movie" && collectionId != null && !FolderVideoQueue.owns(collectionId) -> VideoNeighbors.collection(
                    mediaRepository.getItemsByCollection(collectionId).getOrDefault(emptyList()), ratingKey, collectionSort,
                )
                else -> null
            }
            val nextAudioTrack = if (item.type in setOf("track", "audio")) {
                mediaRepository.getNextTrack(ratingKey).getOrNull()
            } else null
            currentCoroutineContext().ensureActive()
            if (this@PlayerViewModel.ratingKey != ratingKey) return@launch
            _uiState.update { current ->
                if (current is PlayerUiState.Ready && current.requestedRatingKey == ratingKey) current.copy(
                    successorsLoading = false,
                    previousVideoKey = neighbors?.previousKey?.takeUnless { it == ratingKey || it.isBlank() },
                    nextEpisode = neighbors?.next?.takeIf { item.type == "episode" },
                    nextCollectionItem = neighbors?.next?.takeIf { item.type == "movie" && current.nextStackPart == null },
                    nextAudioTrack = nextAudioTrack,
                ) else current
            }
            prepareGaplessNext(nextAudioTrack)
        }
    }

    /** The next song, resolved ahead so Media3 can queue it and play on without a gap. */
    data class GaplessNext(val ratingKey: String, val streamUrl: String, internal val state: PlayerUiState.Ready, internal val item: MediaItem)


    init {
        viewModelScope.launch {
            playbackAvailability.changes.collect {
                cancelStaleRecovery()
                if (_gaplessNext.value?.let { !playbackAvailability.isMediaVerified(it.state.sourceRatingKey) } == true)
                    clearGaplessNext()
            }
        }
    }

    private fun clearGaplessNext() {
        gaplessJob?.cancel()
        gaplessJob = null
        _gaplessNext.value = null
        Media3GaplessQueue.clear()
    }

    private fun prepareGaplessNext(next: MediaItem?) {
        clearGaplessNext()
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (next == null) return
        val expected = current.requestedRatingKey
        gaplessJob = viewModelScope.launch {
            val prepared = resolveGaplessNext(current, next) ?: return@launch
            currentCoroutineContext().ensureActive()
            val now = _uiState.value as? PlayerUiState.Ready ?: return@launch
            if (now.requestedRatingKey != expected) return@launch
            _gaplessNext.value = prepared
            queueGaplessNext(now.playbackRoute ?: reopenRoute, prepared)
        }
    }

    /** The screen's engine is ready: queue a song prepared before the engine existed. */
    fun queuePreparedGaplessNext() {
        val prepared = _gaplessNext.value ?: return
        val now = _uiState.value as? PlayerUiState.Ready ?: return
        queueGaplessNext(now.playbackRoute ?: reopenRoute, prepared)
    }

    /** Hands the prepared song to the running Media3 engine, which keeps it while minimized. */
    private fun queueGaplessNext(fromRoute: String, prepared: GaplessNext) {
        if (!playbackAvailability.isMediaVerified(prepared.state.sourceRatingKey)) return
        val player = (BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)?.player ?: return
        val parents = gaplessParents(prepared.item)
        Media3GaplessQueue.offer(player, GaplessQueue.Entry(
            ratingKey = prepared.ratingKey,
            streamUrl = prepared.streamUrl,
            fromRoute = fromRoute,
            metadata = metadata(prepared.state, parents),
            continuation = { continueGaplessWithoutScreen(prepared, parents) },
            canStart = { prepared.state.sourceAccessIdentity == playbackAvailability.mediaIdentity(prepared.ratingKey) &&
                playbackAvailability.isMediaVerified(prepared.state.sourceRatingKey) },
        ))
    }

    private fun gaplessParents(item: MediaItem): List<String> =
        listOfNotNull(item.parentRatingKey, item.grandparentRatingKey).distinct()

    /**
     * The engine played on to [adopted] without the player screen (minimized or in the background).
     * Fills in its successor for the notification and the reopened player, and queues that song.
     * Runs outside viewModelScope: this ViewModel may already be gone. Uses only app singletons
     * and the stored state, never this ViewModel's per-item fields.
     */
    private suspend fun continueGaplessWithoutScreen(adopted: GaplessNext, parents: List<String>) {
        val route = adopted.state.playbackRoute ?: return
        mediaRepository.preparePlayback(adopted.state.sourceRatingKey, adopted.state.sourceMediaIndex)
        val next = mediaRepository.getNextTrack(adopted.ratingKey).getOrNull()
        currentCoroutineContext().ensureActive()
        if (BackgroundPlaybackSession.snapshot.value.metadata?.route != route) return
        val state = adopted.state.copy(successorsLoading = false, nextAudioTrack = next)
        BackgroundPlaybackSession.updateMetadata(metadata(state, parents))
        val prepared = next?.let { resolveGaplessNext(state, it) } ?: return
        currentCoroutineContext().ensureActive()
        if (BackgroundPlaybackSession.snapshot.value.metadata?.route != route) return
        if (!playbackAvailability.isMediaVerified(prepared.state.sourceRatingKey)) return
        val player = (BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)?.player ?: return
        val nextParents = gaplessParents(prepared.item)
        Media3GaplessQueue.offer(player, GaplessQueue.Entry(
            ratingKey = prepared.ratingKey,
            streamUrl = prepared.streamUrl,
            fromRoute = route,
            metadata = metadata(prepared.state, nextParents),
            continuation = { continueGaplessWithoutScreen(prepared, nextParents) },
            canStart = { prepared.state.sourceAccessIdentity == playbackAvailability.mediaIdentity(prepared.ratingKey) &&
                playbackAvailability.isMediaVerified(prepared.state.sourceRatingKey) },
        ))
    }

    /**
     * Only the plain case is prepared: a song played directly by Media3, followed by a song from
     * the same source that Media3 can also play directly. Anything else (server conversion,
     * multichannel, another renderer) keeps the normal item change.
     */
    private suspend fun resolveGaplessNext(current: PlayerUiState.Ready, next: MediaItem): GaplessNext? {
        if (!appPreferences.gaplessMusicEnabled) return null
        val onMedia3 = com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(current.playbackBackendKey) ==
            com.ambient.tv.ui.player.backend.PlaybackBackend.MEDIA3
        if (!gaplessEligible(current.mediaType, current.playbackMode, onMedia3, current.serverAudioConversionCodec)) return null
        if (titleSource(next.ratingKey) != titleSource(current.requestedRatingKey)) return null
        val identity = playbackAvailability.mediaIdentity(next.ratingKey)
        if (!playbackAvailability.media(next.ratingKey)) return null
        val item = mediaRepository.getMetadata(next.ratingKey).getOrNull() ?: return null
        if (!item.type.equals("track", true) && !item.type.equals("audio", true)) return null
        val versionIndex = displayVersionSelector.selectIndex(item.mediaVersions, 0)
        val version = item.mediaVersions.getOrNull(versionIndex) ?: return null
        val assessment = codecCapabilities.assess(version)
        val audio = version.selectedAudioTrack
        if (!assessment.audioSupported || (audio?.channels ?: 2) > 2) return null
        val route = AudioPassthroughPolicy.probeCached(context)
        if (shouldConvertAudioOnServer(appPreferences.audioSettings.currentForRoute(route.profile),
                audio?.codec ?: assessment.audioCodec, audio?.channels, route, assessment.audioSupported)) return null
        val plan = PlaybackPlanner.directPlay(version)?.takeIf { it.mode == PlaybackMode.DIRECT_PLAY } ?: return null
        currentCoroutineContext().ensureActive()
        val now = current
        val panelArtwork = PlaybackPanelArtworkResolver.resolve(
            backdropUrl = item.artUrl,
            thumbnailUrl = item.thumbUrl,
            highQualityAssets = performanceProfileResolver.effectiveHighQualityAssets(),
        )
        val sourceKey = version.sourceRatingKey ?: next.ratingKey
        if (!playbackAvailability.media(sourceKey)) return null
        if (identity != playbackAvailability.mediaIdentity(next.ratingKey)) return null
        val state = now.copy(
            item = item,
            sourceAccessIdentity = identity,
            streamUrl = plan.url,
            playbackReason = plan.reason,
            title = item.title,
            artworkUrl = item.thumbUrl,
            posterArtUrl = item.posterArtUrl,
            panelArtworkUrl = panelArtwork.primaryUrl,
            panelArtworkFallbackUrls = panelArtwork.fallbackUrls,
            mediaType = item.type,
            parentTitle = item.parentTitle,
            grandparentTitle = item.grandparentTitle,
            seasonIndex = item.parentIndex,
            episodeIndex = item.index,
            year = item.year,
            imdbId = null,
            summary = item.summary,
            tagline = item.tagline,
            startPositionMs = 0L,
            durationMs = item.durationMs,
            videoCodec = version.videoCodec,
            videoDynamicRange = version.videoDynamicRange,
            videoBitDepth = null,
            videoProfile = null,
            audioCodec = assessment.audioCodec,
            container = version.container,
            sourceBitrateKbps = version.bitrateKbps,
            audioTracks = version.tracks.filter { it.type == MediaTrackType.AUDIO },
            subtitleTracks = emptyList(),
            hardwareAudioDecoder = assessment.hardwareAudioDecoder,
            timelineOffsetMs = 0L,
            nextEpisode = null,
            nextCollectionItem = null,
            nextAudioTrack = null,
            sourceRatingKey = sourceKey,
            sourceMediaIndex = version.sourceMediaIndex,
            selectedVersionIndex = versionIndex,
            companionVersions = emptyList(),
            timelineSeekMs = null,
            requestedRatingKey = next.ratingKey,
            serverAudioStreamId = null,
            serverAudioConversionCodec = null,
            playbackRoute = com.ambient.tv.ui.navigation.Destinations.player(next.ratingKey, 0,
                collectionId = collectionId, collectionSort = collectionSort),
            successorsLoading = true,
            engineStreamUrl = now.playerStreamUrl,
            engineStartPositionMs = now.playerStartPositionMs,
        )
        return GaplessNext(next.ratingKey, plan.url, state, item)
    }

    /**
     * Media3 moved on to the queued song by itself: the player state follows without touching
     * the engine. False when the song is not the prepared one (the caller then plays it normally).
     */
    fun adoptGaplessNext(nextRatingKey: String): Boolean {
        val prepared = _gaplessNext.value?.takeIf { it.ratingKey == nextRatingKey } ?: return false
        if (!playbackAvailability.isMediaVerified(prepared.state.sourceRatingKey)) {
            clearGaplessNext()
            return false
        }
        val current = _uiState.value as? PlayerUiState.Ready ?: return false
        if (changingItem) return false
        val fromRoute = current.playbackRoute ?: reopenRoute
        cancelServerAudioFallback()
        cancelRecovery()
        clearGaplessNext()
        successorsJob?.cancel()
        timelineSeekJob?.cancel()
        ratingKey = nextRatingKey
        requestSourceIdentity = playbackAvailability.mediaIdentity(nextRatingKey)
        mediaIndex = 0
        restartFromBeginning = false
        savedResumeRequest.skip()
        savedStateHandle["ratingKey"] = nextRatingKey
        savedStateHandle["mediaIndex"] = "0"
        savedStateHandle["restart"] = false
        forcedVersion = null
        versionResumeMs = null
        conversionRestart = null
        restoreConversionSettings = false
        audioFallbackBackends.clear()
        serverAudioFallbackCodec = null
        serverAudioConversionRejected = false
        serverUnreachableRetryAttempted = false
        videoFallbackAttempted = false
        localDvFallbackBackends.clear()
        lastReadyForAudioRecovery = null
        parentMediaIds = gaplessParents(prepared.item)
        val state = prepared.state
        if (!BackgroundPlaybackSession.continueWithNextItem(fromRoute, metadata(state))) return false
        _uiState.value = state
        mediaRepository.preparePlayback(state.sourceRatingKey, state.sourceMediaIndex)
        loadSuccessors(prepared.item)
        return true
    }

    private fun routedAudioOptions(): com.ambient.tv.data.local.AudioOptions =
        appPreferences.audioSettings.currentForRoute(AudioPassthroughPolicy.probeCached(context).profile)

    private fun supportsServerAudioConversion(id: String): Boolean =
        !com.ambient.tv.data.shared.SharedMediaRepository.owns(id) && !com.ambient.tv.x.XKeys.owns(id) &&
            !com.ambient.tv.data.files.FileKeys.owns(id) && !com.ambient.tv.data.dlna.DlnaKeys.owns(id) &&
            !com.ambient.tv.data.mymedia.MyMediaKeys.owns(id)

    private fun activeAudioOptions(): com.ambient.tv.data.local.AudioOptions = when (val handle = BackgroundPlaybackSession.activeHandle()) {
        is Media3PlaybackHandle -> Media3AudioProcessing.session(handle.player)?.options
        is com.ambient.tv.ui.player.backend.MpvPlaybackController -> handle.audioSession.options
        is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.audioSession.options
        else -> null
    } ?: routedAudioOptions()

    private fun activeAudioSession(): AudioSession? = when (val handle = BackgroundPlaybackSession.activeHandle()) {
        is Media3PlaybackHandle -> Media3AudioProcessing.session(handle.player)
        is com.ambient.tv.ui.player.backend.MpvPlaybackController -> handle.audioSession
        is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.audioSession
        else -> null
    }

    /** The active profile limited by what failed in this playback (stereo retry, rejected forced channels). */
    private fun activeConversionOptions(): com.ambient.tv.data.local.AudioOptions =
        activeAudioSession()?.let { serverConversionOptions(it.options, it.forceStereoPcm, it.forcedChannelsFailed) }
            ?: routedAudioOptions()

    /** Use the active renderer's transport capability, not a generic compressed-format probe. */
    private fun activeServerConversionRoute(current: PlayerUiState.Ready): AudioRouteCapabilities {
        val session = activeAudioSession()
        return rendererAudioRoute(session?.effectiveRoute ?: AudioPassthroughPolicy.probeCached(context),
            session?.backend ?: current.playbackBackendKey, activeConversionOptions().normalized())
    }

    /** Audio width of the current H.264/AAC video fallback; reused when a seek re-requests it. */
    private var videoFallbackChannels = 2

    fun serverAudioSelectionEnabled(): Boolean = (_uiState.value as? PlayerUiState.Ready)?.let {
        supportsServerAudioConversion(it.sourceRatingKey) && activeAudioOptions().conversionLocation == "server"
    } == true

    fun requestServerAudioTrack(streamId: Long, positionMs: Long) {
        if (changingItem) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        val track = current.audioTracks.firstOrNull { it.id == streamId } ?: return
        if (!supportsServerAudioConversion(current.sourceRatingKey)) return
        startServerAudioFallback(current, positionMs,
            serverAudioTarget(activeConversionOptions(), activeServerConversionRoute(current), track.channels, appPreferences.mediaAudioPassthroughEnabled, activeAudioSession()?.codecRejects?.snapshot().orEmpty()), streamId,
            sourceChannels = track.channels)
    }

    fun restoreReloadedAudio(session: AudioSession) {
        if (!restoreConversionSettings) return
        conversionRestart?.restore(session)
        restoreConversionSettings = false
    }

    fun mpvAudioAllowed(state: PlayerUiState.Ready): Boolean =
        RendererCapabilityPolicy.effectiveBackend("mpv", state.videoCodec, state.videoDynamicRange,
            state.videoProfile, state.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            videoTranscoded = state.playbackMode == PlaybackMode.TRANSCODE) == "mpv"

    fun audioConversionLocationChanged(session: AudioSession, positionMs: Long): Boolean {
        val current = _uiState.value as? PlayerUiState.Ready ?: return false
        if (changingItem || !supportsServerAudioConversion(current.sourceRatingKey)) return false
        cancelServerAudioFallback()
        cancelRecovery()
        val restart = session.conversionRestart(current.serverAudioStreamId ?: conversionRestart?.streamId,
            positionMs, current.timelineOffsetMs, current.serverAudioConversionCodec != null)
        resetVideoRecovery()
        conversionRestart = restart
        restoreConversionSettings = true
        // Re-open the original media version at the absolute position. This also leaves a
        // previous server-converted URL when switching back to local conversion.
        versionResumeMs = restart.absolutePositionMs
        BackgroundPlaybackSession.stop()
        playbackLoadJob?.cancel()
        _uiState.value = PlayerUiState.Loading
        playbackLoadJob = viewModelScope.launch { loadPlayback() }
        return true
    }

    private fun postAudioRecoveryNotice(message: Int, failed: Boolean = false) {
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "playback:audio-conversion", message = message, kind = NoticeKind.PLAYBACK,
            phase = if (failed) com.ambient.tv.notifications.NoticePhase.ERROR else com.ambient.tv.notifications.NoticePhase.INFO,
            interruptPlayback = false,
        ))
    }

    /** Renderer preference does not prevent local audio recovery; video safeguards still apply. */
    private fun resolvedPlaybackBackend(
        audioOnly: Boolean,
        requested: String,
        audioCodec: String?,
        audioChannels: Int?,
        media3CanDecode: Boolean,
        videoCodec: String?,
        dynamicRange: String?,
        videoProfile: String?,
        videoTranscoded: Boolean,
    ): String {
        val route = runCatching {
            AudioPassthroughPolicy.probeCached(context).copy(mpvAvailable = MpvBackendAvailability.isAvailable)
        }.getOrDefault(AudioRouteCapabilities(mpvAvailable = MpvBackendAvailability.isAvailable))
        val permittedRoute = route.copy(mpvAvailable = route.mpvAvailable &&
            RendererCapabilityPolicy.effectiveBackend("mpv", videoCodec, dynamicRange, videoProfile,
                videoTranscoded = videoTranscoded) == "mpv")
        val audioPlan = planAudioOutput(
            options = appPreferences.audioSettings.currentForRoute(route.profile).let {
                if (audioOnly) it.copy(output = "pcm", localFallback = "pcm", localAc3 = false) else it
            },
            sourceCodec = audioCodec,
            route = permittedRoute,
            backend = requested,
            sourcePassthrough = appPreferences.mediaAudioPassthroughEnabled,
            media3CanDecode = media3CanDecode,
            sourceChannels = audioChannels,
            media3LocalAvailable = com.ambient.tv.ui.player.audio.localSourceDecoderAvailable(audioCodec),
            media3LocalEncoderAvailable = com.ambient.tv.ui.player.audio.LocalAudioBridge.canEncodeAc3(),
        )
        val resolved = when {
            requested in setOf("auto", "media3") &&
                com.ambient.tv.ui.player.audio.localSourceDecoderAvailable(audioCodec) -> requested
            // DTS-HD → DTS core needs no native library; Media3 strips the extension itself.
            requested in setOf("auto", "media3") && audioPlan.mode == AudioOutputMode.DTS_CORE -> requested
            audioPlan.needsMpv && MpvBackendAvailability.isAvailable -> "mpv"
            audioPlan.mode == AudioOutputMode.PCM && !media3CanDecode &&
                requested in setOf("auto", "media3") && appPreferences.audioSettings.currentForRoute(route.profile).localFallback != "off" -> "vlc"
            else -> requested
        }
        Timber.i(
            "Audio plan: mode=%s spdif=%s needsMpv=%s requested=%s resolved=%s",
            audioPlan.mode, audioPlan.spdifCodecs, audioPlan.needsMpv, requested, resolved,
        )
        val toneMapped = RendererCapabilityPolicy.hdrOnSdrDisplayBackend(
            resolved,
            source = HdrSupport.sourceStandard(videoCodec, dynamicRange),
            displayStandards = runCatching { HdrSupport.displayStandards(context) }.getOrDefault(emptySet()),
            mpvAvailable = MpvBackendAvailability.isAvailable,
            audioOnly = audioOnly,
            videoTranscoded = videoTranscoded,
        )
        if (toneMapped != resolved) Timber.i("HDR source on an SDR display: %s -> %s for tone mapping", resolved, toneMapped)
        return RendererCapabilityPolicy.effectiveBackend(toneMapped, videoCodec, dynamicRange, videoProfile,
            videoTranscoded = videoTranscoded)
            .let { if ((it == "mpv" && !MpvBackendAvailability.isAvailable) || (it == "vlc" && !com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable)) "media3" else it }
    }

    fun followAudioPlan(positionMs: Long) {
        if (routedAudioOptions().localFallback == "off" || !MpvBackendAvailability.isAvailable) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (!mpvAudioAllowed(current)) return
        if (current.playbackBackendKey == "mpv" || "mpv" in audioFallbackBackends) return
        val handle = BackgroundPlaybackSession.activeHandle()
        if (BackgroundPlaybackSession.snapshot.value.metadata?.route != (current.playbackRoute ?: reopenRoute)) return
        val plan = when (handle) {
            is Media3PlaybackHandle -> Media3AudioProcessing.session(handle.player)?.outputPlan()
            is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.audioSession.outputPlan()
            else -> null
        }
        if (plan?.needsMpv != true || !BackgroundPlaybackSession.tryAudioRedirect(handle, current.streamUrl)) return
        switchPlaybackBackend("mpv", positionMs, makeGlobal = false, persistForTitle = false)
        if (plan.mode == AudioOutputMode.LOCAL_AC3) postAudioRecoveryNotice(R.string.notice_audio_local_ac3_conversion)
    }

    private fun plexStreamHeaders(): Map<String, String> = buildMap {
        put("X-Plex-Client-Identifier", appPreferences.clientIdentifier)
        put("X-Plex-Product", com.ambient.tv.branding.AppBrand.name)
        put("X-Plex-Version", BuildConfig.VERSION_NAME)
        put("X-Plex-Platform", "Android TV")
        put("X-Plex-Device", "Android TV")
        // Keep auth in both places: Plex part URLs already carry X-Plex-Token as a query
        // parameter, while a header survives redirects/proxies that may drop the query.
        tokenStore.token?.takeIf { it.isNotBlank() }?.let { put("X-Plex-Token", it) }
    }

    private fun streamHeaders(): Map<String, String> = if (!usesProviderStreamHeaders(ratingKey)) emptyMap() else if (EmbyBackend.owns(ratingKey) || JellyfinBackend.owns(ratingKey)) {
        buildMap {
            val token = if (EmbyBackend.owns(ratingKey)) tokenStore.embyToken else tokenStore.jellyfinToken
            val auth = buildString {
                append("MediaBrowser Client=\"${com.ambient.tv.branding.AppBrand.name}\", Device=\"Android TV\", DeviceId=\"")
                append(appPreferences.clientIdentifier)
                append("\", Version=\"").append(BuildConfig.VERSION_NAME).append('"')
                if (!token.isNullOrBlank()) append(", Token=\"").append(token).append('"')
            }
            put("Authorization", auth)
            put("X-Emby-Authorization", auth)
            if (!token.isNullOrBlank()) put("X-Emby-Token", token)
        }
    } else plexStreamHeaders()

    private var timelineSeekJob: kotlinx.coroutines.Job? = null
    fun canResumeSeekViaSource(): Boolean = (_uiState.value as? PlayerUiState.Ready)?.let {
        it.playbackMode == PlaybackMode.TRANSCODE ||
            it.playbackMode == PlaybackMode.DIRECT_STREAM && serverAudioFallbackCodec != null
    } == true

    fun seekTimeline(positionMs: Long) {
        BackgroundPlaybackSession.userSeek()
        seekTimelineInternal(positionMs, forResume = false, onComplete = null)
    }

    fun seekTimelineForResume(positionMs: Long, stillCurrent: () -> Boolean, onComplete: (Boolean) -> Unit) {
        seekTimelineInternal(positionMs, forResume = true, onComplete = onComplete, stillCurrent = stillCurrent)
    }

    private fun seekTimelineInternal(positionMs: Long, forResume: Boolean, onComplete: ((Boolean) -> Unit)?, stillCurrent: () -> Boolean = { true }) {
        if (changingItem || !stillCurrent()) { onComplete?.invoke(false); return }
        val current = _uiState.value as? PlayerUiState.Ready ?: run { onComplete?.invoke(false); return }
        val target = positionMs.coerceIn(0L, current.durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (timelineSeekJob != null && timelineSeekJob === serverAudioJob) cancelServerAudioFallback()
        timelineSeekJob?.cancel()
        val vlcCannotSeekTranscode = current.playbackMode == PlaybackMode.TRANSCODE &&
            (BackgroundPlaybackSession.activeHandle() as? com.ambient.tv.ui.player.backend.VlcPlaybackController)
                ?.canSeekNow() == false
        val canSeekDirectly = !forResume || BackgroundPlaybackSession.activeHandle()?.canSeekNow() == true
        if (target >= current.timelineOffsetMs && !vlcCannotSeekTranscode && canSeekDirectly) {
            if (forResume) {
                // Automatic rewind must not look like another user seek and cancel its owner.
                val handle = BackgroundPlaybackSession.activeHandle()
                val applied = handle != null && runCatching {
                    handle.seekTo(target - current.timelineOffsetMs)
                    BackgroundPlaybackSession.tick()
                }.isSuccess
                onComplete?.invoke(applied)
            } else {
                BackgroundPlaybackSession.seekTo(target - current.timelineOffsetMs)
            }
            return
        }
        if (current.playbackMode == PlaybackMode.DIRECT_STREAM && serverAudioFallbackCodec != null) {
            timelineSeekJob = startServerAudioFallback(current, target - current.timelineOffsetMs,
                serverAudioFallbackCodec!!,
                sourceChannels = current.audioTracks.firstOrNull { it.id == current.serverAudioStreamId }?.channels,
                onComplete = onComplete, stillCurrent = stillCurrent)
            return
        }
        if (current.playbackMode != PlaybackMode.TRANSCODE) { onComplete?.invoke(false); return }
        timelineSeekJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            var applied = false
            try {
                val result = suspendResult {
                    mediaRepository.getVideoCompatibleStreamUrl(current.sourceRatingKey, current.sourceMediaIndex, target, videoFallbackChannels).getOrThrow()
                }
                result.onSuccess { url ->
                    currentCoroutineContext().ensureActive()
                    val latest = _uiState.value as? PlayerUiState.Ready ?: return@onSuccess
                    if (!stillCurrent() || latest.streamUrl != current.streamUrl || changingItem ||
                        forResume && latest.playbackBackendKey != current.playbackBackendKey) return@onSuccess
                    if (forResume) BackgroundPlaybackSession.beginSourceReplacement(playWhenReadyOverride = true)
                    _uiState.value = latest.copy(streamUrl = url, runtimeHdrStandard = null, runtimeHdrKnown = false, startPositionMs = 0L, timelineOffsetMs = target,
                        timelineSeekToken = latest.timelineSeekToken + 1, timelineSeekMs = target)
                    applied = true
                }.onFailure {
                    if (!stillCurrent()) return@onFailure
                    Timber.w(it, "Chapter seek could not restart compatibility stream")
                    notifyResult("playback:seek", success = false, kind = NoticeKind.PLAYBACK, failureMessage = R.string.player_seek_failed)
                }
            } finally {
                onComplete?.invoke(applied)
            }
        }
    }

    fun requestAudioFallback(positionMs: Long, cause: String) {
        if (changingItem || serverAudioFallbackInFlight) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (shouldAttemptServerAudioRecovery(activeAudioOptions(), supportsServerAudioConversion(current.sourceRatingKey),
                serverAudioFallbackCodec != null, serverAudioConversionRejected)) {
            val selection = com.ambient.tv.data.local.audioConversionSelection(current.audioTracks,
                current.preferredAudioLanguage, activeAudioSession()?.settings?.tracks ?: appPreferences.audioSettings.tracks,
                current.serverAudioStreamId)
            startServerAudioFallback(current, positionMs,
                serverAudioTarget(activeConversionOptions(), activeServerConversionRoute(current), selection.track?.channels, appPreferences.mediaAudioPassthroughEnabled, activeAudioSession()?.codecRejects?.snapshot().orEmpty()), selection.streamId,
                sourceChannels = selection.track?.channels)
            return
        }
        val active = if (current.playbackBackendKey == "auto") "media3" else current.playbackBackendKey
        audioFallbackBackends.add(active)
        val localBackend = if (serverAudioFallbackCodec != null && current.playbackMode == PlaybackMode.DIRECT_STREAM) null else LocalAudioFallbackPolicy.nextBackend(
            active, audioFallbackBackends + localDvFallbackBackends, MpvBackendAvailability.isAvailable,
            vlcAvailable = com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable,
            enabled = routedAudioOptions().localFallback != "off",
            videoCodec = current.videoCodec, dynamicRange = current.videoDynamicRange, videoProfile = current.videoProfile,
            detectedDolbyVision = current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            videoTranscoded = current.playbackMode == PlaybackMode.TRANSCODE,
        )
        if (localBackend == null) {
            Timber.w("Local audio recovery exhausted: %s", cause)
            if (!serverAudioFallbackInFlight) {
                lastReadyForAudioRecovery = current
                lastAudioRecoveryPositionMs = positionMs
                _uiState.value = PlayerUiState.Error(context.getString(
                    when (serverAudioFallbackCodec) {
                        "ac3", "eac3" -> R.string.player_audio_ac3_failed
                        "aac" -> R.string.player_audio_conversion_failed
                        else -> R.string.player_local_audio_failed
                    }))
                postAudioRecoveryNotice(if (serverAudioFallbackCodec == null)
                    R.string.player_local_audio_failed else R.string.notice_audio_conversion_failed, failed = true)
            }
            return
        }
        val sourceCodec = when (val handle = BackgroundPlaybackSession.activeHandle()) {
            is Media3PlaybackHandle -> Media3AudioProcessing.session(handle.player)?.sourceCodec
            is com.ambient.tv.ui.player.backend.MpvPlaybackController -> handle.audioSession.sourceCodec
            is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.audioSession.sourceCodec
            else -> null
        } ?: current.audioCodec
        activeAudioSession()?.codecRejects?.reject(sourceCodec)
        Timber.w("Audio recovery keeps original URL and switches %s to %s: %s", active, localBackend, cause)
        switchPlaybackBackend(localBackend, positionMs, makeGlobal = false, persistForTitle = false)
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            "playback:audio-recovery", R.string.notice_audio_restarting, subject = localBackend.uppercase(), kind = NoticeKind.PLAYBACK,
            interruptPlayback = false,
        ))
    }

    fun canTryAacAudioFallback(): Boolean = serverAudioTargetIsEncoded(serverAudioFallbackCodec) && lastReadyForAudioRecovery != null
    fun isServerAc3FallbackActive(): Boolean = serverAudioTargetIsEncoded(serverAudioFallbackCodec)
    fun isServerAudioFallbackActive(): Boolean = serverAudioFallbackCodec != null

    fun tryAacAudioFallback() {
        if (_uiState.value !is PlayerUiState.Error || !canTryAacAudioFallback()) return
        val ready = lastReadyForAudioRecovery ?: return
        startServerAudioFallback(ready, lastAudioRecoveryPositionMs, "aac",
            sourceChannels = ready.audioTracks.firstOrNull { it.id == ready.serverAudioStreamId }?.channels)
    }

    private fun startServerAudioFallback(
        current: PlayerUiState.Ready, positionMs: Long, codec: String, streamId: Long? = current.serverAudioStreamId,
        sourceChannels: Int? = null,
        onComplete: ((Boolean) -> Unit)? = null,
        stillCurrent: () -> Boolean = { true },
    ): Job? {
        if (!stillCurrent() || serverAudioFallbackInFlight || !supportsServerAudioConversion(current.sourceRatingKey)) {
            onComplete?.invoke(false)
            return null
        }
        val ticket = serverAudioRequests.begin() ?: run { onComplete?.invoke(false); return null }
        val accessIdentity = requestSourceIdentity
        fun ownsRequest(): Boolean = serverAudioRequests.current(ticket) && stillCurrent() &&
            ratingKey == current.requestedRatingKey && !changingItem &&
            accessIdentity == requestSourceIdentity &&
            accessIdentity == playbackAvailability.mediaIdentity(current.requestedRatingKey)
        lastReadyForAudioRecovery = current.copy(serverAudioStreamId = streamId)
        lastAudioRecoveryPositionMs = positionMs
        val absolutePosition = (positionMs + current.timelineOffsetMs).coerceAtLeast(0L)
        // Snapshot the active route/profile before Loading can detach the playback handle.
        val channels = serverAudioChannels(activeConversionOptions(), activeServerConversionRoute(current), sourceChannels, codec)
        // Keep the paused source and its controls during an automatic rewind request. A
        // newer pause/seek can cancel it without leaving the screen stuck in Loading.
        if (onComplete == null) _uiState.value = PlayerUiState.Loading
        postAudioRecoveryNotice(when (codec) {
            "ac3" -> R.string.notice_audio_ac3_conversion
            "eac3" -> R.string.notice_audio_eac3_conversion
            else -> R.string.notice_audio_aac_conversion
        })
        Timber.i("Server audio conversion target=%s channels=%d", codec, channels)
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var applied = false
            try {
                suspendResult {
                    mediaRepository.getAudioCompatibleStreamUrl(current.sourceRatingKey, current.sourceMediaIndex,
                        absolutePosition, codec, streamId, channels).getOrThrow()
                }.fold(
                    onSuccess = { url ->
                        currentCoroutineContext().ensureActive()
                        if (!ownsRequest()) return@fold
                        if (onComplete == null && _uiState.value !is PlayerUiState.Loading) return@fold
                        val latest = if (onComplete != null) {
                            (_uiState.value as? PlayerUiState.Ready)?.takeIf {
                                it.streamUrl == current.streamUrl && it.playbackBackendKey == current.playbackBackendKey
                            } ?: return@fold
                        } else current
                        serverAudioFallbackCodec = codec
                        if (onComplete != null) BackgroundPlaybackSession.beginSourceReplacement(playWhenReadyOverride = true)
                        _uiState.value = latest.copy(
                            streamUrl = url,
                            runtimeHdrStandard = null, runtimeHdrKnown = false,
                            playbackMode = PlaybackMode.DIRECT_STREAM,
                            playbackReason = PlaybackPlanner.audioFallback(url, current.audioCodec, codec).reason,
                            // Audio-only conversion does not change the video codec or its HDR requirements.
                            playbackBackendKey = latest.playbackBackendKey,
                            audioCodec = codec,
                            serverAudioStreamId = streamId,
                            serverAudioConversionCodec = codec,
                            audioPassthroughEnabled = serverAudioTargetIsEncoded(serverAudioFallbackCodec) || appPreferences.mediaAudioPassthroughEnabled,
                            startPositionMs = 0L,
                            timelineOffsetMs = absolutePosition,
                        )
                        applied = true
                    },
                    onFailure = { error ->
                        currentCoroutineContext().ensureActive()
                        if (!ownsRequest()) return@fold
                        if (onComplete == null && _uiState.value !is PlayerUiState.Loading) return@fold
                        Timber.w(error, "Server audio conversion to %s failed", codec)
                        if (onComplete != null) {
                            notifyResult("playback:seek", success = false, kind = NoticeKind.PLAYBACK, failureMessage = R.string.player_seek_failed)
                        } else if (current.playbackMode == PlaybackMode.DIRECT_PLAY && serverAudioFallbackCodec == null) {
                            // Return to the original source and use the bounded local recovery
                            // policy. Do not retry the same rejected server conversion.
                            serverAudioConversionRejected = true
                            serverAudioRequests.finish(ticket)
                            serverAudioJob = null
                            _uiState.value = current
                            postAudioRecoveryNotice(R.string.notice_audio_conversion_failed, failed = true)
                            requestAudioFallback(positionMs, "server audio conversion rejected")
                        } else {
                            serverAudioFallbackCodec = codec
                            _uiState.value = PlayerUiState.Error(context.getString(R.string.player_audio_conversion_failed))
                            postAudioRecoveryNotice(R.string.notice_audio_conversion_failed, failed = true)
                        }
                    },
                )
            } finally {
                if (serverAudioRequests.finish(ticket)) serverAudioJob = null
                onComplete?.invoke(applied)
            }
        }
        serverAudioJob = job
        job.start()
        return job
    }

    fun requestVideoFallback(positionMs: Long, cause: String) {
        if (changingItem) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        Timber.w(Throwable("video fallback caller"), "Video fallback requested backend=%s position=%d cause=%s attempted=%s",
            current.playbackBackendKey, positionMs, cause, videoFallbackAttempted)
        if (videoFallbackJob?.isActive == true) return
        if (tryLocalDolbyVisionFallback(current, positionMs, cause)) return
        if (videoFallbackAttempted || current.playbackMode == PlaybackMode.TRANSCODE) {
            terminalVideoFailure(current, context.getString(R.string.player_video_compatibility_failed))
            return
        }
        videoFallbackAttempted = true
        val absolutePosition = (positionMs + current.timelineOffsetMs).coerceAtLeast(0L)
        val track = current.serverAudioStreamId?.let { id -> current.audioTracks.firstOrNull { it.id == id } }
            ?: com.ambient.tv.data.local.audioTrackForConversion(current.audioTracks,
                current.preferredAudioLanguage, appPreferences.audioSettings.tracks)
        videoFallbackChannels = videoFallbackAudioChannels(activeConversionOptions(),
            AudioPassthroughPolicy.probeCached(context), track?.channels)
        val owner = BackgroundPlaybackSession.recoveryOwner()
        fun latestForFallback(): PlayerUiState.Ready? {
            val latest = _uiState.value as? PlayerUiState.Ready ?: return null
            return latest.takeIf { !changingItem && ratingKey == current.requestedRatingKey &&
                requestSourceIdentity == playbackAvailability.mediaIdentity(ratingKey) &&
                latest.sourceRatingKey == current.sourceRatingKey && latest.sourceMediaIndex == current.sourceMediaIndex &&
                latest.playerStreamUrl == current.playerStreamUrl && latest.playbackBackendKey == current.playbackBackendKey &&
                latest.timelineSeekToken == current.timelineSeekToken && owner.matches(BackgroundPlaybackSession.recoveryOwner()) }
        }
        videoFallbackJob = viewModelScope.launch {
            mediaRepository.getVideoCompatibleStreamUrl(current.sourceRatingKey, current.sourceMediaIndex, absolutePosition, videoFallbackChannels).fold(
                onSuccess = { url ->
                    currentCoroutineContext().ensureActive()
                    val latest = latestForFallback() ?: return@fold
                    Timber.w("Switching to full H.264/AAC compatibility fallback: %s", cause)
                    val fallback = PlaybackPlanner.videoFallback(url, current.videoCodec)
                    com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                        "playback:compatibility", R.string.notice_compatibility_starting, kind = NoticeKind.PLAYBACK,
                        interruptPlayback = false,
                    ))
                    _uiState.value = latest.copy(
                        streamUrl = fallback.url,
                        forceMpvSoftware = false,
                        engineStreamUrl = null, engineStartPositionMs = 0L,
                        runtimeHdrStandard = null, runtimeHdrKnown = false,
                        playbackMode = fallback.mode,
                        playbackReason = "$cause; ${fallback.reason}",
                        startPositionMs = 0L,
                        hardwareVideoDecoder = false,
                        hardwareAudioDecoder = false,
                        timelineOffsetMs = absolutePosition,
                    )
                },
                onFailure = { error ->
                    currentCoroutineContext().ensureActive()
                    if (latestForFallback() == null) return@fold
                    Timber.e(error, "Video fallback failed")
                    switchToVlcOrError(error.message ?: cause)
                },
            )
        }
    }

    /** Renderer the user/title/profile asked for ("auto" when the app chooses). */
    private var requestedBackendKey: String = "auto"
    /** Explicit MPV preference disables heuristic stall switching; confirmed decoder failures may recover. */
    fun mpvExplicitlyRequested(): Boolean = requestedBackendKey == "mpv"

    fun switchPlaybackBackend(
        key: String,
        positionMs: Long,
        makeGlobal: Boolean,
        detectedDolbyVision: Boolean = false,
        persistForTitle: Boolean = true,
    ) {
        if (changingItem) return
        val normalized = key.takeIf { it in setOf("auto", "media3", "vlc", "mpv") } ?: "auto"
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (normalized == "mpv" && !com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable) return
        val dolbyVision = RendererCapabilityPolicy.isDolbyVision(current.videoCodec, current.videoDynamicRange,
            current.videoProfile, detectedDolbyVision || current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            videoTranscoded = current.playbackMode == PlaybackMode.TRANSCODE)
        // Reject an unavailable explicit choice before changing global or title preferences.
        // Recovery still uses the effective-backend policy below without persisting its fallback.
        if ((persistForTitle || makeGlobal) && !RendererAvailability(dolbyVision,
                MpvBackendAvailability.isAvailable,
                RendererCapabilityPolicy.nativeDolbyVisionAllowed(current.videoCodec, current.videoDynamicRange, current.videoProfile,
                    detectedDolbyVision || current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
                    current.playbackMode == PlaybackMode.TRANSCODE),
                dolbyVision10CompatibleBase(current.videoCodec, current.videoDynamicRange, current.videoProfile) != null,
                vlcAvailable = com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable).canSelect(normalized)) return
        if (!persistForTitle && !makeGlobal && normalized == "vlc" && dolbyVision &&
            dolbyVision10CompatibleBase(current.videoCodec, current.videoDynamicRange, current.videoProfile) == null) return
        if (!persistForTitle && !makeGlobal && normalized in localDvFallbackBackends) return
        if (persistForTitle || makeGlobal) resetVideoRecovery() else cancelVideoFallback()
        BackgroundPlaybackSession.cancelResumeRewind()
        if (makeGlobal) appPreferences.playbackBackendKey = normalized
        val requested = (if (normalized == "auto" && !makeGlobal) ResolutionVideoProfileStore.rendererFor(
            context, current.sourceWidth, appPreferences.playbackBackendKey,
        ) else normalized).let { if (it == "mpv" && !MpvBackendAvailability.isAvailable) "media3" else it }
            .also { if (persistForTitle || makeGlobal) requestedBackendKey = it }
        val effective = RendererCapabilityPolicy.effectiveBackend(
            requested = requested,
            videoCodec = current.videoCodec,
            dynamicRange = current.videoDynamicRange,
            videoProfile = current.videoProfile,
            detectedDolbyVision = detectedDolbyVision || current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            videoTranscoded = current.playbackMode == PlaybackMode.TRANSCODE,
        )
        // Recovery is temporary; only an explicit panel choice changes the title preference.
        if (persistForTitle) TitleVideoSettingsStore.rememberRenderer(context,
            PlaybackMetadata(reopenRoute, "", source = titleSource(), mediaId = ratingKey, videoScope = videoScope),
            if (makeGlobal || normalized == "auto") null else effective)
        val dolbyVisionFallbackReason = "Dolby Vision uses the Media3 hardware path"
        val fallbackReason = if (
            effective != requested && dolbyVisionFallbackReason !in current.playbackReason
        ) {
            "${current.playbackReason}; $dolbyVisionFallbackReason"
        } else {
            current.playbackReason
        }
        if ((persistForTitle || makeGlobal) && restoreOriginalForNative(current, effective, positionMs)) return
        val currentEngine = com.ambient.tv.ui.player.backend.PlaybackBackendResolver
            .resolve(current.playbackBackendKey)
        val requestedEngine = com.ambient.tv.ui.player.backend.PlaybackBackendResolver
            .resolve(effective)
        if (currentEngine == requestedEngine) {
            // AUTO and Media3 are the same engine. A Dolby Vision MPV/VLC request is also kept on
            // that engine deliberately. Do not change startPositionMs: it is part of the engine
            // identity and would turn a no-op selection into a needless decoder restart.
            _uiState.value = current.copy(
                playbackBackendKey = effective,
                playbackReason = fallbackReason,
            )
            return
        }
        val authoritativePosition = rendererSwitchPositionMs(
            BackgroundPlaybackSession.currentStatus()?.positionMs,
            positionMs, rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()),
        )
        _uiState.value = current.copy(
            playbackBackendKey = effective,
            startPositionMs = authoritativePosition,
            playbackReason = fallbackReason,
        )
    }

    /** Leaving a server video fallback for a native renderer should reopen the original media,
     * not simply feed the same failed HLS transcode to another decoder. */
    private fun restoreOriginalForNative(current: PlayerUiState.Ready, backend: String, positionMs: Long,
        allowCompatibleDolbyVision: Boolean = false): Boolean {
        if (current.playbackMode != PlaybackMode.TRANSCODE || backend !in setOf("mpv", "vlc")) return false
        if (!playbackAvailability.isMediaVerified(current.sourceRatingKey) ||
            requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) return false
        val version = current.item?.mediaVersions?.getOrNull(current.selectedVersionIndex) ?: return false
        if ((version.sourceRatingKey ?: ratingKey) != current.sourceRatingKey ||
            version.sourceMediaIndex != current.sourceMediaIndex) return false
        val profile = version.tracks.firstOrNull { it.type == MediaTrackType.VIDEO }?.profile
        val assessment = codecCapabilities.assess(version)
        val effective = RendererCapabilityPolicy.effectiveBackend(backend, version.videoCodec, version.videoDynamicRange, profile)
        if (effective != backend && !(allowCompatibleDolbyVision && effective == "media3" &&
                isDolbyVisionProfile10(version.videoCodec, version.videoDynamicRange, profile) && assessment.videoSupported)) return false
        val original = PlaybackPlanner.directPlay(version) ?: return false
        val relativePosition = rendererSwitchPositionMs(BackgroundPlaybackSession.currentStatus()?.positionMs,
            positionMs, rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()))
        mediaRepository.preparePlayback(current.sourceRatingKey, current.sourceMediaIndex)
        serverAudioFallbackCodec = null
        videoFallbackAttempted = true // never loop between the same failed transcode and original
        _uiState.value = current.copy(
            streamUrl = original.url, playbackMode = original.mode, playbackReason = original.reason,
            playbackBackendKey = effective, startPositionMs = (relativePosition + current.timelineOffsetMs).coerceAtLeast(0L),
            timelineOffsetMs = 0L, runtimeHdrStandard = null, runtimeHdrKnown = false,
            audioCodec = assessment.audioCodec, serverAudioStreamId = null, serverAudioConversionCodec = null,
            hardwareVideoDecoder = assessment.hardwareVideoDecoder, hardwareAudioDecoder = assessment.hardwareAudioDecoder,
            audioPassthroughEnabled = appPreferences.mediaAudioPassthroughEnabled,
            engineStreamUrl = null, engineStartPositionMs = 0L,
        )
        return true
    }

    fun applySourceHdrFromRuntime(standard: HdrStandard?) {
        if (changingItem) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (!current.runtimeHdrKnown || current.runtimeHdrStandard != standard)
            _uiState.value = current.copy(runtimeHdrStandard = standard, runtimeHdrKnown = true)
    }

    /** Late source geometry (files/DLNA) can select a class profile after playback has started. */
    fun applyResolutionProfileFromRuntime(width: Int, height: Int, positionMs: Long, detectedDolbyVision: Boolean = false) {
        if (changingItem) return
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if ((current.sourceWidth ?: 0) > 0 && (current.sourceHeight ?: 0) > 0) return
        val key = com.ambient.tv.data.local.VideoResolutionClass.key(width) ?: return
        val profile = appPreferences.resolutionVideoProfiles.let { profiles ->
            com.ambient.tv.data.local.matchingResolutionKey(profiles, key)?.let(profiles::get)
        }
        if (profile == null) {
            _uiState.value = current.copy(sourceWidth = width, sourceHeight = height)
            return
        }
        val title = TitleVideoSettingsStore.load(context,
            PlaybackMetadata(reopenRoute, "", source = titleSource(), mediaId = ratingKey, videoScope = videoScope))
        val preferred = title?.rendererOrDefault(profile.rendererOrDefault(appPreferences.playbackBackendKey))
            ?: profile.rendererOrDefault(appPreferences.playbackBackendKey)
        val effective = RendererCapabilityPolicy.effectiveBackend(
            preferred, current.videoCodec, current.videoDynamicRange, current.videoProfile,
            detectedDolbyVision || current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            videoTranscoded = current.playbackMode == PlaybackMode.TRANSCODE,
        ).let { if (it == "mpv" && !MpvBackendAvailability.isAvailable) "media3" else it }
        val changingEngine = com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(current.playbackBackendKey) !=
            com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(effective)
        _uiState.value = current.copy(
            sourceWidth = width, sourceHeight = height,
            playbackBackendKey = if (changingEngine) effective else current.playbackBackendKey,
            startPositionMs = if (changingEngine) rendererSwitchPositionMs(
                BackgroundPlaybackSession.currentStatus()?.positionMs, positionMs,
                rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()),
            ) else current.startPositionMs,
        )
    }

    fun mpvVideoOutputMode(): String = appPreferences.mpvVideoOutputModeKey

    fun vlcScalingFilter(): String = appPreferences.vlcScalingFilterKey

    /** The UI state changes before Compose replaces the outgoing native controller. */
    fun acceptsPlaybackEvents(backendKey: String, forceSoftware: Boolean? = null): Boolean {
        if (changingItem) return false
        val current = _uiState.value as? PlayerUiState.Ready ?: return false
        if (forceSoftware != null && current.forceMpvSoftware != forceSoftware) return false
        return com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(current.playbackBackendKey) ==
            com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(backendKey)
    }

    fun reportPlaybackError(message: String, cause: Throwable? = null) {
        if (changingItem) return
        // Every engine is refused while a native teardown is unconfirmed: hopping between
        // MPV, Media3 and VLC cannot succeed, so stop at a recoverable error screen.
        if (PlayerOutputRecovery.outputStuck) {
            _uiState.value = PlayerUiState.Error(context.getString(R.string.player_output_stuck))
            return
        }
        val current = _uiState.value as? PlayerUiState.Ready
        if (isPlaybackHeapExhaustion(cause)) {
            val detail = context.getString(R.string.player_out_of_memory)
            if (current != null) terminalVideoFailure(current, detail)
            else _uiState.value = PlayerUiState.Error(detail)
            return
        }
        if (current != null && message.trim() == "MPV: -13" && "mpv" !in localDvFallbackBackends &&
            restoreOriginalForNative(current, "mpv", current.startPositionMs, allowCompatibleDolbyVision = true)) return
        val httpStatus = PlaybackServerUnreachable.httpResponseCode(cause)
        if (current != null && httpStatus != null && httpStatus in 400..499) {
            if (current.playbackMode == PlaybackMode.TRANSCODE && httpStatus in setOf(400, 406, 415, 422) &&
                RendererCapabilityPolicy.nativeDolbyVisionAllowed(current.videoCodec, current.videoDynamicRange, current.videoProfile) &&
                MpvBackendAvailability.isAvailable && "mpv" !in localDvFallbackBackends &&
                restoreOriginalForNative(current, "mpv", current.startPositionMs)) return
            terminalVideoFailure(current, if (current.playbackMode == PlaybackMode.TRANSCODE)
                context.getString(R.string.player_video_compatibility_failed) else message)
            return
        }
        if (PlaybackServerUnreachable.appliesToLocalMedia(ratingKey) &&
            PlaybackServerUnreachable.isNetworkish(cause, message)
        ) {
            handleServerUnreachable(message)
            return
        }
        if (PlaybackServerUnreachable.appliesToLocalMedia(ratingKey) &&
            ambiguousNativePlaybackFailure(message, context.getString(R.string.vlc_playback_error))) {
            probeNativePlaybackFailure(message)
            return
        }
        switchToVlcOrError(message)
    }

    private fun probeNativePlaybackFailure(message: String) {
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        val owner = BackgroundPlaybackSession.recoveryOwner()
        if (!owner.owns(reopenRoute, requestSourceIdentity) || owner.replacingSource ||
            requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) return
        cancelRecovery()
        lastPlaybackReady = current
        BackgroundPlaybackSession.rememberRecoveryPosition(owner)
        val ticket = recoveryRequests.begin(PlaybackRecoveryRequests.Target(reopenRoute, requestSourceIdentity), owner)
        recoveryTicket = ticket
        val sourceIdentity = playbackAvailability.mediaIdentity(current.sourceRatingKey)
        fun stillCurrent() = recoveryRequests.current(ticket, recoveryTarget(), BackgroundPlaybackSession.recoveryOwner()) &&
            sourceIdentity == playbackAvailability.mediaIdentity(current.sourceRatingKey)
        // Keep the failed session owned while checking. A generic stream-load error is not an outage.
        recoveryJob = viewModelScope.launch {
            try {
                // Native errors carry no transport code. Check access before a decoder change,
                // without classifying a codec failure as an outage or waking a reachable service.
                val access = suspendResult { playbackAvailability.checkMedia(current.sourceRatingKey, force = true) }.getOrNull()
                if (!stillCurrent()) return@launch
                recoveryRequests.finish(ticket)
                recoveryTicket = null
                recoveryJob = null
                val latest = _uiState.value as? PlayerUiState.Ready ?: return@launch
                if (latest.playerStreamUrl != current.playerStreamUrl ||
                    latest.playbackBackendKey != current.playbackBackendKey ||
                    latest.sourceRatingKey != current.sourceRatingKey ||
                    latest.sourceMediaIndex != current.sourceMediaIndex) return@launch
                when (nativeFailureRecovery(access?.allowed == true, access?.authRequired == true,
                    sourceAvailability.hasNetwork(), sourceAvailability.mediaState(current.sourceRatingKey) ==
                        com.ambient.tv.data.browse.SourceHealth.OFFLINE)) {
                    NativeFailureRecovery.AUTH_REQUIRED -> access?.let {
                        _uiState.value = PlayerUiState.Error(accessFailureMessage(it))
                    }
                    NativeFailureRecovery.SERVER_OFFLINE -> handleServerUnreachable(message)
                    NativeFailureRecovery.STREAM_FAILURE -> switchToVlcOrError(message)
                }
            } finally {
                recoveryRequests.finish(ticket)
                if (recoveryTicket === ticket) { recoveryTicket = null; recoveryJob = null }
            }
        }
    }

    fun reportPlaybackException(error: androidx.media3.common.PlaybackException) {
        if (changingItem) return
        if (PlaybackServerUnreachable.appliesToLocalMedia(ratingKey) &&
            PlaybackServerUnreachable.isNetworkish(error)
        ) {
            handleServerUnreachable(error.message.orEmpty())
            return
        }
        reportPlaybackError(error.message.orEmpty(), error)
    }

    /** Explicit retry first confirms protected access, then resolves a fresh stream at the local clock. */
    fun retryPlayback() {
        if (_uiState.value !is PlayerUiState.Error) return
        serverUnreachableRetryAttempted = false
        resetVideoRecovery()
        recoverServerPlayback(manual = true)
    }

    private fun handleServerUnreachable(rawMessage: String) {
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        if (changingItem || current.requestedRatingKey != ratingKey) return
        if (requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) return
        val failedOwner = BackgroundPlaybackSession.recoveryOwner()
        if (!failedOwner.owns(reopenRoute, requestSourceIdentity) || failedOwner.replacingSource) return
        lastPlaybackReady = current
        playbackAvailability.invalidateMedia(current.sourceRatingKey)
        clearGaplessNext()
        Timber.w("Local media server unreachable during playback: %s", rawMessage)
        if (serverUnreachableRetryAttempted) {
            cancelRecovery()
            val owner = BackgroundPlaybackSession.recoveryOwner()
            if (owner.owns(reopenRoute, requestSourceIdentity)) {
                BackgroundPlaybackSession.rememberRecoveryPosition(owner)
                BackgroundPlaybackSession.stopForRecovery(owner, reopenRoute, requestSourceIdentity)
            }
            _uiState.value = PlayerUiState.Error(context.getString(R.string.player_server_unreachable))
            return
        }
        serverUnreachableRetryAttempted = true
        recoverServerPlayback(manual = false)
    }

    private fun recoveryTarget() = PlaybackRecoveryRequests.Target(reopenRoute, playbackAvailability.mediaIdentity(ratingKey))

    private fun cancelRecovery() {
        recoveryRequests.cancel()
        recoveryTicket = null
        recoveryJob?.cancel()
        recoveryJob = null
    }

    private fun cancelStaleRecovery() {
        val ticket = recoveryTicket ?: return
        if (!recoveryRequests.current(ticket, recoveryTarget(), BackgroundPlaybackSession.recoveryOwner())) {
            cancelRecovery()
            _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
        }
    }

    fun onPlaybackScreenDisposed() {
        cancelVideoFallback()
        val interrupted = recoveryTicket != null || playbackLoadJob?.isActive == true ||
            (serverAudioFallbackInFlight && _uiState.value is PlayerUiState.Loading)
        cancelServerAudioFallback()
        playbackLoadJob?.cancel()
        cancelRecovery()
        if (interrupted) _uiState.value = PlayerUiState.Error(context.getString(R.string.player_server_unreachable))
    }

    private fun accessFailureMessage(result: com.ambient.tv.data.browse.PlaybackAccessResult): String =
        if (result.authRequired) context.getString(R.string.offline_playback_auth, result.name)
        else context.getString(R.string.offline_playback_unavailable, result.name)

    private fun recoverServerPlayback(manual: Boolean) {
        cancelServerAudioFallback()
        cancelVideoFallback()
        cancelRecovery()
        playbackLoadJob?.cancel()
        successorsJob?.cancel()
        clearGaplessNext()
        if (requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) {
            _uiState.value = PlayerUiState.Error(context.getString(R.string.browse_playback_unavailable))
            return
        }
        val route = reopenRoute
        val sessionReady = BackgroundPlaybackSession.snapshot.value.metadata
            ?.takeIf { it.route == route && it.sourceAccessIdentity == requestSourceIdentity }?.resumeState as? PlayerUiState.Ready
        val sourceKey = (sessionReady ?: lastPlaybackReady)?.takeIf { it.requestedRatingKey == ratingKey }?.sourceRatingKey ?: ratingKey
        val sourceIdentity = playbackAvailability.mediaIdentity(sourceKey)
        val owner = BackgroundPlaybackSession.recoveryOwner()
        if (owner.owns(route, requestSourceIdentity)) {
            BackgroundPlaybackSession.rememberRecoveryPosition(owner)
            // This path follows a terminal engine failure. Retire only that renderer so an
            // identical URL/start key cannot reuse it, and its failed Pause intent cannot win.
            BackgroundPlaybackSession.stopForRecovery(owner, route, requestSourceIdentity)
        }
        restartFromBeginning = false
        savedStateHandle["restart"] = false
        savedResumeRequest.skip()
        itemTransitionToken = null
        val target = PlaybackRecoveryRequests.Target(route, requestSourceIdentity)
        val ticket = recoveryRequests.begin(target, BackgroundPlaybackSession.recoveryOwner())
        recoveryTicket = ticket
        fun current(): Boolean = recoveryRequests.current(ticket, recoveryTarget(), BackgroundPlaybackSession.recoveryOwner()) &&
            sourceIdentity == playbackAvailability.mediaIdentity(sourceKey)
        val allowWake = manual || playbackAvailability.automaticMediaWakeAllowed(sourceKey)
        _uiState.value = if (manual) PlayerUiState.Loading else PlayerUiState.Error(context.getString(
            if (allowWake) R.string.player_server_unreachable_retrying else R.string.player_server_unreachable_rechecking))
        recoveryJob = viewModelScope.launch {
            try {
                val access = playbackAvailability.retryMedia(sourceKey, allowWake = allowWake)
                if (!current()) return@launch
                if (access.allowed) {
                    _uiState.value = PlayerUiState.Loading
                    loadPlayback(mayPublish = ::current, reuseActive = false)
                } else {
                    BackgroundPlaybackSession.stopForRecovery(ticket.owner, route, requestSourceIdentity)
                    _uiState.value = PlayerUiState.Error(accessFailureMessage(access))
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (current()) {
                    BackgroundPlaybackSession.stopForRecovery(ticket.owner, route, requestSourceIdentity)
                    _uiState.value = PlayerUiState.Error(context.getString(R.string.player_server_unreachable))
                }
            } finally {
                recoveryRequests.finish(ticket)
                if (recoveryTicket === ticket) { recoveryTicket = null; recoveryJob = null }
            }
        }
    }

    /** Local decoder recovery is bounded per source, never saved as a title preference. */
    private fun tryLocalDolbyVisionFallback(current: PlayerUiState.Ready, positionMs: Long, cause: String): Boolean {
        if (!RendererCapabilityPolicy.nativeDolbyVisionAllowed(current.videoCodec, current.videoDynamicRange,
                current.videoProfile, current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
                current.playbackMode == PlaybackMode.TRANSCODE)) return false
        if (changingItem || requestSourceIdentity != playbackAvailability.mediaIdentity(ratingKey)) return false
        val owner = BackgroundPlaybackSession.recoveryOwner()
        if (!owner.owns(reopenRoute, requestSourceIdentity) || owner.replacingSource) return false
        val source = Triple(current.sourceRatingKey, current.sourceMediaIndex, requestSourceIdentity)
        if (localDvFallbackSource != source) {
            localDvFallbackSource = source
            localDvFallbackBackends.clear()
        }
        val engine = if (current.playbackBackendKey == "auto") "media3" else current.playbackBackendKey
        // A runtime decoder can reject a format despite a positive platform probe.
        if (engine == "mpv" && current.hardwareVideoDecoder && !current.forceMpvSoftware) {
            val resume = rendererSwitchPositionMs(BackgroundPlaybackSession.currentStatus()?.positionMs,
                positionMs, rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()))
            _uiState.value = current.copy(forceMpvSoftware = true, startPositionMs = resume,
                engineStreamUrl = null, engineStartPositionMs = 0L, playbackReason = "$cause; local software decoder")
            return true
        }
        localDvFallbackBackends += engine
        // Only try VLC automatically with a confirmed compatible base layer.
        val next = nextDolbyVisionAv1Backend(localDvFallbackBackends, MpvBackendAvailability.isAvailable,
            dolbyVision10CompatibleBase(current.videoCodec, current.videoDynamicRange, current.videoProfile) != null) ?: return false
        localDvFallbackBackends += next
        val resume = rendererSwitchPositionMs(BackgroundPlaybackSession.currentStatus()?.positionMs,
            positionMs, rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()))
        Timber.w("Dolby Vision AV1 local decoder recovery: %s -> %s", engine, next)
        _uiState.value = current.copy(playbackBackendKey = next, startPositionMs = resume,
            forceMpvSoftware = next == "mpv",
            engineStreamUrl = null, engineStartPositionMs = 0L,
            playbackReason = "$cause; local $next decoder")
        return true
    }

    private fun terminalVideoFailure(current: PlayerUiState.Ready, message: String) {
        cancelVideoFallback()
        lastPlaybackReady = current
        val owner = BackgroundPlaybackSession.recoveryOwner()
        _uiState.value = PlayerUiState.Error(message)
        if (owner.owns(reopenRoute, requestSourceIdentity) && !owner.replacingSource) {
            BackgroundPlaybackSession.rememberRecoveryPosition(owner)
            BackgroundPlaybackSession.stopForRecovery(owner, reopenRoute, requestSourceIdentity)
        }
    }

    private fun switchToVlcOrError(message: String) {
        val current = _uiState.value as? PlayerUiState.Ready
        if (current != null && tryLocalDolbyVisionFallback(current, current.startPositionMs, message)) return
        if (current != null && requestedBackendKey == "auto" && current.playbackBackendKey != "vlc" &&
            !RendererCapabilityPolicy.nativeDolbyVisionAllowed(current.videoCodec, current.videoDynamicRange, current.videoProfile,
                current.runtimeHdrStandard == HdrStandard.DOLBY_VISION, current.playbackMode == PlaybackMode.TRANSCODE) &&
            RendererCapabilityPolicy.effectiveBackend("vlc", current.videoCodec, current.videoDynamicRange, current.videoProfile,
                detectedDolbyVision = current.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
                videoTranscoded = current.playbackMode == PlaybackMode.TRANSCODE) == "vlc") {
            Timber.w("Media3 playback failed; AUTO is switching to VLC: %s", message)
            com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                "playback:backend-switch", R.string.notice_switched_to_vlc, kind = NoticeKind.PLAYBACK,
                interruptPlayback = false,
            ))
            // Keep the engine clock so VLC does not reopen at the original startPositionMs.
            val resumeMs = rendererSwitchPositionMs(
                BackgroundPlaybackSession.currentStatus()?.positionMs,
                current.startPositionMs, rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()),
            )
            _uiState.value = current.copy(
                playbackBackendKey = "vlc",
                startPositionMs = resumeMs,
                playbackReason = "$message; VLC compatibility fallback",
            )
        } else if (current != null && libraryVideoExpected(current.mediaType, current.videoCodec)) {
            terminalVideoFailure(current, message)
        } else {
            _uiState.value = PlayerUiState.Error(message)
        }
    }

    fun rememberAudioLanguage(language: String?) {
        appPreferences.audioLanguageKey = language ?: LanguagePreferences.AUTO
        val current = _uiState.value as? PlayerUiState.Ready ?: return
        _uiState.value = current.copy(preferredAudioLanguage = appPreferences.playbackAudioLanguage)
    }

    override fun onCleared() {
        cancelServerAudioFallback()
        videoFallbackJob?.cancel()
        cancelRecovery()
        itemTransitionToken?.let(BackgroundPlaybackSession::cancelSourceReplacement)
        super.onCleared()
    }

}
