package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.initializeTimeshiftStorage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext

import androidx.lifecycle.SavedStateHandle
import com.ambient.tv.livetv.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.ambient.tv.util.suspendResult
import androidx.lifecycle.ViewModel
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.LanguagePreferences
import androidx.lifecycle.viewModelScope
import com.ambient.tv.tvheadend.data.TvheadendRepository
import com.ambient.tv.tvheadend.domain.TvhChannel
import com.ambient.tv.tvheadend.domain.TvhPlaybackSource
import com.ambient.tv.tvheadend.domain.TvhEpgEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.connectivity.PlaybackServerUnreachable
import com.ambient.tv.connectivity.HostConnectivity
import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.ui.player.PlaybackMetadata
import com.ambient.tv.ui.player.PlaybackRecoveryRequests
import com.ambient.tv.ui.player.PlaybackRecoveryOwner
import com.ambient.tv.ui.navigation.Destinations

enum class TvheadendPlaybackErrorKind {
    SERVER_UNAVAILABLE,
    CHANNEL_UNAVAILABLE,
    CHANNEL_NOT_FOUND,
    RECORDING_UNAVAILABLE,
    GENERIC,
}

sealed interface TvheadendPlayerState {
    data object Loading : TvheadendPlayerState
    data object Stopped : TvheadendPlayerState
    data class Ready(
        val source: TvhPlaybackSource,
        val channel: TvhChannel? = null,
        val nowEvent: TvhEpgEvent? = null,
        val nextEvent: TvhEpgEvent? = null,
        val playingRecording: LiveTvRecording? = null,
        /** DVR entries opened directly are not live buffers, but still need their own TMDB art. */
        val recordingArtSource: LiveTvRecording? = null,
        val artworkUrl: String? = null,
        val artworkFallbackUrls: List<String> = emptyList(),
        val playbackBackendKey: String = "media3",
        val sourceWidth: Int? = null,
        val sourceHeight: Int? = null,
        val sourceHdrStandard: com.ambient.tv.ui.player.HdrStandard? = null,
        val manualRendererKey: String? = null,
        val recoveryRendererKey: String? = null,
        val rendererOrigin: LiveRendererOrigin = LiveRendererOrigin.DEFAULT,
        val audioVisualizerModeKey: String = "projectm",
        val audioPassthroughEnabled: Boolean = false,
        val projectmPresetIntervalSeconds: Int = 60,
        val projectmTransitionSeconds: Int = 2,
        val projectmQualityKey: String = "balanced",
        val projectmPresetCategoryKey: String = "all",
        /** Browse order, including a radio-only Auto queue restored by the handheld player. */
        val channelOrder: List<String>? = null,
    ) : TvheadendPlayerState
    data class Error(
        val message: String,
        val kind: TvheadendPlaybackErrorKind = TvheadendPlaybackErrorKind.GENERIC,
        val channelName: String? = null,
    ) : TvheadendPlayerState
}

@HiltViewModel
class TvheadendPlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
    private val registry: LiveTvRegistry,
    private val preferences: AppPreferences,
    private val companionMapper: com.ambient.tv.companion.CompanionMediaMapper,
    private val playbackAvailability: com.ambient.tv.data.browse.PlaybackAvailability,
    private val hosts: HostConnectivity,
    private val artwork: LiveTvArtworkRepository,
) : ViewModel() {
    private val repository = registry.repository(savedStateHandle.get<String>("sourceId"))
    val sourceSystem = repository.source.system
    private val sourceId = repository.source.id
    private val sourceIdentity = playbackAvailability.routeIdentity(Destinations.tvhPlayer("channel", "", sourceId))
    private val historyScope = if (sourceSystem == "tvheadend") preferences.tvheadendHistoryScope else sourceId
    private var ownedSession: LiveTvPlaybackSession? = null
    private var pendingSourceReplacement: Long? = null
    private val streamMutex = Mutex()
    private var loadingJob: Job? = null
    private var zapJob: Job? = null
    private var fallbackJob: Job? = null
    private var recoveryJob: Job? = null
    private val recoveryRequests = PlaybackRecoveryRequests()
    private var recoveryTicket: PlaybackRecoveryRequests.Ticket? = null
    private val kind: String = savedStateHandle["kind"] ?: "channel"
    internal val startsWithLiveChannel: Boolean get() = kind == "channel"
    private val initialId: String = savedStateHandle["id"] ?: ""
    /** Stable last-played address, also after Stop has replaced the visible player state. */
    internal fun playbackReturnItemId(): String? = if (kind == "recording") {
        initialId.takeIf(String::isNotBlank)?.let { "live-recording:$sourceId:$it" }
    } else {
        val channel = (uiState.value as? TvheadendPlayerState.Ready)?.channel?.uuid
            ?: com.ambient.tv.livetv.LiveTvReturnFocus.pending.value[sourceId]?.channelUuid
        channel?.let { "live-channel:$sourceId:$it" }
    }
    private val savedResumeRequest = com.ambient.tv.ui.player.SavedResumeRequest()
    private val companionSource = runCatching {
        companionMapper.fromRoute(Destinations.tvhPlayer(kind, initialId, sourceId)).source
    }.getOrNull()
    internal fun ownsCompanionMedia(media: com.ambient.tv.companion.CompanionMedia?) = media?.kind == "live:$kind" && media.source == companionSource && media.id == (if (kind == "channel") currentChannelUuid else initialId)
    private var currentChannelUuid: String = initialId
    /** Intended channel, including while an asynchronous tune still holds the outgoing Ready state. */
    val expectedChannelUuid: String get() = currentChannelUuid
    /** The channel being tuned (or playing), for the OSD while its stream is acquired. */
    val expectedChannel: TvhChannel? get() = channels.firstOrNull { it.uuid == currentChannelUuid }
    internal fun knownProgramme(channelId: String): Pair<TvhEpgEvent?, TvhEpgEvent?> =
        pendingProgramme?.takeIf { it.first == channelId }?.second
            ?: registry.browseState(repository).programmePair(channelId, System.currentTimeMillis() / 1000L)
    internal fun knownArtwork(event: TvhEpgEvent, channel: TvhChannel): LiveTvArt? =
        liveTvProgrammeArt(event, listOf(channel), artwork.titleArt.value)
    private var pendingProgramme: Pair<String, Pair<TvhEpgEvent?, TvhEpgEvent?>>? = null
    private var channels by androidx.compose.runtime.mutableStateOf<List<TvhChannel>>(emptyList())
    // An unknown list must still allow the existing lazy retry on a zap.
    val canZap: Boolean get() = kind == "channel" && !changingChannel &&
        (channels.isEmpty() || zapChannels(channels, zapOrder).any { it.uuid != currentChannelUuid })
    /** Started from Live TV or the Guide: zapping stays within that view's filtered channels. */
    private var zapOrder: List<String>? = if (kind != "channel") null else {
        val cached = BackgroundPlaybackSession.cached(Destinations.tvhPlayer(kind, initialId, sourceId))
            as? TvheadendPlayerState.Ready
        val offered = com.ambient.tv.livetv.LiveTvZapOrder.forPlayer(sourceId, initialId, reopened = cached != null)
        cached?.channelOrder ?: offered
    }
    private var lastSessionGeneration = BackgroundPlaybackSession.snapshot.value.generation
    var changingChannel by androidx.compose.runtime.mutableStateOf(false)
        private set
    private var fallbackAttempted = false
    private val localFallbackBackends = mutableSetOf<String>()
    private var videoFailureConfirmed = false
    private val liveSyncWatch = com.ambient.tv.ui.player.LiveSyncWatch()
    private var liveSyncRoute: String? = null
    private var liveSyncHandle: com.ambient.tv.ui.player.PlaybackHandle? = null
    private var liveSyncSeekVersion = -1

    /** One cheap observation per second, only while the live player is visible. Never refreshes
     * channel/guide caches, marks a host offline or changes the chosen renderer for reception faults. */
    internal fun pollLiveStreamRecovery() {
        val ready = _uiState.value as? TvheadendPlayerState.Ready
        val snapshot = BackgroundPlaybackSession.snapshot.value
        val handle = BackgroundPlaybackSession.activeHandle()
        val route = ready?.let { Destinations.tvhPlayer(kind, it.channel?.uuid ?: initialId, sourceId) }
        if (route != liveSyncRoute) {
            liveSyncWatch.resetSession()
            liveSyncRoute = route
        }
        val seekVersion = BackgroundPlaybackSession.externalSeekVersion
        if (handle !== liveSyncHandle || seekVersion != liveSyncSeekVersion) {
            liveSyncHandle = handle
            liveSyncSeekVersion = seekVersion
            liveSyncWatch.resetObservation()
        }
        if (ready == null || sourceSystem != "tvheadend" || kind != "channel" || ready.playingRecording != null ||
            ready.channel?.kind == LiveTvChannelKind.RADIO || !ready.source.isLive ||
            route == null || snapshot.metadata?.route != route ||
            snapshot.metadata.sourceAccessIdentity != sourceIdentity || snapshot.replacingSource ||
            changingChannel || seekJob?.isActive == true || recoveryJob?.isActive == true ||
            fallbackJob?.isActive == true || handle == null || !snapshot.wantsToPlay ||
            !handle.requestedPlayIntent() || com.ambient.tv.ui.player.playbackProfileAudio(handle)?.audioOnly == true ||
            com.ambient.tv.ui.player.DisplayPlaybackStartup.isWaiting(handle) ||
            com.ambient.tv.ui.player.PlaybackOutputTransition.active()) {
            liveSyncWatch.resetObservation()
            return
        }
        val sample = runCatching {
            when (handle) {
                is com.ambient.tv.ui.player.Media3PlaybackHandle -> handle.liveSyncSample()
                is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.liveSyncSample()
                is com.ambient.tv.ui.player.backend.MpvPlaybackController -> handle.liveSyncSample()
                else -> null
            }
        }.getOrNull()?.takeIf { android.os.SystemClock.elapsedRealtime() - it.atMs in 0L..2500L }
        val delayMs = com.ambient.tv.ui.player.playbackProfileAudio(handle)?.options?.delayMs ?: 0
        val fault = liveSyncWatch.observe(sample, delayMs) ?: return
        if (sourceIdentity != playbackAvailability.routeIdentity(route) ||
            handle !== BackgroundPlaybackSession.activeHandle()) return
        val reopened = runCatching {
            when (handle) {
                is com.ambient.tv.ui.player.Media3PlaybackHandle -> handle.reopenForLiveSync()
                is com.ambient.tv.ui.player.backend.VlcPlaybackController -> handle.reopenForLiveSync()
                is com.ambient.tv.ui.player.backend.MpvPlaybackController -> handle.reopenForLiveSync(requireNotNull(sample).generation)
                else -> false
            }
        }.onFailure { timber.log.Timber.w(it, "Live TV resync failed") }.getOrDefault(false)
        if (reopened) timber.log.Timber.w("Live TV resync backend=%s reason=%s", snapshot.backend, fault)
    }

    internal fun resetLiveStreamObservation() { liveSyncWatch.resetObservation() }
    fun metadata(state: TvheadendPlayerState.Ready) = PlaybackMetadata(
        route = Destinations.tvhPlayer(kind, state.channel?.uuid ?: initialId, sourceId),
        sourceAccessIdentity = sourceIdentity,
        title = state.source.title, subtitle = state.source.subtitle.orEmpty(),
        source = sourceSystem, liveTvSession = state.source.session, mediaId = state.channel?.uuid ?: initialId,
        companionMedia = companionSource?.let { com.ambient.tv.companion.CompanionMedia("live:$kind", state.channel?.uuid ?: initialId, it) },
        artworkUrl = state.artworkUrl ?: state.nowEvent?.imageUrl ?: state.channel?.iconUrl,
        artworkHeaders = repository.authHeaders(),
        artworkFallbackUrls = state.artworkFallbackUrls,
        artworkAspectRatio = if (!state.channel?.iconUrl.isNullOrBlank() && state.artworkUrl == state.channel.iconUrl) 1f else 16f / 9f,
        isLive = state.source.isLive,
        hasVideo = state.channel?.kind != LiveTvChannelKind.RADIO,
        sourceWidth = state.sourceWidth,
        sourceHeight = state.sourceHeight,
        handheldHdrStandard = state.sourceHdrStandard,
        historyScope = historyScope,
        liveTvSourceId = sourceId,
        liveRendererOrigin = state.rendererOrigin.takeIf { state.source.isLive },
        liveProgramStartMs = state.nowEvent?.startEpochSeconds?.times(1_000L),
        liveProgramEndMs = state.nowEvent?.stopEpochSeconds?.times(1_000L),
        durationMs = state.source.durationMs ?: 0, resumeState = state)

    private val _uiState = MutableStateFlow<TvheadendPlayerState>(TvheadendPlayerState.Loading)
    // Declared before init: init registers it with the timeshift buffer.
    private val timeshiftSeekHandler: (Long?) -> Unit = { seekTimeshift(it) }
    private val timeshiftResumeSeekHandler: (Long, () -> Boolean, (Boolean) -> Unit) -> Unit = { wallMs, stillCurrent, complete ->
        seekTimeshift(wallMs, onComplete = complete, stillCurrent = stillCurrent)
    }
    val uiState: StateFlow<TvheadendPlayerState> = _uiState.asStateFlow()

    private val _recordingControl = MutableStateFlow(LiveRecordingControl())
    internal val recordingControl = _recordingControl.asStateFlow()
    private var recordingRequestBusy = false

    internal val directRecordingEnabled get() = preferences.liveDirectRecordEnabled
    internal val timeshiftConfigurable: Boolean
        get() {
            val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return false
            return liveTimeshiftConfigurable(
                isLive = ready.source.isLive,
                hasChannel = kind == "channel" && ready.channel != null,
                playingRecording = ready.playingRecording != null,
                changingChannel = changingChannel,
                url = ready.source.url,
            )
        }

    internal fun applyTimeshiftSetting() {
        val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return
        val channel = ready.channel ?: return
        if (!timeshiftConfigurable) return
        changingChannel = true
        viewModelScope.launch {
            try {
                val source = timeshifted(acquireStream(open = { repository.liveStream(channel) }), channel.uuid)
                val latest = _uiState.value as? TvheadendPlayerState.Ready
                if (latest?.channel?.uuid == channel.uuid) _uiState.value = latest.copy(source = source)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.live_timeshift_failed))
            } finally {
                changingChannel = false
            }
        }
    }

    private fun recordCurrentProgramme() {
        val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return
        val event = ready.nowEvent ?: return
        val control = _recordingControl.value
        if (!preferences.liveDirectRecordEnabled || !ready.source.isLive || changingChannel ||
            !control.canManageRecordings || !control.available || control.eventId != event.eventId ||
            recordingRequestBusy || !event.isLive(System.currentTimeMillis() / 1000)) return
        val stopping = control.scheduled
        recordingRequestBusy = true
        _recordingControl.value = control.copy(busy = true)
        viewModelScope.launch {
            try {
                val result = suspendResult { toggleCurrentProgrammeRecording(repository, event, stopping) }
                val timers = suspendResult { repository.upcomingRecordings(true) }.getOrNull()
                val entry = timers?.let { findProgrammeRecording(event, it) }
                val latest = _uiState.value as? TvheadendPlayerState.Ready
                if (_recordingControl.value.eventId == event.eventId && latest?.channel?.uuid == ready.channel?.uuid) {
                    _recordingControl.value = _recordingControl.value.copy(
                        scheduled = if (timers != null) entry != null
                            else if (result.isSuccess) !stopping else _recordingControl.value.scheduled,
                        isRecordingConfirmed = entry?.isActivelyRecording() == true,
                    )
                }
                // Shown over the running player: the user just pressed Record or Stop.
                com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                    key = "tvh-recording-control",
                    message = if (result.isSuccess) {
                        if (stopping) com.ambient.tv.R.string.player_record_stopped else com.ambient.tv.R.string.tvh_recording_started
                    } else if (stopping) com.ambient.tv.R.string.player_record_stop_failed
                    else com.ambient.tv.R.string.player_record_failed,
                    phase = if (result.isSuccess) com.ambient.tv.notifications.NoticePhase.SUCCESS else com.ambient.tv.notifications.NoticePhase.ERROR,
                    kind = com.ambient.tv.notifications.NoticeKind.RECORDING, interruptPlayback = true,
                ))
            } finally {
                recordingRequestBusy = false
                if (_recordingControl.value.busy) _recordingControl.value = _recordingControl.value.copy(busy = false)
            }
        }
    }

    private val recordingClient by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS).callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .also { com.ambient.tv.network.CredentialRedirectGuard.install(it) }.build()
    }

    init {
        com.ambient.tv.livetv.LiveTimeshift.seekHandler = timeshiftSeekHandler
        com.ambient.tv.livetv.LiveTimeshift.resumeSeekHandler = timeshiftResumeSeekHandler
        if (kind == "channel") com.ambient.tv.livetv.LiveTvReturnFocus.watched(repository.source.id, initialId)
        load()
        viewModelScope.launch { playbackAvailability.changes.collect { cancelStaleRecovery() } }
        (repository as? TvheadendLiveTvRepository)?.let { hbbtv ->
            viewModelScope.launch {
                suspendResult { hbbtv.restoreCachedHbbtv() }
                hbbtv.hbbtvChanges.collect {
                    if (registry.displayCacheIdentity(repository) == null) return@collect
                    channels = hbbtv.enrichHbbtvChannels(channels)
                    val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return@collect
                    val enriched = withHbbtvMetadata(ready)
                    if (enriched !== ready) _uiState.value = enriched
                }
            }
        }
        viewModelScope.launch {
            BackgroundPlaybackSession.snapshot.map { Triple(it.generation, it.replacingSource, it.metadata) }
                .distinctUntilChanged().collect { (generation, replacing, metadata) ->
                    val snapshot = BackgroundPlaybackSession.snapshot.value
                    // A queued observation must never reinstall a station already replaced again.
                    if (snapshot.generation != generation || snapshot.replacingSource != replacing ||
                        snapshot.metadata !== metadata) return@collect
                    cancelStaleRecovery()
                    if (generation == lastSessionGeneration) {
                        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return@collect
                        val updated = liveRadioSessionMetadata(snapshot, sourceId, sourceSystem, kind, generation, current)
                            ?: return@collect
                        zapOrder = updated.channelOrder
                        _uiState.value = withProgrammeArtwork(updated)
                        return@collect
                    }
                    val restored = liveRadioSessionRestore(snapshot, sourceId, sourceSystem, kind, lastSessionGeneration)
                    lastSessionGeneration = maxOf(lastSessionGeneration, generation)
                    if (restored == null || snapshot.metadata?.resumeState === _uiState.value) return@collect
                    cancelRecovery()
                    loadingJob?.cancel()
                    seekJob?.cancel()
                    pendingSourceReplacement = null
                    currentChannelUuid = requireNotNull(restored.channel).uuid
                    zapOrder = restored.channelOrder
                    ownedSession = restored.source.session
                    changingChannel = false
                    fallbackAttempted = false
                    localFallbackBackends.clear()
                    videoFailureConfirmed = false
                    _uiState.value = withProgrammeArtwork(restored)
                    com.ambient.tv.livetv.LiveTvReturnFocus.watched(sourceId, currentChannelUuid)
                }
        }
        viewModelScope.launch {
            artwork.titleArt.collectLatest {
                val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return@collectLatest
                val decorated = withProgrammeArtwork(ready)
                if (decorated !== ready) _uiState.value = decorated
            }
        }
        if (sourceSystem == "tvheadend" && kind == "channel") viewModelScope.launch {
            uiState.map { (it as? TvheadendPlayerState.Ready)?.let { state -> state.channel?.uuid to state.nowEvent } }
                .distinctUntilChanged().collectLatest { selection ->
                    val channelId = selection?.first ?: return@collectLatest
                    val event = selection.second ?: return@collectLatest
                    var attempts = 0
                    while (isActive) {
                        val ready = _uiState.value as? TvheadendPlayerState.Ready ?: return@collectLatest
                        if (ready.playingRecording != null) return@collectLatest
                        val entry = suspendResult { findProgrammeRecording(event, repository.upcomingRecordings(true)) }.getOrNull()
                        if (entry != null && entry.scheduleStatus == "recording") {
                            val result = suspendResult { playGrowingRecording(ready, entry) }
                            if (result.getOrNull() == true) return@collectLatest
                            if (++attempts >= 20 || result.exceptionOrNull() is UnsupportedOperationException) {
                                com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                                    key = "tvh-recording-playback", message = com.ambient.tv.R.string.live_recording_playback_failed,
                                    phase = com.ambient.tv.notifications.NoticePhase.ERROR, kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                                ))
                                return@collectLatest
                            }
                        }
                        if (currentChannelUuid != channelId) return@collectLatest
                        delay(3_000L)
                    }
                }
        }
        viewModelScope.launch {
            uiState.map { state -> (state as? TvheadendPlayerState.Ready)
                ?.takeIf { it.source.isLive && it.channel != null }?.let { it.channel?.uuid to it.nowEvent } }
                .distinctUntilChanged().collectLatest { selection ->
                    _recordingControl.value = LiveRecordingControl(busy = recordingRequestBusy)
                    if (selection == null) return@collectLatest
                    val event = selection.second
                    while (true) {
                        val previous = _recordingControl.value
                        val capabilities = suspendResult { repository.capabilities() }.getOrNull()
                        val canManageRecordings = capabilities?.let { it.available && it.manageTimers } == true
                        val available = capabilities != null && canRecordProgramme(capabilities, event, System.currentTimeMillis() / 1000)
                        val timers = if (canManageRecordings && event != null)
                            suspendResult { repository.upcomingRecordings(true) }.getOrNull() else null
                        val entry = if (event != null && timers != null) findProgrammeRecording(event, timers) else null
                        val scheduled = if (timers != null) entry != null else previous.scheduled
                        // A request may complete while the backend refresh is in flight.
                        if (_recordingControl.value === previous) {
                            _recordingControl.value = LiveRecordingControl(
                                eventId = event?.eventId,
                                available = available,
                                scheduled = scheduled,
                                busy = recordingRequestBusy,
                                record = ::recordCurrentProgramme,
                                canManageRecordings = canManageRecordings,
                                isRecordingConfirmed = entry?.isActivelyRecording() == true,
                            )
                        }
                        delay(30_000L)
                    }
                }
        }
        viewModelScope.launch {
            uiState.map { (it as? TvheadendPlayerState.Ready)?.channel?.uuid }
                .distinctUntilChanged().collectLatest { channelId ->
                    if (channelId == null) return@collectLatest
                    while (true) {
                        val (nowEvent, nextEvent) = loadProgramInfo(channelId)
                        val latest = _uiState.value as? TvheadendPlayerState.Ready
                        if (latest?.channel?.uuid == channelId && latest.playingRecording == null) {
                            _uiState.value = withProgrammeArtwork(latest.copy(nowEvent = nowEvent, nextEvent = nextEvent))
                            nowEvent?.let { artwork.requestTitleArt(listOf(it.title), viewModelScope) }
                        }
                        delay(60_000L)
                    }
                }
        }
    }

    private fun load() {
        loadingJob?.cancel()
        loadingJob = viewModelScope.launch { loadPlayback() }
    }

    private suspend fun loadPlayback(recovery: PlaybackRecoveryRequests.Ticket? = null) {
        val route = Destinations.tvhPlayer(kind, if (kind == "channel") currentChannelUuid else initialId, sourceId)
        var expectedOwner = BackgroundPlaybackSession.recoveryOwner()
        fun current() = sourceIdentity == playbackAvailability.routeIdentity(route) &&
            (if (recovery == null) expectedOwner.matches(BackgroundPlaybackSession.recoveryOwner()) else currentRecovery(recovery))
        if (sourceIdentity != playbackAvailability.routeIdentity(route)) {
            _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.browse_playback_unavailable))
            return
        }
        if (!current()) return
        (BackgroundPlaybackSession.cached(route).takeIf {
            recovery == null &&
            BackgroundPlaybackSession.snapshot.value.active && BackgroundPlaybackSession.snapshot.value.status.error == null &&
                BackgroundPlaybackSession.snapshot.value.metadata?.sourceAccessIdentity == sourceIdentity &&
                playbackAvailability.isLiveVerified(sourceId, kind)
        } as? TvheadendPlayerState.Ready)?.let {
            savedResumeRequest.skip()
            _uiState.value = withProgrammeArtwork(it.copy(playbackBackendKey = BackgroundPlaybackSession.snapshot.value.backend))
            artwork.requestTitleArt(listOfNotNull(it.nowEvent?.title, it.recordingArtSource?.title), viewModelScope)
            viewModelScope.launch { channels = runCatching { repository.channels() }.getOrDefault(emptyList()) }
            return
        }
        val access = playbackAvailability.checkLive(sourceId, kind, if (kind == "channel") currentChannelUuid else initialId)
        if (!current()) return
        if (!access.allowed) {
            _uiState.value = TvheadendPlayerState.Error(accessFailureMessage(access))
            return
        }
        _uiState.value = TvheadendPlayerState.Loading
        fallbackAttempted = false
        localFallbackBackends.clear()
        videoFailureConfirmed = false
        try {
            when (kind) {
                "recording" -> {
                    val entry = (repository.finishedRecordings() + repository.failedRecordings()).firstOrNull { it.uuid == initialId }
                    if (!current()) return
                    if (entry == null) {
                        _uiState.value = TvheadendPlayerState.Error(
                            message = context.getString(com.ambient.tv.R.string.tvh_recording_not_found),
                            kind = TvheadendPlaybackErrorKind.RECORDING_UNAVAILABLE,
                        )
                    } else {
                        this@TvheadendPlayerViewModel.artwork.restoreCachedTitleArt(entry.title)
                        if (!current()) return
                        val artwork = tvhPanelArtwork(entry.fanartUrl, entry.imageUrl)
                        val source = acquireStream(recovery = recovery, onReplacement = { expectedOwner = it },
                            open = { repository.recordingStream(entry) })
                        if (!current()) return
                        val localPosition = BackgroundPlaybackSession.recoveryPosition(route, sourceIdentity)
                        val resumeSource = source.copy(startPositionMs = savedResumeRequest.position(
                            localPosition ?: source.startPositionMs, preferences.resumeRewindSeconds,
                            eligible = localPosition == null && !source.isLive,
                        ))
                        _uiState.value = TvheadendPlayerState.Ready(
                            resumeSource,
                            artworkUrl = artwork.first,
                            artworkFallbackUrls = artwork.second,
                            recordingArtSource = entry,
                            playbackBackendKey = com.ambient.tv.ui.player.savedPlaybackRenderer(
                                preferences.tvheadendPlaybackBackendKey,
                                preferences.titleVideoSettings["$sourceSystem:$initialId"], null,
                                com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable),
                            audioVisualizerModeKey = preferences.audioVisualizerModeKey,
                            audioPassthroughEnabled = preferences.mediaAudioPassthroughEnabled,
                            projectmPresetIntervalSeconds = preferences.projectmPresetIntervalSeconds,
                            projectmTransitionSeconds = preferences.projectmTransitionSeconds,
                            projectmQualityKey = preferences.projectmQualityKey,
                            projectmPresetCategoryKey = preferences.projectmPresetCategoryKey,
                        ).withSelectedRenderer(restorePosition = false).let(::withProgrammeArtwork)
                        this@TvheadendPlayerViewModel.artwork.requestTitleArt(listOf(entry.title), viewModelScope)
                    }
                }
                else -> {
                    channels = repository.channels()
                    if (!current()) return
                    val channel = channels.firstOrNull { it.uuid == currentChannelUuid }
                    if (channel == null) {
                        _uiState.value = TvheadendPlayerState.Error(
                            message = context.getString(com.ambient.tv.R.string.tvh_channel_not_found),
                            kind = TvheadendPlaybackErrorKind.CHANNEL_NOT_FOUND,
                        )
                    } else {
                        val (nowEvent, nextEvent) = cachedProgramInfo(channel.uuid)
                        if (!current()) return
                        val artwork = tvhPanelArtwork(null, channel.iconUrl)
                        val source = timeshifted(acquireStream(recovery = recovery, onReplacement = { expectedOwner = it },
                            open = { repository.liveStream(channel) }), channel.uuid)
                        if (!current()) return
                        _uiState.value = TvheadendPlayerState.Ready(
                            source = source,
                            channel = channel,
                            nowEvent = nowEvent,
                            nextEvent = nextEvent,
                            artworkUrl = artwork.first,
                            artworkFallbackUrls = artwork.second,
                            playbackBackendKey = preferences.tvheadendPlaybackBackendKey,
                            audioVisualizerModeKey = preferences.audioVisualizerModeKey,
                            audioPassthroughEnabled = preferences.mediaAudioPassthroughEnabled,
                            projectmPresetIntervalSeconds = preferences.projectmPresetIntervalSeconds,
                            projectmTransitionSeconds = preferences.projectmTransitionSeconds,
                            projectmQualityKey = preferences.projectmQualityKey,
                            projectmPresetCategoryKey = preferences.projectmPresetCategoryKey,
                        ).withSelectedRenderer(restorePosition = false).let(::withProgrammeArtwork)
                    }
                }
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error;
            if (!current()) return
            pendingSourceReplacement?.let(BackgroundPlaybackSession::cancelSourceReplacement)
            val channelName = channels.firstOrNull { it.uuid == currentChannelUuid }?.name
            _uiState.value = TvheadendPlayerState.Error(
                message = error.message ?: context.getString(com.ambient.tv.R.string.tvh_playback_failed),
                kind = if (kind == "channel") TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE else TvheadendPlaybackErrorKind.RECORDING_UNAVAILABLE,
                channelName = channelName,
            )
        }
    }

    private suspend fun acquireStream(
        pendingMetadata: PlaybackMetadata? = null,
        recovery: PlaybackRecoveryRequests.Ticket? = null,
        onReplacement: ((PlaybackRecoveryOwner) -> Unit)? = null,
        open: suspend () -> TvhPlaybackSource,
    ): TvhPlaybackSource {
        val owner = BackgroundPlaybackSession.recoveryOwner()
        fun currentSource() = sourceIdentity == playbackAvailability.routeIdentity(Destinations.tvhPlayer("channel", "", sourceId))
        check(currentSource() && playbackAvailability.checkLive(sourceId, kind,
            if (kind == "channel") currentChannelUuid else initialId).allowed) { "TV source unavailable" }
        val job = currentCoroutineContext()[Job]
        return withContext(NonCancellable) { streamMutex.withLock {
            if (job?.isActive == false || !owner.matches(BackgroundPlaybackSession.recoveryOwner()) ||
                recovery != null && !currentRecovery(recovery)) throw CancellationException()
            val previous = BackgroundPlaybackSession.snapshot.value.metadata?.liveTvSession
            val replacement = BackgroundPlaybackSession.beginSourceReplacement(
                replacementMetadata = pendingMetadata,
                playWhenReadyOverride = true.takeIf { changingChannel },
            )
            pendingSourceReplacement = replacement
            if (recovery != null && !recoveryRequests.transfer(recovery, owner, BackgroundPlaybackSession.recoveryOwner())) {
                BackgroundPlaybackSession.cancelSourceReplacement(replacement)
                throw CancellationException()
            }
            onReplacement?.invoke(BackgroundPlaybackSession.recoveryOwner())
            try {
                suspendResult { previous?.report(0, false, true) }
                if (ownedSession !== previous) suspendResult { ownedSession?.report(0, false, true) }
                ownedSession = null
                if (job?.isActive == false || !BackgroundPlaybackSession.isSourceReplacement(replacement)) throw CancellationException()
                val stream = open()
                if (job?.isActive == false || !currentSource() || !BackgroundPlaybackSession.isSourceReplacement(replacement)) {
                    suspendResult { stream.session?.report(0, false, true) }
                    throw CancellationException()
                }
                ownedSession = stream.session
                stream
            } catch (error: Throwable) {
                if (job?.isActive == true && !BackgroundPlaybackSession.isSourceReplacement(replacement) &&
                    !BackgroundPlaybackSession.snapshot.value.active) {
                    _uiState.value = TvheadendPlayerState.Stopped
                }
                val failedOwner = BackgroundPlaybackSession.recoveryOwner()
                val wasOwned = BackgroundPlaybackSession.isSourceReplacement(replacement)
                BackgroundPlaybackSession.cancelSourceReplacement(replacement)
                if (wasOwned) {
                    val stoppedOwner = BackgroundPlaybackSession.recoveryOwner()
                    if (recovery != null) recoveryRequests.transfer(recovery, failedOwner, stoppedOwner)
                    onReplacement?.invoke(stoppedOwner)
                }
                throw error
            }
        } }
    }

    /** Live channels play through the on-device timeshift buffer when it is on and the stream is MPEG-TS. */
    private suspend fun timeshifted(source: TvhPlaybackSource, channelUuid: String): TvhPlaybackSource {
        if (!source.isLive || kind != "channel") return source
        preferences.initializeTimeshiftStorage(context)
        val megabytes = if (preferences.liveTimeshiftEnabled) preferences.liveTimeshiftMb else 0
        if (megabytes <= 0) { com.ambient.tv.livetv.LiveTimeshift.stop(); return source }
        val buffer = com.ambient.tv.livetv.LiveTimeshift.start(context, Destinations.tvhPlayer(kind, channelUuid, sourceId),
            source.url, source.headers, megabytes.toLong() * 1024 * 1024) ?: return source
        val (url, anchor) = buffer.liveUrl()
        com.ambient.tv.livetv.LiveTimeshift.setAnchor(anchor)
        // The loopback stream needs no upstream credentials.
        return source.copy(url = url, headers = emptyMap())
    }

    private suspend fun playGrowingRecording(ready: TvheadendPlayerState.Ready, entry: LiveTvRecording): Boolean {
        var buffer: RecordingPlaybackBuffer? = null
        var installed = false
        try {
            val source = repository.recordingStream(entry)
            val opened = withContext(Dispatchers.IO) {
                RecordingPlaybackBuffer.open(recordingClient, source, entry) {
                    runBlocking { repository.upcomingRecordings(true).any { it.uuid == entry.uuid } }
                }.also { buffer = it }.liveUrl()
            }
            currentCoroutineContext().ensureActive()
            val latest = _uiState.value as? TvheadendPlayerState.Ready ?: return false
            if (changingChannel || latest.channel?.uuid != ready.channel?.uuid || latest.source.url != ready.source.url) return false
            val playback = acquireStream(open = { source.copy(url = opened.first, headers = emptyMap(), isLive = true,
                durationMs = null, startPositionMs = 0) })
            LiveTimeshift.useRecording(Destinations.tvhPlayer(kind, currentChannelUuid, sourceId), requireNotNull(buffer), opened.second)
            installed = true
            _uiState.value = latest.copy(source = playback, playingRecording = entry)
            return true
        } finally {
            if (!installed) buffer?.stop()
        }
    }

    private var seekJob: Job? = null

    /** Reopens the local buffer or server recording at a wall-clock moment. */
    fun seekTimeshift(wallMs: Long?, onComplete: ((Boolean) -> Unit)? = null, stillCurrent: () -> Boolean = { true }) {
        if (!stillCurrent()) { onComplete?.invoke(false); return }
        val ready = _uiState.value as? TvheadendPlayerState.Ready ?: run { onComplete?.invoke(false); return }
        val buffer = LiveTimeshift.current ?: run { onComplete?.invoke(false); return }
        seekJob?.cancel()
        // Enter the finally block even if the ViewModel is cleared immediately after this call.
        seekJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var applied = false
            try {
                if (wallMs == null && buffer.finished && ready.playingRecording != null) {
                    val channel = ready.channel ?: return@launch
                    if (changingChannel) return@launch
                    changingChannel = true
                    try {
                        val source = timeshifted(acquireStream(open = { repository.liveStream(channel) }), channel.uuid)
                        val (now, next) = loadProgramInfo(channel.uuid)
                        if (!stillCurrent()) return@launch
                        _uiState.value = withProgrammeArtwork(ready.copy(source = source, playingRecording = null, nowEvent = now, nextEvent = next))
                        applied = true
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.tvh_playback_failed))
                    } finally { changingChannel = false }
                    return@launch
                }
                val result = suspendResult { withContext(Dispatchers.IO) {
                    if (wallMs == null) buffer.liveUrl() else buffer.urlAt(wallMs)
                } }
                val (url, anchor) = result.getOrElse {
                    com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                        key = "tvh-recording-seek", message = com.ambient.tv.R.string.live_recording_seek_failed,
                        phase = com.ambient.tv.notifications.NoticePhase.ERROR, kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                    ))
                    return@launch
                }
                val latest = _uiState.value as? TvheadendPlayerState.Ready ?: return@launch
                if (!stillCurrent() || LiveTimeshift.current !== buffer || latest.source.url != ready.source.url || changingChannel) return@launch
                if (url == ready.source.url) {
                    applied = true
                    return@launch
                }
                BackgroundPlaybackSession.beginSourceReplacement(playWhenReadyOverride = true)
                LiveTimeshift.setAnchor(anchor)
                _uiState.value = latest.copy(source = latest.source.copy(url = url))
                applied = true
            } finally {
                onComplete?.invoke(applied)
            }
        }
    }

    override fun onCleared() {
        cancelRecovery()
        if (com.ambient.tv.livetv.LiveTimeshift.seekHandler === timeshiftSeekHandler) com.ambient.tv.livetv.LiveTimeshift.seekHandler = null
        if (com.ambient.tv.livetv.LiveTimeshift.resumeSeekHandler === timeshiftResumeSeekHandler) com.ambient.tv.livetv.LiveTimeshift.resumeSeekHandler = null
        // Leaving during tune must retire the pending session immediately. A late response
        // still closes its server stream, but cannot revive playback after navigation away.
        pendingSourceReplacement?.let(BackgroundPlaybackSession::cancelSourceReplacement)
        val session = ownedSession
        if (session != null && BackgroundPlaybackSession.snapshot.value.metadata?.liveTvSession !== session) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { suspendResult { session.report(0, false, true) } }
        }
        super.onCleared()
    }

    private fun tvhPanelArtwork(primary: String?, fallback: String?): Pair<String?, List<String>> {
        val candidates = listOfNotNull(primary, fallback).filter(String::isNotBlank).distinct()
        return candidates.firstOrNull() to candidates.drop(1)
    }

    /** Resolve art without changing the active stream, seek position or OSD focus identity. */
    private fun withHbbtvMetadata(state: TvheadendPlayerState.Ready): TvheadendPlayerState.Ready {
        val hbbtv = repository as? TvheadendLiveTvRepository ?: return state
        val channel = state.channel ?: return state
        if (registry.displayCacheIdentity(repository) == null) return state
        val enriched = hbbtv.enrichHbbtvChannels(listOf(channel)).single()
        return if (enriched === channel) state else state.copy(channel = enriched)
    }

    private fun withProgrammeArtwork(original: TvheadendPlayerState.Ready): TvheadendPlayerState.Ready {
        val state = withHbbtvMetadata(original)
        val entry = state.recordingArtSource
        val programmeArt = when {
            entry != null -> liveTvRecordingArt(entry, emptyList(), emptyList(), artwork.titleArt.value)
            state.nowEvent != null -> liveTvProgrammeArt(state.nowEvent, listOfNotNull(state.channel), artwork.titleArt.value)
            else -> null
        }
        val urls = listOfNotNull(programmeArt?.url, entry?.fanartUrl, entry?.imageUrl,
            state.nowEvent?.imageUrl, state.channel?.iconUrl).filter(String::isNotBlank).distinct()
        if (state.artworkUrl == urls.firstOrNull() && state.artworkFallbackUrls == urls.drop(1)) return state
        return state.copy(artworkUrl = urls.firstOrNull(), artworkFallbackUrls = urls.drop(1))
    }

    private suspend fun cachedProgramInfo(channelUuid: String): Pair<TvhEpgEvent?, TvhEpgEvent?> {
        val now = System.currentTimeMillis() / 1000L
        val memory = registry.browseState(repository).programmePair(channelUuid, now)
        val local = if (memory.first != null) memory else {
            val events = suspendResult { repository.cachedChannelGuideEvents(channelUuid, now - 60L, 8) }
                .getOrNull().orEmpty()
            liveTvProgrammePair(events, channelUuid, now)
        }
        artwork.restoreCachedTitleArt(local.first?.title)
        return local
    }

    private suspend fun loadProgramInfo(channelUuid: String): Pair<TvhEpgEvent?, TvhEpgEvent?> {
        val now = System.currentTimeMillis() / 1000L
        val result = suspendResult { repository.channelEpgEvents(channelUuid, startEpochSeconds = now - 60L, windowHours = 8) }
        if (result.isFailure) {
            val ready = _uiState.value as? TvheadendPlayerState.Ready
            if (ready?.channel?.uuid == channelUuid && ready.nowEvent?.isLive(now) == true)
                return ready.nowEvent to ready.nextEvent
            return cachedProgramInfo(channelUuid)
        }
        val pair = liveTvProgrammePair(result.getOrThrow(), channelUuid, now)
        artwork.restoreCachedTitleArt(pair.first?.title)
        return pair
    }

    fun retry() {
        if (_uiState.value !is TvheadendPlayerState.Error) return
        serverUnreachableRetryAttempted = false
        recoverServerPlayback(manual = true)
    }

    val preferredAudioLanguage: String? get() = preferences.playbackAudioLanguage
    val preferredSubtitleLanguage: String? get() = preferences.preferredSubtitleLanguage
    val subtitlesEnabled: Boolean get() = preferences.subtitlesEnabled
    val forcedSubtitlesEnabled: Boolean get() = preferences.forcedSubtitlesEnabled
    val playbackBackendKey: String get() = preferences.tvheadendPlaybackBackendKey
    val displayRefreshAdjustmentKey: String get() = preferences.displayRefreshAdjustmentKey
    val preferredDisplayModeKey: String get() = preferences.preferredDisplayModeKey
    val displayModeWhitelist: Set<String> get() = preferences.displayModeWhitelist
    val allowDoubleRefreshRate: Boolean get() = preferences.allowDoubleRefreshRate
    val allowThreeTwoPulldown: Boolean get() = preferences.allowThreeTwoPulldown
    val displaySwitchPauseMs: Int get() = preferences.displaySwitchPauseMs
    val seekJumpMs: Long get() = preferences.bigSeekJumpSeconds * 1000L
    val tvheadendDeinterlaceModeKey: String get() = preferences.tvheadendDeinterlaceModeKey
    val tvheadendDeinterlaceFilterKey: String get() = preferences.tvheadendDeinterlaceFilterKey
    val tvheadendMpvDeinterlaceFilterKey: String get() = preferences.tvheadendMpvDeinterlaceFilterKey
    val mpvVideoOutputModeKey: String get() = preferences.mpvVideoOutputModeKey
    val vlcScalingFilterKey: String get() = preferences.vlcScalingFilterKey

    fun rememberAudioLanguage(language: String?) {
        preferences.audioLanguageKey = language ?: LanguagePreferences.AUTO
    }



    private var serverUnreachableRetryAttempted = false

    /** Why TVHeadend cannot play: without Wake-on-LAN nothing was (or could be) woken. */
    private fun tvheadendUnreachableMessage(): String = context.getString(
        if (preferences.tvheadendAutoWakeEnabled && !preferences.tvheadendMacAddress.isNullOrBlank()) com.ambient.tv.R.string.tvh_unreachable_wake_failed
        else com.ambient.tv.R.string.tvh_unreachable_no_wake)

    fun reportServerUnreachable(reason: String = "") {
        if (changingChannel) return
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        if (sourceIdentity != playbackAvailability.routeIdentity(recoveryRoute())) return
        val failedOwner = BackgroundPlaybackSession.recoveryOwner()
        if (!failedOwner.owns(recoveryRoute(), sourceIdentity) || failedOwner.replacingSource) return
        playbackAvailability.invalidateLive(sourceId)
        if (serverUnreachableRetryAttempted) {
            cancelRecovery()
            val owner = BackgroundPlaybackSession.recoveryOwner()
            if (owner.owns(recoveryRoute(), sourceIdentity)) {
                BackgroundPlaybackSession.rememberRecoveryPosition(owner)
                BackgroundPlaybackSession.stopForRecovery(owner, recoveryRoute(), sourceIdentity)
            }
            _uiState.value = TvheadendPlayerState.Error(
                message = reason.ifBlank { if (sourceSystem == "tvheadend") tvheadendUnreachableMessage() else context.getString(com.ambient.tv.R.string.player_server_unreachable) },
                kind = TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE,
                channelName = current.channel?.name,
            )
            return
        }
        serverUnreachableRetryAttempted = true
        recoverServerPlayback(manual = false)
    }

    private fun recoveryRoute() = Destinations.tvhPlayer(kind, if (kind == "channel") currentChannelUuid else initialId, sourceId)
    private fun recoveryTarget() = PlaybackRecoveryRequests.Target(recoveryRoute(), playbackAvailability.routeIdentity(recoveryRoute()))
    private fun currentRecovery(ticket: PlaybackRecoveryRequests.Ticket): Boolean =
        recoveryRequests.current(ticket, recoveryTarget(), BackgroundPlaybackSession.recoveryOwner())

    private fun cancelRecovery() {
        recoveryRequests.cancel()
        recoveryTicket = null
        recoveryJob?.cancel()
        recoveryJob = null
        fallbackJob?.cancel()
        fallbackJob = null
    }

    private fun cancelStaleRecovery() {
        val ticket = recoveryTicket ?: return
        if (currentRecovery(ticket)) return
        cancelRecovery()
        _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.browse_playback_unavailable))
    }

    fun onPlaybackScreenDisposed() {
        val interrupted = recoveryTicket != null || loadingJob?.isActive == true || zapJob?.isActive == true || fallbackJob?.isActive == true
        loadingJob?.cancel()
        zapJob?.cancel()
        seekJob?.cancel()
        pendingSourceReplacement?.let(BackgroundPlaybackSession::cancelSourceReplacement)
        cancelRecovery()
        if (interrupted) _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.player_server_unreachable))
    }

    private fun accessFailureMessage(result: com.ambient.tv.data.browse.PlaybackAccessResult): String =
        if (result.authRequired) context.getString(com.ambient.tv.R.string.offline_playback_auth, result.name)
        else context.getString(com.ambient.tv.R.string.offline_playback_unavailable, result.name)

    private fun recoverServerPlayback(manual: Boolean) {
        cancelRecovery()
        loadingJob?.cancel()
        seekJob?.cancel()
        val route = recoveryRoute()
        if (sourceIdentity != playbackAvailability.routeIdentity(route)) {
            _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.browse_playback_unavailable))
            return
        }
        val channelName = (_uiState.value as? TvheadendPlayerState.Ready)?.channel?.name
            ?: channels.firstOrNull { it.uuid == currentChannelUuid }?.name
        val owner = BackgroundPlaybackSession.recoveryOwner()
        if (owner.owns(route, sourceIdentity)) {
            BackgroundPlaybackSession.rememberRecoveryPosition(owner)
            BackgroundPlaybackSession.stopForRecovery(owner, route, sourceIdentity)
        }
        savedResumeRequest.skip()
        val id = if (kind == "channel") currentChannelUuid else initialId
        val ticket = recoveryRequests.begin(PlaybackRecoveryRequests.Target(route, sourceIdentity), BackgroundPlaybackSession.recoveryOwner())
        recoveryTicket = ticket
        val allowWake = manual || playbackAvailability.automaticLiveWakeAllowed(sourceId)
        _uiState.value = if (manual) TvheadendPlayerState.Loading else TvheadendPlayerState.Error(
            context.getString(if (allowWake) com.ambient.tv.R.string.player_server_unreachable_retrying
                else com.ambient.tv.R.string.player_server_unreachable_rechecking),
            TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE, channelName)
        recoveryJob = viewModelScope.launch {
            try {
                val access = playbackAvailability.checkLive(sourceId, kind, id, retry = true, allowWake = allowWake)
                if (!currentRecovery(ticket)) return@launch
                if (access.allowed) {
                    repository.invalidateAll()
                    if (!currentRecovery(ticket)) return@launch
                    fallbackAttempted = false
                    loadPlayback(ticket)
                } else {
                    BackgroundPlaybackSession.stopForRecovery(ticket.owner, route, sourceIdentity)
                    _uiState.value = TvheadendPlayerState.Error(accessFailureMessage(access),
                        TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE, channelName)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (currentRecovery(ticket)) {
                    BackgroundPlaybackSession.stopForRecovery(ticket.owner, route, sourceIdentity)
                    _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.player_server_unreachable),
                        TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE, channelName)
                }
            } finally {
                recoveryRequests.finish(ticket)
                if (recoveryTicket === ticket) { recoveryTicket = null; recoveryJob = null }
            }
        }
    }

    fun reportHeapExhaustion() {
        if (changingChannel) return
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        val owner = BackgroundPlaybackSession.recoveryOwner()
        val route = recoveryRoute()
        if (!owner.owns(route, sourceIdentity) || owner.replacingSource) return
        cancelRecovery()
        _uiState.value = TvheadendPlayerState.Error(
            message = context.getString(com.ambient.tv.R.string.player_out_of_memory),
            channelName = current.channel?.name,
        )
        BackgroundPlaybackSession.rememberRecoveryPosition(owner)
        BackgroundPlaybackSession.stopForRecovery(owner, route, sourceIdentity)
    }

    fun requestPlaybackFallback(reason: String) {
        if (changingChannel) return
        if (com.ambient.tv.ui.player.playbackFailureKind(null, null, reason) == com.ambient.tv.ui.player.PlaybackFailureKind.AUDIO) {
            requestAudioFallback(reason)
        } else recoverPlayback(reason, allowServerProfile = videoFailureConfirmed)
    }

    fun requestAudioFallback(reason: String) {
        if (changingChannel) return
        videoFailureConfirmed = false
        recoverPlayback(reason, allowServerProfile = false)
    }

    fun requestVideoFallback(reason: String) {
        if (changingChannel) return
        videoFailureConfirmed = true
        recoverPlayback(reason, allowServerProfile = true)
    }

    private fun recoverPlayback(reason: String, allowServerProfile: Boolean, connectionChecked: Boolean = false) {
        if (PlaybackServerUnreachable.isNetworkish(null, reason)) {
            reportServerUnreachable(reason)
            return
        }
        if (!connectionChecked && com.ambient.tv.ui.player.ambiguousNativePlaybackFailure(
                reason, context.getString(com.ambient.tv.R.string.vlc_playback_error))) {
            probeNativePlaybackFailure(reason, allowServerProfile)
            return
        }

        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        val active = if (current.playbackBackendKey == "auto") "media3" else current.playbackBackendKey
        localFallbackBackends.add(active)
        val local = com.ambient.tv.ui.player.LocalAudioFallbackPolicy.nextBackend(
            active, localFallbackBackends,
            com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable,
            vlcAvailable = com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable,
            enabled = (com.ambient.tv.ui.player.playbackProfileAudio(BackgroundPlaybackSession.activeHandle())?.options
                ?: (com.ambient.tv.ui.player.TitleVideoSettingsStore.load(context, metadata(current))?.audio
                    ?: com.ambient.tv.ui.player.ResolutionVideoProfileStore.load(context, metadata(current))?.audio
                    ?: preferences.audioSettings).currentForRoute(
                        com.ambient.tv.ui.player.AudioPassthroughPolicy.probeCached(context).profile)).localFallback != "off",
            dynamicRange = "dolby vision".takeIf { current.sourceHdrStandard == com.ambient.tv.ui.player.HdrStandard.DOLBY_VISION },
        )
        if (local != null) {
            _uiState.value = current.copy(recoveryRendererKey = local).withSelectedRenderer(current.source.startPositionMs)
            return
        }
        if (!allowServerProfile) {
            _uiState.value = TvheadendPlayerState.Error(
                message = context.getString(com.ambient.tv.R.string.player_local_audio_failed),
                channelName = current.channel?.name,
            )
            return
        }
        if (kind != "channel") {
            if (reason.isNotBlank()) {
                _uiState.value = TvheadendPlayerState.Error(
                    message = reason,
                    kind = TvheadendPlaybackErrorKind.RECORDING_UNAVAILABLE,
                    channelName = current.channel?.name,
                )
            }
            return
        }
        if (fallbackAttempted) {
            if (reason.isNotBlank()) {
                _uiState.value = TvheadendPlayerState.Error(
                    message = reason,
                    kind = TvheadendPlaybackErrorKind.CHANNEL_UNAVAILABLE,
                    channelName = current.channel?.name,
                )
            }
            return
        }
        val channel = current.channel ?: return
        var expectedOwner = BackgroundPlaybackSession.recoveryOwner()
        val route = recoveryRoute()
        fun currentRequest() = expectedOwner.matches(BackgroundPlaybackSession.recoveryOwner()) &&
            recoveryRoute() == route && sourceIdentity == playbackAvailability.routeIdentity(route)
        fallbackJob = viewModelScope.launch {
            fallbackAttempted = true
            suspendResult {
                val currentProfile = current.source.streamProfile
                val profiles = repository.streamProfiles()
                if (!currentRequest()) throw CancellationException()
                val candidates = profiles
                    .filterNot { it.name.equals(currentProfile, ignoreCase = true) }
                    .sortedByDescending { profile -> tvheadendFallbackProfileRank(profile.name, profile.profileClass) }
                val selected = candidates.firstOrNull() ?: error(reason.ifBlank { context.getString(com.ambient.tv.R.string.tvh_no_fallback_profile) })
                val source = timeshifted(acquireStream(onReplacement = { expectedOwner = it },
                    open = { repository.liveStream(channel, selected.name) }), channel.uuid)
                currentCoroutineContext().ensureActive()
                if (!currentRequest()) throw CancellationException()
                source
            }.fold(
                onSuccess = { source -> if (currentRequest()) _uiState.value = current.copy(source = source, channel = channel, sourceHdrStandard = null) },
                onFailure = { error ->
                    if (!currentRequest()) return@fold
                    val message = error.message ?: reason.ifBlank { context.getString(com.ambient.tv.R.string.tvh_playback_failed) }
                    _uiState.value = TvheadendPlayerState.Error(
                        message = message,
                        kind = TvheadendPlaybackErrorKind.CHANNEL_UNAVAILABLE,
                        channelName = channel.name,
                    )
                },
            )
        }
    }

    private fun probeNativePlaybackFailure(reason: String, allowServerProfile: Boolean) {
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        val owner = BackgroundPlaybackSession.recoveryOwner()
        val route = recoveryRoute()
        if (!owner.owns(route, sourceIdentity) || owner.replacingSource ||
            sourceIdentity != playbackAvailability.routeIdentity(route)) return
        cancelRecovery()
        BackgroundPlaybackSession.rememberRecoveryPosition(owner)
        val ticket = recoveryRequests.begin(PlaybackRecoveryRequests.Target(route, sourceIdentity), owner)
        recoveryTicket = ticket
        val id = if (kind == "channel") currentChannelUuid else initialId
        _uiState.value = TvheadendPlayerState.Error(context.getString(com.ambient.tv.R.string.player_server_unreachable_rechecking),
            TvheadendPlaybackErrorKind.SERVER_UNAVAILABLE, current.channel?.name)
        recoveryJob = viewModelScope.launch {
            try {
                val access = suspendResult { playbackAvailability.checkLive(sourceId, kind, id, retry = true, allowWake = false) }.getOrNull()
                if (!currentRecovery(ticket)) return@launch
                recoveryRequests.finish(ticket)
                recoveryTicket = null
                recoveryJob = null
                _uiState.value = current
                if (access?.allowed == true) recoverPlayback(reason, allowServerProfile, connectionChecked = true)
                else reportServerUnreachable(reason)
            } finally {
                recoveryRequests.finish(ticket)
                if (recoveryTicket === ticket) { recoveryTicket = null; recoveryJob = null }
            }
        }
    }

    fun switchPlaybackBackend(key: String, positionMs: Long, makeGlobal: Boolean) {
        if (changingChannel) return
        val normalized = key.takeIf { it in setOf("auto", "media3", "vlc", "mpv") } ?: "auto"
        if (normalized == "mpv" && !com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable) return
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        if (!com.ambient.tv.ui.player.currentPlayerRendererAvailability(metadata(current)).canSelect(normalized)) return
        cancelRecovery()
        if (makeGlobal) preferences.tvheadendPlaybackBackendKey = normalized
        // Only this explicit action changes the manual choice. Recovery stays session-local.
        BackgroundPlaybackSession.cancelResumeRewind()
        _uiState.value = current.copy(manualRendererKey = normalized, recoveryRendererKey = null)
            .withSelectedRenderer(positionMs)
    }

    private fun TvheadendPlayerState.Ready.withSelectedRenderer(positionMs: Long = source.startPositionMs, restorePosition: Boolean = true): TvheadendPlayerState.Ready {
        val selected = selectLiveRenderer(
            default = preferences.tvheadendPlaybackBackendKey,
            channel = com.ambient.tv.ui.player.TitleVideoSettingsStore.load(context, metadata(this)),
            profiles = preferences.resolutionVideoProfiles,
            widthKey = com.ambient.tv.data.local.VideoResolutionClass.key(sourceWidth),
            live = source.isLive,
            manual = manualRendererKey,
            recovery = recoveryRendererKey,
            dolbyVision = sourceHdrStandard == com.ambient.tv.ui.player.HdrStandard.DOLBY_VISION,
            mpvAvailable = com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable,
            vlcAvailable = com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable,
        )
        val change = com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(playbackBackendKey) !=
            com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(selected.key)
        val recordingBuffer = LiveTimeshift.current?.takeIf { it.recordingId != null && it.recordingId == playingRecording?.uuid }
        val resumedSource = if (change && restorePosition && recordingBuffer != null) {
            val elapsed = com.ambient.tv.ui.player.rendererSwitchPositionMs(
                BackgroundPlaybackSession.currentStatus()?.positionMs, positionMs,
                com.ambient.tv.ui.player.rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()))
            val wall = (LiveTimeshift.anchor.value ?: recordingBuffer.oldestWallMs) + elapsed.coerceAtLeast(0L)
            val (url, anchor) = recordingBuffer.urlAt(wall)
            LiveTimeshift.setAnchor(anchor)
            source.copy(url = url, startPositionMs = 0L)
        } else if (!change || !restorePosition) source else source.copy(startPositionMs = if (source.isLive) 0L else
            com.ambient.tv.ui.player.rendererSwitchPositionMs(
                BackgroundPlaybackSession.currentStatus()?.positionMs, positionMs,
                com.ambient.tv.ui.player.rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle())))
        return copy(source = resumedSource, playbackBackendKey = selected.key, rendererOrigin = selected.origin)
    }

    fun applySourceHdrFromRuntime(standard: com.ambient.tv.ui.player.HdrStandard?) {
        if (changingChannel) return
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        if (current.sourceHdrStandard == standard) return
        // Re-evaluate even if geometry was already received. Late Dolby Vision wins over any
        // preset/manual/recovery engine without replacing the user's stored preference.
        _uiState.value = current.copy(sourceHdrStandard = standard).withSelectedRenderer()
    }

    fun applyResolutionProfileFromRuntime(width: Int, height: Int, positionMs: Long) {
        if (changingChannel) return
        val current = _uiState.value as? TvheadendPlayerState.Ready ?: return
        if (width <= 0 || height <= 0 || (current.sourceWidth == width && current.sourceHeight == height)) return
        _uiState.value = current.copy(sourceWidth = width, sourceHeight = height).withSelectedRenderer(positionMs)
    }

    fun zap(delta: Int) {
        if (delta == 0 || !canZap) return
        cancelRecovery()
        loadingJob?.cancel()
        val outgoingOwner = BackgroundPlaybackSession.recoveryOwner()
        val outgoingChannel = currentChannelUuid
        fun current() = outgoingOwner.matches(BackgroundPlaybackSession.recoveryOwner()) &&
            currentChannelUuid == outgoingChannel && sourceIdentity == playbackAvailability.routeIdentity(recoveryRoute())
        zapJob = viewModelScope.launch {
            changingChannel = true
            try {
                if (channels.isEmpty()) {
                    // Without the list zapping cannot move, but the current channel is fine:
                    // keep it playing and say why the key did nothing.
                    channels = runCatching { repository.channels() }.getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                            "tvh:channels", com.ambient.tv.R.string.notice_channel_list_failed,
                            phase = com.ambient.tv.notifications.NoticePhase.ERROR,
                            kind = com.ambient.tv.notifications.NoticeKind.LIBRARY, interruptPlayback = false,
                        ))
                        return@launch
                    }
                }
                if (!current()) return@launch
                if (channels.isEmpty()) return@launch
                val ring = zapChannels(channels, zapOrder)
                val currentIndex = ring.indexOfFirst { it.uuid == currentChannelUuid }.let { if (it < 0) 0 else it }
                val nextIndex = ((currentIndex + delta) % ring.size + ring.size) % ring.size
                val channel = ring[nextIndex]
                if (channel.uuid == currentChannelUuid) return@launch
                val access = playbackAvailability.checkLive(sourceId, "channel", channel.uuid)
                if (!current()) return@launch
                if (!access.allowed) {
                    com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                        key = "playback:unavailable", message = com.ambient.tv.R.string.browse_playback_unavailable,
                        phase = com.ambient.tv.notifications.NoticePhase.ERROR,
                        kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                    ))
                    return@launch
                }
                // Retain the OSD while acquireStream serially retires the upstream session.
                // PlaybackSessionContent suppresses EOF during the replacement.
                val (nowEvent, nextEvent) = cachedProgramInfo(channel.uuid)
                if (!current()) return@launch
                pendingProgramme = channel.uuid to (nowEvent to nextEvent)
                currentChannelUuid = channel.uuid
                serverUnreachableRetryAttempted = false
                fallbackAttempted = false
                localFallbackBackends.clear()
                videoFailureConfirmed = false
                // Replace global metadata *before* acquiring the new stream. Otherwise
                // mini-player, external controls and notifications still show the old channel.
                val pendingArt = nowEvent?.let { liveTvProgrammeArt(it, listOf(channel), artwork.titleArt.value) }
                val pendingMetadata = PlaybackMetadata(
                    route = Destinations.tvhPlayer(kind, channel.uuid, sourceId),
                    title = nowEvent?.title ?: channel.name,
                    source = sourceSystem,
                    mediaId = channel.uuid,
                    artworkUrl = pendingArt?.url ?: channel.iconUrl,
                    artworkHeaders = repository.authHeaders(),
                    artworkAspectRatio = if (pendingArt != null && !pendingArt.logo) 16f / 9f else 1f,
                    isLive = true,
                    hasVideo = channel.kind != LiveTvChannelKind.RADIO,
                    liveTvSourceId = sourceId,
                    sourceAccessIdentity = sourceIdentity,
                )
                var replacementOwner: PlaybackRecoveryOwner? = null
                val source = timeshifted(acquireStream(
                    open = { repository.liveStream(channel) },
                    pendingMetadata = pendingMetadata,
                    onReplacement = { replacementOwner = it },
                ), channel.uuid)
                currentCoroutineContext().ensureActive()
                if (replacementOwner?.matches(BackgroundPlaybackSession.recoveryOwner()) != true ||
                    sourceIdentity != playbackAvailability.routeIdentity(recoveryRoute())) return@launch
                val artwork = tvhPanelArtwork(null, channel.iconUrl)
                _uiState.value = TvheadendPlayerState.Ready(
                    source = source,
                    channel = channel,
                    nowEvent = nowEvent,
                    nextEvent = nextEvent,
                    artworkUrl = artwork.first,
                    artworkFallbackUrls = artwork.second,
                    playbackBackendKey = preferences.tvheadendPlaybackBackendKey,
                    audioVisualizerModeKey = preferences.audioVisualizerModeKey,
                    audioPassthroughEnabled = preferences.mediaAudioPassthroughEnabled,
                    projectmPresetIntervalSeconds = preferences.projectmPresetIntervalSeconds,
                    projectmTransitionSeconds = preferences.projectmTransitionSeconds,
                    projectmQualityKey = preferences.projectmQualityKey,
                    projectmPresetCategoryKey = preferences.projectmPresetCategoryKey,
                    channelOrder = zapOrder,
                ).withSelectedRenderer(restorePosition = false).let(::withProgrammeArtwork)
                pendingProgramme = null
                // Live TV and the Guide focus this channel when the player is left.
                com.ambient.tv.livetv.LiveTvReturnFocus.watched(repository.source.id, channel.uuid)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val channelName = channels.firstOrNull { it.uuid == currentChannelUuid }?.name
                _uiState.value = TvheadendPlayerState.Error(
                    message = error.message ?: context.getString(com.ambient.tv.R.string.tvh_channel_change_failed),
                    kind = TvheadendPlaybackErrorKind.CHANNEL_UNAVAILABLE,
                    channelName = channelName,
                )
            } finally {
                pendingProgramme = null
                changingChannel = false
            }
        }
    }
}

internal fun liveTvProgrammePair(events: List<TvhEpgEvent>, channelId: String, now: Long): Pair<TvhEpgEvent?, TvhEpgEvent?> {
    val channelEvents = events.filter { it.channelUuid == channelId }.sortedBy { it.startEpochSeconds }
    val current = channelEvents.firstOrNull { it.isLive(now) }
    return current to channelEvents.firstOrNull { it.startEpochSeconds >= (current?.stopEpochSeconds ?: now) }
}

/** The channels to zap through: [order] (the filtered view) where it still matches, else all. */
internal fun zapChannels(channels: List<TvhChannel>, order: List<String>?): List<TvhChannel> {
    if (order == null) return channels
    val byId = channels.associateBy { it.uuid }
    return order.mapNotNull(byId::get).ifEmpty { channels }
}

/**
 * Order of TVHeadend profiles for the video fallback. A video transcode (H.264) comes first.
 * Among equal video choices a profile that names surround audio (AC3, E-AC3, 5.1) wins over one
 * that names stereo, so the fallback does not mix a surround channel down without need.
 * The audio of a profile is configured on the server; only its name and class are visible here.
 */
internal fun tvheadendFallbackProfileRank(name: String, profileClass: String?): Int {
    val text = "$name ${profileClass.orEmpty()}".lowercase()
    val video = when {
        "h264" in text || "avc" in text -> 5
        "webtv" in text -> 4
        "matroska" in text -> 3
        "mpegts" in text || "mpeg-ts" in text -> 2
        "pass" in text -> 0
        else -> 1
    }
    val audio = when {
        listOf("eac3", "e-ac3", "ac3", "ac-3", "5.1", "7.1", "surround", "multichannel").any { it in text } -> 2
        listOf("stereo", "2ch", "2.0").any { it in text } -> 0
        else -> 1
    }
    return video * 10 + audio
}
