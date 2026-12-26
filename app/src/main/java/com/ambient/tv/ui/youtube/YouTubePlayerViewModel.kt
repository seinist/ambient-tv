package com.ambient.tv.ui.youtube

import com.ambient.tv.util.suspendResult
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.youtube.YouTubePlayback
import com.ambient.tv.youtube.YouTubeItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import kotlinx.coroutines.sync.withLock
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.navigation.Destinations

internal fun failYouTubeSourceTransition(token: Long?, message: String): Boolean {
    if (token == null || !BackgroundPlaybackSession.isSourceReplacement(token)) return false
    BackgroundPlaybackSession.pause()
    BackgroundPlaybackSession.failSourceReplacement(token, message)
    return true
}

data class YouTubePlayerState(
    val loading: Boolean = true,
    val playback: YouTubePlayback? = null,
    val nextVideo: YouTubeItem? = null,
    val error: String? = null,
    val liveEvent: com.ambient.tv.youtube.YouTubeLiveEvent? = null,
    val waitingForLive: Boolean = false,
    val successorsLoading: Boolean = false,
    /** Channel of the playing video for the OSD's channel and subscribe buttons. */
    val channel: com.ambient.tv.youtube.YouTubeChannelInfo? = null,
    /** Previous video in this player destination's navigation, not the account's watch history. */
    val previousVideoId: String? = null,
    /** Forces a fresh backend even when a retried HLS manifest reuses its URL. */
    val liveRefreshGeneration: Int = 0,
    /** A denied source was retired; do not reconstruct it during resolution/error UI. */
    val reloadingRejectedSource: Boolean = false,
)

@HiltViewModel
class YouTubePlayerViewModel @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context, private val savedStateHandle: SavedStateHandle, private val engine: SmartTubeEngine, private val playbackAvailability: com.ambient.tv.data.browse.PlaybackAvailability, private val availability: com.ambient.tv.data.browse.SourceAvailability, private val preferences: com.ambient.tv.data.local.AppPreferences, private val browseContext: YouTubeBrowsePlaybackContext) : ViewModel() {
    internal fun ownsCompanionMedia(media: com.ambient.tv.companion.CompanionMedia?) = media?.kind == "youtube" && media.id == videoId && media.trailer == isTrailer
    private val programmeReminderStore = com.ambient.tv.livetv.LiveTvReminderStore(context)
    val programmeReminders = programmeReminderStore.reminders
    fun isProgrammeReminded(reminders: List<com.ambient.tv.livetv.LiveTvReminder>): Boolean =
        reminders.any { it.youtube && it.eventId == videoId }

    fun toggleProgrammeReminder(): Boolean {
        val event = _uiState.value.liveEvent ?: return false
        val start = event.scheduledStartMs ?: return false
        if (isTrailer) return false
        return programmeReminderStore.toggle(com.ambient.tv.livetv.LiveTvReminder(
            sourceId = "youtube", channelUuid = "", channelName = "SmartTube",
            eventId = videoId, title = event.title, startEpochSeconds = start / 1000, youtube = true,
            imageUrl = com.ambient.tv.youtube.youtubeThumbnailUrl(videoId),
        ))
    }

    private var videoId = requireNotNull(savedStateHandle.get<String>("videoId"))
    val isTrailer: Boolean = savedStateHandle.get<Boolean>("trailer") == true
    private val browseSession: Long? = savedStateHandle.get<Long>("browseSession")?.takeIf { it >= 0L }
    private val _uiState = MutableStateFlow(YouTubePlayerState())
    val uiState: StateFlow<YouTubePlayerState> = _uiState.asStateFlow()
    private var loadJob: kotlinx.coroutines.Job? = null
    private var foreground = true
    private val loadMutex = kotlinx.coroutines.sync.Mutex()
    private val savedResumeRequest = com.ambient.tv.ui.player.SavedResumeRequest()
    private val playbackNavigation = YouTubePlayerNavigation(browseContext, browseSession, isTrailer)
    private val trailerLifetime = if (isTrailer) TrailerPlaybackLifetime() else null
    private var liveRefreshGeneration = 0

    init {
        load()
        viewModelScope.launch {
            engine.subscriptionChanges.collect { changes ->
                _uiState.update { current -> current.channel?.withSubscriptionChanges(changes)?.let { current.copy(channel = it) } ?: current }
            }
        }
    }

    private var transitionToken: Long? = null

    fun playNext(nextId: String) {
        val state = _uiState.value
        if (state.loading || state.playback?.isLive == true || state.playback?.videoId != videoId ||
            state.nextVideo?.videoId != nextId || !playbackNavigation.requestNext(videoId, nextId)) return
        navigateTo(nextId)
    }

    fun playPrevious(previousId: String) {
        val state = _uiState.value
        if (state.loading || state.playback?.isLive == true || state.playback?.videoId != videoId ||
            state.previousVideoId != previousId ||
            !playbackNavigation.requestPrevious(videoId, previousId)) return
        navigateTo(previousId)
    }

    private fun navigateTo(nextId: String) {
        savedResumeRequest.skip()
        transitionToken = BackgroundPlaybackSession.beginItemTransition()
        trailerLifetime?.replacing(requireNotNull(transitionToken))
        videoId = nextId
        savedStateHandle["videoId"] = nextId
        load()
    }

    /** Retire the rejected subscription immediately, keeping the route and resume intent. */
    internal fun retryDeniedStream(playback: YouTubePlayback): Boolean {
        val state = _uiState.value
        val current = state.playback ?: return false
        if (state.loading || current.videoId != playback.videoId ||
            current.sourceEpoch != playback.sourceEpoch || current.accountStateVersion != playback.accountStateVersion) return false
        val snapshot = BackgroundPlaybackSession.snapshot.value
        if (!ownsCompanionMedia(snapshot.metadata?.companionMedia) ||
            com.ambient.tv.ui.player.youtubePlaybackAccountEpoch(snapshot.metadata) != playback.accountStateVersion) return false
        // Mark before release: synchronous decoder callbacks must not initiate another retry.
        _uiState.update { it.copy(loading = true, reloadingRejectedSource = true, error = null) }
        transitionToken = try {
            BackgroundPlaybackSession.beginSourceReplacement()
        } catch (error: Exception) {
            com.ambient.tv.diagnostics.DiagnosticLog.error("playback", "YouTube rejected-source teardown failed", error)
            _uiState.update { it.copy(loading = false, error = context.getString(com.ambient.tv.R.string.youtube_stream_failed)) }
            return false
        }
        trailerLifetime?.replacing(requireNotNull(transitionToken))
        savedResumeRequest.skip()
        load(refresh = true, retryRejectedSource = true)
        return true
    }

    fun retry() {
        savedResumeRequest.skip()
        transitionToken = transitionToken?.takeIf(BackgroundPlaybackSession::isSourceReplacement)
        if (transitionToken != null) {
            transitionToken = BackgroundPlaybackSession.beginItemTransition()
            trailerLifetime?.replacing(requireNotNull(transitionToken))
        }
        load(refresh = true)
    }

    internal fun stopTrailerOnExit() {
        trailerLifetime?.stopIfOwned()
    }

    internal fun onManifestUnavailable(playback: YouTubePlayback, message: String) {
        val state = _uiState.value
        val current = state.playback ?: return
        if (state.loading || current.videoId != playback.videoId ||
            current.startupStartedNs != playback.startupStartedNs) return
        val route = if (isTrailer) Destinations.trailerPlayer(current.videoId) else Destinations.youtubePlayer(current.videoId)
        if (!failYouTubeSourceTransition(transitionToken, message) &&
            BackgroundPlaybackSession.snapshot.value.metadata?.route == route) {
            BackgroundPlaybackSession.pause()
        }
    }

    fun toggleWaiting() {
        val waiting = !_uiState.value.waitingForLive
        _uiState.update { it.copy(waitingForLive = waiting, error = null) }
        if (waiting) load(refresh = true) else {
            loadJob?.cancel()
            _uiState.update { it.copy(loading = false) }
        }
    }

    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (_uiState.value.waitingForLive) {
            if (active) load(refresh = true) else {
                loadJob?.cancel()
                _uiState.update { it.copy(loading = false) }
            }
        }
    }

    private fun load(refresh: Boolean = false, retryRejectedSource: Boolean = false) {
        if (refresh) liveRefreshGeneration++
        val refreshGeneration = liveRefreshGeneration
        val videoId = videoId
        val requestToken = transitionToken
        val launchStarted = System.nanoTime()
        loadJob?.cancel()
        // Recomposition (late SponsorBlock/metadata) can re-register the same video/audio URLs;
        // only a genuinely new resolution clears a terminal HTTP status from that stream.
        com.ambient.tv.youtube.YouTubeStreamRelay.clearTerminalHttpError(videoId)
        loadJob = viewModelScope.launch {
            com.ambient.tv.ui.player.logPlaybackStartup("youtube", "source_requested", launchStarted,
                "refresh=$refresh trailer=$isTrailer")
            var resolutionReported = false
            fun reportResolution(outcome: String) {
                if (resolutionReported) return
                resolutionReported = true
                com.ambient.tv.ui.player.logPlaybackStartup("youtube", "source_resolution_outcome", launchStarted,
                    "outcome=$outcome")
            }
            try {
                var fresh = refresh
                var ready: YouTubePlayback? = null
                var reusedSession = false
                while (ready == null) {
                    _uiState.update { it.copy(loading = true, error = null) }
                    val cached = if (fresh || isTrailer) null else
                        (BackgroundPlaybackSession.cached(Destinations.youtubePlayer(videoId)) as? YouTubePlayback)
                            ?.takeIf { engine.isPlaybackAccountCurrent(it.accountStateVersion) }
                    if (cached == null && !playbackAvailability.network()) {
                        reportResolution("offline")
                        failYouTubeSourceTransition(requestToken, "Source unavailable")
                        _uiState.update { it.copy(loading = false, waitingForLive = false, error = context.getString(com.ambient.tv.R.string.browse_playback_unavailable)) }
                        return@launch
                    }
                    // Keep even rapid retries serialized until cancelled blocking calls finish.
                    val queuedAt = System.nanoTime()
                    val result = loadMutex.withLock {
                        com.ambient.tv.ui.player.logPlaybackStartup("youtube", "load_slot", launchStarted,
                            "stage_ms=${(System.nanoTime() - queuedAt) / 1_000_000}")
                        val reusable = cached?.takeIf { engine.isPlaybackAccountCurrent(it.accountStateVersion) }
                        reusedSession = reusable != null
                        suspendResult { reusable ?: engine.playback(videoId, isTrailer, launchStarted, forceRefresh = fresh, retryRejectedSource = retryRejectedSource) }
                    }
                    ready = result.getOrNull()
                    if (ready != null) break
                    val error = result.exceptionOrNull()
                    if (error is com.ambient.tv.youtube.YouTubeLiveOfflineException) {
                        _uiState.update { it.copy(loading = false, liveEvent = error.event, error = null) }
                        if (!_uiState.value.waitingForLive || !foreground) {
                            reportResolution("live_waiting")
                            return@launch
                        }
                        kotlinx.coroutines.delay(30_000)
                        fresh = true
                    } else {
                        reportResolution("failed")
                        availability.notifyBlocked()
                        failYouTubeSourceTransition(requestToken, error?.message ?: context.getString(com.ambient.tv.R.string.youtube_video_unplayable))
                        _uiState.update { it.copy(loading = false, waitingForLive = false,
                            error = error?.message ?: context.getString(com.ambient.tv.R.string.youtube_video_unplayable)) }
                        return@launch
                    }
                }
                val playback = checkNotNull(ready).copy(startupStartedNs = if (reusedSession) 0L else launchStarted)
                if (videoId != this@YouTubePlayerViewModel.videoId) return@launch
                if (requestToken != null && !BackgroundPlaybackSession.isSourceReplacement(requestToken)) return@launch
                if (!engine.isPlaybackAccountCurrent(playback.accountStateVersion)) {
                    reportResolution("superseded")
                    val message = context.getString(com.ambient.tv.R.string.youtube_stream_failed)
                    failYouTubeSourceTransition(requestToken, message)
                    _uiState.update { it.copy(loading = false, waitingForLive = false, error = message) }
                    return@launch
                }
                val revisitingVideo = playbackNavigation.startsAtBeginning(videoId)
                if (!playbackNavigation.loaded(YouTubeItem(
                    videoId = playback.videoId, title = playback.title, author = playback.author,
                    imageUrl = playback.imageUrl, backgroundUrl = playback.backgroundUrl,
                    durationMs = playback.durationMs, isLive = playback.isLive,
                ))) return@launch
                if (!isTrailer && programmeReminderStore.find("youtube:$videoId") != null) programmeReminderStore.remove("youtube:$videoId")
                trailerLifetime?.loaded(playback.videoId)
                val chapterStart = YouTubeStartRequest.take(videoId)
                val rewindSeconds = savedResumeRequest.takeSeconds(preferences.resumeRewindSeconds,
                    eligible = !isTrailer && chapterStart == null && !reusedSession && !playback.isLive)
                val fromBrowse = playbackNavigation.fromBrowse(videoId)
                // Source adjacency is authoritative, including PREVIOUS entries that have never
                // been played in this player. History is only used for a standalone player.
                val previousId = playbackNavigation.previousVideoId(videoId)
                val nextInSource = playbackNavigation.nextVideo(videoId)
                val requestedPlayback = when {
                    isTrailer -> playback.copy(resumeMs = 0, resumeResolved = true, resumeRewindSeconds = 0)
                    revisitingVideo -> playback.copy(resumeMs = 0, resumeResolved = true, resumeRewindSeconds = 0)
                    chapterStart != null && !playback.isLive -> playback.copy(resumeMs = chapterStart, resumeResolved = true, resumeRewindSeconds = 0)
                    reusedSession -> playback.copy(resumeResolved = true, resumeRewindSeconds = 0)
                    else -> com.ambient.tv.youtube.prepareYouTubeSavedResume(playback, rewindSeconds)
                }
                _uiState.value = YouTubePlayerState(
                    loading = false,
                    playback = com.ambient.tv.youtube.youtubeAtLiveEdge(requestedPlayback),
                    nextVideo = nextInSource,
                    previousVideoId = previousId,
                    successorsLoading = !isTrailer && fromBrowse && nextInSource == null,
                    liveRefreshGeneration = refreshGeneration,
                )
                com.ambient.tv.ui.player.logPlaybackStartup("youtube", "source_published", launchStarted,
                    "reused=$reusedSession trailer=$isTrailer")
                reportResolution(if (reusedSession) "reused" else "published")
                // Next Up uses only the originating feed/row, including continuation pages.
                // Never substitute Home or account recommendations at the end of the source.
                if (fromBrowse && nextInSource == null) {
                    launch {
                        var next: YouTubeItem? = null
                        // Retry transient failures without changing the originating feed or row.
                        for (attempt in 0..2) {
                            if (_uiState.value.playback?.videoId != videoId) break
                            try {
                                next = browseContext.next(requireNotNull(browseSession), videoId)
                                break
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Timber.w(error, "SmartTube next page failed for the originating browse row (attempt %d)", attempt + 1)
                                if (attempt < 2) kotlinx.coroutines.delay(750L * (attempt + 1))
                            }
                        }
                        _uiState.update { state ->
                            if (state.playback?.videoId == videoId) state.copy(
                                nextVideo = next,
                                successorsLoading = false,
                            ) else state
                        }
                    }
                }
                if (!isTrailer) {
                    // SponsorBlock is optional; a slow/unavailable service must never hold the decoder.
                    launch {
                        val segments = suspendResult { engine.playbackSponsorSegments(videoId) }.getOrDefault(emptyList())
                        _uiState.update { current ->
                            if (current.playback?.videoId == videoId) current.copy(playback = current.playback.copy(sponsorSegments = segments)) else current
                        }
                    }
                }
                // A trailer's stream may be ready before its title/details. Apply late metadata
                // too, while keeping its zero resume position and omitting account controls.
                updateYouTubePlayerMetadata(
                    videoId = videoId,
                    isTrailer = isTrailer,
                    state = _uiState,
                    accountCurrent = { engine.isPlaybackAccountCurrent(playback.accountStateVersion) },
                    loadMetadata = { engine.metadata(videoId) },
                    loadChannel = { detail ->
                        val channel = engine.channelOf(detail)
                        val signedIn = channel != null && suspendResult { engine.isSignedIn() }.getOrDefault(false)
                        channel?.let { if (signedIn) it else it.copy(subscribed = null) }
                    },
                )
            } catch (cancelled: CancellationException) {
                reportResolution("cancelled")
                throw cancelled
            } catch (error: Throwable) {
                reportResolution("failed")
                throw error
            } finally {
                // Superseded navigation or an invalid replacement token is not a decoder failure.
                reportResolution("superseded")
            }
        }
    }
    fun toggleSubscription() {
        val accountVersion = _uiState.value.playback?.accountStateVersion
        if (!engine.isPlaybackAccountCurrent(accountVersion)) return
        val channel = _uiState.value.channel?.takeIf { it.subscribed != null } ?: return
        viewModelScope.launch {
            if (!engine.isPlaybackAccountCurrent(accountVersion)) return@launch
            engine.toggleSubscription(channel) { subscribed ->
                _uiState.update { current ->
                    if (engine.isPlaybackAccountCurrent(accountVersion) &&
                        current.playback?.accountStateVersion == accountVersion &&
                        current.channel?.channelId == channel.channelId) current.copy(channel = current.channel.copy(subscribed = subscribed)) else current
                }
            }
        }
    }
    override fun onCleared() {
        trailerLifetime?.stopIfOwned()
        transitionToken?.let(BackgroundPlaybackSession::cancelSourceReplacement)
        super.onCleared()
    }

}
