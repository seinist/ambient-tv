package com.ambient.tv.spotify

import android.content.Context
import android.content.Intent
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.spotify.playback.SpotifyPlaybackEngine
import com.ambient.tv.spotify.playback.SpotifyPlaybackEngineConfig
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.mobile.isTelevision
import com.ambient.tv.util.LocalNetworkAccess
import com.ambient.tv.util.suspendResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Spotify application facade.
 *
 * OAuth/catalog/library concerns use [SpotifyAuthManager] and [SpotifyWebApi]. Native in-app audio
 * goes exclusively through [SpotifyPlaybackEngine]. No caller outside the playback adapter needs to
 * know that the current engine is backed by librespot/Rusty.
 */
@Singleton
class SpotifyRuntime @Inject constructor() {
    private val current = MutableStateFlow<SpotifyRepository?>(null)
    val repository = current.asStateFlow()

    internal fun register(repository: SpotifyRepository) {
        current.value = repository
    }
}

@Singleton
class SpotifyRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val engine: SpotifyPlaybackEngine,
    private val api: SpotifyWebApi,
    private val auth: SpotifyAuthManager,
    private val playbackAvailability: com.ambient.tv.data.browse.PlaybackAvailability,
    runtime: SpotifyRuntime,
    private val browseReconnects: javax.inject.Provider<com.ambient.tv.data.browse.BrowseReconnects>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val webPlayback = MutableStateFlow(SpotifyWebPlaybackOverlay())
    val feedback = com.ambient.tv.notifications.OperationFeedbackReporter()
    private val _operationFeedback = MutableStateFlow<com.ambient.tv.notifications.OperationFeedback?>(null)
    val operationFeedback = _operationFeedback.asStateFlow()

    private fun clearCommandFeedback() {
        _operationFeedback.value = null
        webPlayback.update { it.copy(error = null) }
    }

    val playback: StateFlow<SpotifyPlaybackState> = combine(engine.state, webPlayback) { native, web ->
        projectSpotifyPlaybackState(native, web)
    }.stateIn(scope, SharingStarted.Eagerly, projectSpotifyPlaybackState(engine.state.value, webPlayback.value))

    val authState: StateFlow<SpotifyAuthState> = auth.state

    internal fun captureBrowseOwner(scope: () -> String) = auth.captureBrowseOwner(scope)
    internal fun publishBrowseOwner(owner: SpotifyBrowseOwner, scope: () -> String, block: () -> Unit): Boolean =
        auth.publishBrowseOwner(owner, scope, block)
    internal fun publishBrowseFailureForAccount(owner: SpotifyBrowseOwner, scope: () -> String, block: () -> Unit): Boolean =
        auth.publishBrowseFailureForAccount(owner, scope, block)
    internal fun requireBrowseOwner(owner: SpotifyBrowseOwner, scope: () -> String) {
        if (!publishBrowseOwner(owner, scope) {}) throw CancellationException("Spotify browse owner changed")
    }
    val nativeAvailable: Boolean
        get() = engine.available
    val webAuthorized: Boolean
        get() = auth.state.value.authorized

    private val _playbackTakeover = MutableStateFlow<SpotifyPlaybackTakeoverPrompt?>(null)
    val playbackTakeover: StateFlow<SpotifyPlaybackTakeoverPrompt?> = _playbackTakeover.asStateFlow()
    private val playbackStartsInFlight = java.util.concurrent.atomic.AtomicInteger(0)
    val shouldKeepReceiverInBackground: Boolean
        get() = playback.value.playing || playbackStartsInFlight.get() > 0

    init {
        // Keep Web API enrichments scoped to the current native session/track. This preserves the
        // immediate next-item fallback from librespot until the queue endpoint refreshes it.
        scope.launch {
            fun trackKey(state: SpotifyPlaybackState): Pair<String, String>? =
                state.current?.let { it.id to it.name }
            var previousTrackKey = trackKey(engine.state.value)
            engine.state.collect { state ->
                com.ambient.tv.data.browse.BrowseWorkBudget.musicPlaying = state.playing
                if (state.playing) com.ambient.tv.data.browse.BrowseWorkBudget.speculativeJob?.cancel()
                val currentTrackKey = trackKey(state)
                if (!state.connected) {
                    webPlayback.value = SpotifyWebPlaybackOverlay()
                } else if (currentTrackKey != previousTrackKey) {
                    _operationFeedback.value = null
                    webPlayback.update { it.copy(queue = null, positionMs = null, error = null) }
                } else {
                    webPlayback.update { it.copy(positionMs = null, error = null) }
                }
                previousTrackKey = currentTrackKey
            }
        }

        // A lost/revoked Web API authorization must also tear down the native receiver. Otherwise
        // the device can remain advertised in Spotify Connect after logout or refresh failure.
        scope.launch {
            var previous = auth.state.value
            auth.state.collect { state ->
                if (previous.authorized && !state.authorized) stop()
                if (state.authorized && (!previous.authorized || state.accountName != previous.accountName)) {
                    browseReconnects.get().request("spotify")
                }
                previous = state
            }
        }

        // Connect may arrive while Plex/Jellyfin/YouTube/TVHeadend/files are playing. In the
        // foreground we pause both sides and let the user decide. In the background there is no
        // safe visible dialog, so an actual Spotify PLAY command takes over deterministically.
        scope.launch {
            var previousConnected = playback.value.connected
            var previousPlaying = playback.value.playing
            playback.collect { state ->
                val background = BackgroundPlaybackSession.snapshot.value
                val backgroundWantsPlayback = background.active &&
                    (background.playing || BackgroundPlaybackSession.activeHandle()?.wantsToPlay() == true)
                val connectStarted = state.connected && !previousConnected
                val spotifyPlaybackStarted = state.playing && !previousPlaying
                val pending = _playbackTakeover.value

                when {
                    pending != null && !SpotifyPlaybackTakeoverUiPresence.foreground && state.playing -> {
                        _playbackTakeover.value = null
                        val current = BackgroundPlaybackSession.snapshot.value
                        if (ensureSpotifyPlaybackService()) {
                            if (current.active && current.generation == pending.backgroundGeneration) {
                                BackgroundPlaybackSession.stop()
                            }
                        } else {
                            engine.pause()
                            if (pending.resumeCurrentPlayback && current.active && current.generation == pending.backgroundGeneration) {
                                BackgroundPlaybackSession.play()
                            }
                        }
                    }
                    pending != null && !state.connected -> {
                        _playbackTakeover.value = null
                        val current = BackgroundPlaybackSession.snapshot.value
                        if (pending.resumeCurrentPlayback && current.active && current.generation == pending.backgroundGeneration) {
                            BackgroundPlaybackSession.play()
                        }
                    }
                    pending != null -> {
                        if (state.playing) engine.pause()
                    }
                    shouldPromptSpotifyTakeover(
                        background.active,
                        backgroundWantsPlayback,
                        SpotifyPlaybackTakeoverUiPresence.foreground,
                        connectStarted,
                        spotifyPlaybackStarted,
                    ) -> {
                        _playbackTakeover.value = SpotifyPlaybackTakeoverPrompt(
                            backgroundGeneration = background.generation,
                            title = background.metadata?.title.orEmpty(),
                            subtitle = background.metadata?.subtitle.orEmpty(),
                            resumeCurrentPlayback = backgroundWantsPlayback,
                        )
                        BackgroundPlaybackSession.pause()
                        engine.pause()
                    }
                    shouldAutoTakeOverInBackground(
                        background.active,
                        backgroundWantsPlayback,
                        SpotifyPlaybackTakeoverUiPresence.foreground,
                        spotifyPlaybackStarted,
                    ) -> {
                        if (ensureSpotifyPlaybackService()) {
                            BackgroundPlaybackSession.stop()
                        } else {
                            engine.pause()
                            BackgroundPlaybackSession.play()
                        }
                    }
                    background.active && !backgroundWantsPlayback && spotifyPlaybackStarted -> {
                        if (ensureSpotifyPlaybackService()) BackgroundPlaybackSession.stop() else engine.pause()
                    }
                    state.playing -> ensureSpotifyPlaybackService()
                }

                previousConnected = state.connected
                previousPlaying = state.playing
            }
        }
    }

    private fun ensureSpotifyPlaybackService(): Boolean {
        if (SpotifyPlaybackService.ensureRunning(context)) return true
        engine.pause()
        reportPlaybackError(R.string.spotify_background_start_denied)
        return false
    }

    private fun reportPlaybackError(message: Int) {
        // Do not expose provider exceptions, URLs, or credentials in UI feedback.
        webPlayback.update { it.copy(error = context.getString(message)) }
        val ticket = feedback.begin("spotify:command")
        _operationFeedback.value = feedback.complete(ticket, com.ambient.tv.notifications.OperationFeedback(
            ticket.key, "spotify:player", message, system = "spotify",
            kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
        ))
    }

    private data class ExplicitPlaybackHandoff(val generation: Long, val resumeOnFailure: Boolean)

    /**
     * Pause, but do not destroy, the current non-Spotify session while Spotify is validated.
     * The previous player is released only after Spotify accepts the start request.
     */
    private fun beginExplicitSpotifyPlayback(): ExplicitPlaybackHandoff? {
        _playbackTakeover.value = null
        val snapshot = BackgroundPlaybackSession.snapshot.value
        if (!snapshot.active) return null
        val wantsPlayback = snapshot.playing || BackgroundPlaybackSession.activeHandle()?.wantsToPlay() == true
        BackgroundPlaybackSession.pause()
        return ExplicitPlaybackHandoff(snapshot.generation, wantsPlayback)
    }

    private fun commitExplicitSpotifyPlayback(handoff: ExplicitPlaybackHandoff?) {
        if (handoff == null) return
        val current = BackgroundPlaybackSession.snapshot.value
        if (current.active && current.generation == handoff.generation) BackgroundPlaybackSession.stop()
    }

    private fun rollbackExplicitSpotifyPlayback(handoff: ExplicitPlaybackHandoff?) {
        if (handoff == null || !handoff.resumeOnFailure) return
        val current = BackgroundPlaybackSession.snapshot.value
        if (current.active && current.generation == handoff.generation) BackgroundPlaybackSession.play()
    }

    private suspend fun awaitSpotifyPlaybackStarted(timeoutMs: Long = PLAYBACK_START_TIMEOUT_MS): Boolean {
        if (playback.value.playing) return true
        return withTimeoutOrNull(timeoutMs) { playback.first { it.playing }; true } ?: false
    }

    private suspend fun awaitSpotifyReceiverConnected(timeoutMs: Long = RECEIVER_START_TIMEOUT_MS): Boolean {
        if (playback.value.connected) return true
        return withTimeoutOrNull(timeoutMs) { playback.first { it.connected }; true } ?: false
    }

    /**
     * The receiver signs in through a Spotify Connect handoff. Spotify does not accept a
     * third-party client's OAuth token for playback (INVALID_CREDENTIALS / HTTP 400), so the
     * patched core instead stores the handoff's reusable credentials and signs in with them on
     * every later start: the device is picked in a Spotify app once, then plays natively.
     */
    private suspend fun signInReceiver(): Int? {
        if (playback.value.connected) return null
        if (awaitSpotifyReceiverConnected()) return null
        com.ambient.tv.diagnostics.DiagnosticLog.warn("spotify",
            "receiver not signed in: no stored credentials yet (pick this device once in a Spotify app)")
        return R.string.spotify_receiver_not_connected
    }

    /** The reason a start failed, as a message the user can act on (no provider details). */
    private class SpotifyStartFailure(val messageRes: Int) : IllegalStateException()

    private fun receiverStartFailure(): Int = when {
        !engine.available -> R.string.spotify_error_native_missing
        !LocalNetworkAccess.isGranted(context) -> R.string.spotify_local_network_missing
        else -> R.string.spotify_native_start_failed
    }

    private fun spotifyPlayFailureMessage(error: Throwable): Int = when {
        error is SpotifyStartFailure -> error.messageRes
        // The receiver runs but Spotify never listed it as a Connect device.
        error.message == context.getString(R.string.spotify_device_not_visible, prefs.spotifyDeviceName) ->
            R.string.spotify_receiver_not_connected
        // Spotify Connect playback through the Web API needs Premium.
        error is SpotifyApiException && error.statusCode == 403 -> R.string.spotify_premium_required
        else -> R.string.spotify_play_failed
    }

    private fun failExplicitSpotifyPlayback(handoff: ExplicitPlaybackHandoff?, message: Int) {
        rollbackExplicitSpotifyPlayback(handoff)
        if (!playback.value.playing) context.stopService(Intent(context, SpotifyPlaybackService::class.java))
        reportPlaybackError(message)
    }

    private fun beginPlaybackStartAttempt() { playbackStartsInFlight.incrementAndGet() }
    private fun endPlaybackStartAttempt() {
        while (true) {
            val current = playbackStartsInFlight.get()
            if (current <= 0) return
            if (playbackStartsInFlight.compareAndSet(current, current - 1)) return
        }
    }

    fun continueCurrentPlaybackAfterSpotifyConnect() {
        val pending = _playbackTakeover.value ?: return
        _playbackTakeover.value = null
        engine.pause()
        val current = BackgroundPlaybackSession.snapshot.value
        if (pending.resumeCurrentPlayback && current.active && current.generation == pending.backgroundGeneration) {
            BackgroundPlaybackSession.play()
        }
    }

    fun acceptSpotifyPlaybackTakeover(): Boolean {
        val pending = _playbackTakeover.value ?: return false
        _playbackTakeover.value = null
        val handoff = ExplicitPlaybackHandoff(pending.backgroundGeneration, pending.resumeCurrentPlayback)
        beginPlaybackStartAttempt()
        if (!ensureSpotifyPlaybackService()) {
            rollbackExplicitSpotifyPlayback(handoff)
            endPlaybackStartAttempt()
            return false
        }
        if (!engine.play()) {
            failExplicitSpotifyPlayback(handoff, R.string.spotify_play_failed)
            endPlaybackStartAttempt()
            return false
        }
        scope.launch {
            try {
                if (awaitSpotifyPlaybackStarted()) commitExplicitSpotifyPlayback(handoff)
                else failExplicitSpotifyPlayback(handoff, R.string.spotify_play_failed)
            } finally {
                endPlaybackStartAttempt()
            }
        }
        return true
    }

    fun start(): Boolean {
        if (!prefs.spotifyEnabled || !webAuthorized || !LocalNetworkAccess.isGranted(context) || !engine.available) return false
        deviceName()
        return engine.start(
            SpotifyPlaybackEngineConfig(
                deviceName = prefs.spotifyDeviceName,
                deviceId = prefs.spotifyDeviceId,
                bitrateKbps = prefs.spotifyBitrateKbps,
            ),
        )
    }

    /** Persists a household-unique default once, so the Connect name stays stable afterwards. */
    fun deviceName(): String {
        if (prefs.spotifyDeviceNameStored) return prefs.spotifyDeviceName
        val label = runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull() ?: android.os.Build.MODEL
        prefs.spotifyDeviceName = defaultSpotifyDeviceName(com.ambient.tv.branding.AppBrand.name, label)
        return prefs.spotifyDeviceName
    }

    /**
     * Keep Connect always ready on television, but only keep a phone receiver alive while it is
     * actively being used. Settings/import code calls this instead of blindly starting librespot.
     */
    fun reconcileReceiverForPlatform(): Boolean {
        val ready = prefs.spotifyEnabled && webAuthorized && engine.available && LocalNetworkAccess.isGranted(context)
        if (!ready) {
            stop()
            return false
        }
        if (isTelevision(context)) {
            val started = start()
            if (started && SpotifyPlaybackTakeoverUiPresence.foreground) ensureSpotifyPlaybackService()
            return started
        }
        if (!playback.value.playing) stop()
        return playback.value.playing
    }

    fun stop() {
        engine.stop()
        context.stopService(Intent(context, SpotifyPlaybackService::class.java))
    }

    suspend fun addToQueue(uri: String) {
        spotifyWrite { token, generation -> api.addToQueue(token, requirePlaybackDevice(token, generation), uri) }
        refreshQueue()
    }

    fun refreshQueue() {
        scope.launch {
            val track = engine.state.value.current?.let { it.id to it.name }
            suspendResult {
                spotifyRead(publish = { queue ->
                    val latest = engine.state.value
                    if (latest.connected && track != null && latest.current?.let { it.id to it.name } == track) {
                        webPlayback.update { it.copy(queue = queue) }
                    }
                }) { token -> api.queue(token) }
            }
        }
    }

    fun play() { playForGeneration(auth.authorizationGeneration) }

    /** A controller's resume intent must not adopt a newer account after a receiver wait. */
    internal fun playForGeneration(generation: Long) {
        scope.launch {
            val handoff = auth.withPlaybackGeneration(generation) {
                clearCommandFeedback()
                beginExplicitSpotifyPlayback()
            }
            beginPlaybackStartAttempt()
            try {
                if (!auth.withPlaybackGeneration(generation) { start() }) {
                    auth.withPlaybackGeneration(generation) { failExplicitSpotifyPlayback(handoff, receiverStartFailure()) }
                    return@launch
                }
                val signInFailure = signInReceiver()
                if (signInFailure != null) {
                    auth.withPlaybackGeneration(generation) { failExplicitSpotifyPlayback(handoff, signInFailure) }
                    return@launch
                }
                val admitted = auth.withPlaybackGeneration(generation) {
                    when {
                        !ensureSpotifyPlaybackService() -> {
                            rollbackExplicitSpotifyPlayback(handoff)
                            false
                        }
                        !engine.play() -> {
                            failExplicitSpotifyPlayback(handoff, R.string.spotify_play_failed)
                            false
                        }
                        else -> true
                    }
                }
                if (!admitted) return@launch
                val started = awaitSpotifyPlaybackStarted()
                auth.withPlaybackGeneration(generation) {
                    if (started) commitExplicitSpotifyPlayback(handoff)
                    else failExplicitSpotifyPlayback(handoff, R.string.spotify_play_failed)
                }
            } catch (cancelled: CancellationException) {
                if (playbackStartsInFlight.get() == 1) rollbackExplicitSpotifyPlayback(handoff)
                throw cancelled
            } finally {
                endPlaybackStartAttempt()
            }
        }
    }

    private fun nativeCommand(command: () -> Boolean) {
        clearCommandFeedback()
        if (!command()) reportPlaybackError(R.string.feedback_playback_command_failed)
    }

    fun pause() = nativeCommand(engine::pause)
    fun next() { if (playback.value.canSkipNext) nativeCommand(engine::next) }
    fun previous() { if (playback.value.canSkipPrevious) nativeCommand(engine::previous) }

    fun playUri(uri: String, offsetUri: String? = null, onResult: (Boolean) -> Unit = {}) =
        playUriForGeneration(uri, offsetUri, auth.authorizationGeneration, onResult)

    internal fun playUriForGeneration(uri: String, offsetUri: String? = null, generation: Long, onResult: (Boolean) -> Unit = {}) = scope.launch {
        auth.requireGeneration(generation)
        if (!playbackAvailability.network()) { onResult(false); return@launch }
        auth.requireGeneration(generation)
        clearCommandFeedback()
        val handoff = beginExplicitSpotifyPlayback()
        beginPlaybackStartAttempt()
        try {
            suspendResult {
                if (!start()) throw SpotifyStartFailure(receiverStartFailure())
                val signInFailure = signInReceiver()
                auth.requireGeneration(generation)
                signInFailure?.let { throw SpotifyStartFailure(it) }
                spotifyWrite(generation = generation) { token, owner ->
                    val deviceId = requirePlaybackDevice(token, owner)
                    if (!ensureSpotifyPlaybackService()) error(context.getString(R.string.spotify_background_start_denied))
                    auth.requireGeneration(owner)
                    api.startPlayback(token, deviceId, uri, offsetUri)
                }
                val started = awaitSpotifyPlaybackStarted()
                auth.requireGeneration(generation)
                if (!started) error(context.getString(R.string.spotify_play_failed))
            }.onSuccess {
                auth.requireGeneration(generation)
                commitExplicitSpotifyPlayback(handoff)
                onResult(true)
            }.onFailure { error ->
                auth.requireGeneration(generation)
                failExplicitSpotifyPlayback(handoff, spotifyPlayFailureMessage(error))
                onResult(false)
            }
        } catch (cancelled: CancellationException) {
            // An obsolete start must not leave the previous player paused or resume it over
            // another in-flight Spotify start. The handoff itself checks the background owner.
            if (playbackStartsInFlight.get() == 1) rollbackExplicitSpotifyPlayback(handoff)
            throw cancelled
        } finally {
            endPlaybackStartAttempt()
        }
    }

    fun playUris(uris: List<String>) = playUrisForGeneration(uris, auth.authorizationGeneration)

    internal fun playUrisForGeneration(uris: List<String>, generation: Long) = scope.launch {
        auth.requireGeneration(generation)
        if (!playbackAvailability.network()) return@launch
        auth.requireGeneration(generation)
        clearCommandFeedback()
        val handoff = beginExplicitSpotifyPlayback()
        beginPlaybackStartAttempt()
        try {
            suspendResult {
                if (!start()) throw SpotifyStartFailure(receiverStartFailure())
                val signInFailure = signInReceiver()
                auth.requireGeneration(generation)
                signInFailure?.let { throw SpotifyStartFailure(it) }
                spotifyWrite(generation = generation) { token, owner ->
                    val deviceId = requirePlaybackDevice(token, owner)
                    if (!ensureSpotifyPlaybackService()) error(context.getString(R.string.spotify_background_start_denied))
                    auth.requireGeneration(owner)
                    api.startPlayback(token, deviceId, uris)
                }
                val started = awaitSpotifyPlaybackStarted()
                auth.requireGeneration(generation)
                if (!started) error(context.getString(R.string.spotify_play_failed))
            }.onSuccess {
                auth.requireGeneration(generation)
                commitExplicitSpotifyPlayback(handoff)
            }.onFailure { error ->
                auth.requireGeneration(generation)
                failExplicitSpotifyPlayback(handoff, spotifyPlayFailureMessage(error))
            }
        } catch (cancelled: CancellationException) {
            // An obsolete start must not leave the previous player paused or resume it over
            // another in-flight Spotify start. The handoff itself checks the background owner.
            if (playbackStartsInFlight.get() == 1) rollbackExplicitSpotifyPlayback(handoff)
            throw cancelled
        } finally {
            endPlaybackStartAttempt()
        }
    }

    private fun webCommand(key: String, message: Int, generation: Long = auth.authorizationGeneration,
                           action: suspend (Long) -> Unit) = scope.launch {
        auth.withPlaybackGeneration(generation) { clearCommandFeedback() }
        val ticket = feedback.begin("spotify:$key")
        try {
            val result = suspendResult { action(generation) }
            auth.requireGeneration(generation)
            if (result.isSuccess) {
                feedback.complete(ticket, com.ambient.tv.notifications.OperationFeedback(ticket.key, "spotify:player",
                    message, phase = com.ambient.tv.notifications.FeedbackPhase.SUCCESS,
                    delivery = com.ambient.tv.notifications.FeedbackDelivery.INLINE))
            } else {
                val error = com.ambient.tv.notifications.OperationFeedback(ticket.key, "spotify:player", message,
                    detail = result.exceptionOrNull()?.let { com.ambient.tv.notifications.feedbackFailureDetail(it) },
                    system = "spotify", kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK)
                feedback.complete(ticket, error)?.let { _operationFeedback.value = it }
            }
        } catch (cancelled: CancellationException) {
            feedback.cancel(ticket)
            throw cancelled
        }
    }

    fun seek(ms: Long) = seekForGeneration(ms, auth.authorizationGeneration)

    internal fun seekForGeneration(ms: Long, ownerGeneration: Long) =
        webCommand("seek", R.string.spotify_seek_failed, ownerGeneration) { generation ->
        spotifyWrite(generation = generation, publish = { webPlayback.update { it.copy(positionMs = ms.coerceAtLeast(0)) } }) {
            token, owner -> api.seek(token, ms, requirePlaybackDevice(token, owner))
        }
    }

    fun setVolume(value: Int) = webCommand("volume", R.string.spotify_volume_failed) { generation ->
        val normalized = value.coerceIn(0, 100)
        spotifyWrite(generation = generation, publish = { webPlayback.update { it.copy(volume = normalized) } }) {
            token, owner -> api.volume(token, normalized, requirePlaybackDevice(token, owner))
        }
    }

    fun setShuffle(enabled: Boolean) = webCommand("shuffle", R.string.spotify_shuffle_failed) { generation ->
        spotifyWrite(generation = generation, publish = { webPlayback.update { it.copy(shuffle = enabled) } }) {
            token, owner -> api.shuffle(token, enabled, requirePlaybackDevice(token, owner))
        }
    }

    fun setRepeatMode(mode: Int) = webCommand("repeat", R.string.spotify_repeat_failed) { generation ->
        val normalized = mode.coerceIn(0, 2)
        spotifyWrite(generation = generation, publish = { webPlayback.update { it.copy(repeatMode = normalized) } }) {
            token, owner -> api.repeat(token, normalized, requirePlaybackDevice(token, owner))
        }
    }

    fun setAudioReactiveVisualsEnabled(enabled: Boolean): Boolean = engine.setPcmTapEnabled(enabled)

    private suspend fun <T> spotifyWrite(
        generation: Long = auth.authorizationGeneration,
        publish: (T) -> Unit = {},
        block: suspend (String, Long) -> T,
    ): T = spotifyRequest(auth.validAccessToken(generation), allowRateRetry = false,
        auth::requireCurrent, auth::refreshAfterUnauthorized,
        publish = { access, result -> auth.publishCurrent(access, result, publish) },
        block = { token -> block(token, generation) })

    private suspend fun <T> spotifyRead(
        generation: Long = auth.authorizationGeneration,
        publish: (T) -> Unit = {},
        block: suspend (String) -> T,
    ): T = spotifyRequest(auth.validAccessToken(generation), allowRateRetry = true,
        auth::requireCurrent, auth::refreshAfterUnauthorized,
        publish = { access, result -> auth.publishCurrent(access, result, publish) }, block = block)

    fun refreshPlaybackState() {
        scope.launch {
            suspendResult {
                spotifyRead(publish = { remote ->
                    if (remote != null) {
                        webPlayback.update { current ->
                            current.copy(
                                positionMs = remote.positionMs ?: current.positionMs,
                                volume = remote.volume ?: current.volume,
                                supportsVolume = remote.supportsVolume ?: current.supportsVolume,
                                shuffle = remote.shuffle ?: current.shuffle,
                                repeatMode = remote.repeatMode ?: current.repeatMode,
                                error = null,
                            )
                        }
                    }
                }) { token -> api.currentPlayback(token) }
            }
        }
    }

    private suspend fun requirePlaybackDevice(token: String, generation: Long): String {
        repeat(8) { attempt ->
            auth.requireGeneration(generation)
            val device = api.resolvePlaybackDeviceId(token, prefs.spotifyDeviceId, prefs.spotifyDeviceName)
            auth.requireGeneration(generation)
            if (device != null) return device
            if (attempt < 7) delay(250L)
        }
        error(context.getString(R.string.spotify_device_not_visible, prefs.spotifyDeviceName))
    }

    suspend fun home(): List<SpotifyBrowseItem> = spotifyRead(block = api::home)
    internal suspend fun home(owner: SpotifyBrowseOwner): List<SpotifyBrowseItem> = spotifyRead(generation = owner.requestGeneration, block = api::home)
    suspend fun search(query: String): List<SpotifyBrowseItem> = spotifyRead { token -> api.search(token, query) }
    internal suspend fun search(query: String, owner: SpotifyBrowseOwner): List<SpotifyBrowseItem> = spotifyRead(generation = owner.requestGeneration) { token -> api.search(token, query) }
    suspend fun librarySection(section: String): List<SpotifyBrowseItem> = spotifyRead { token -> api.librarySection(token, section) }
    internal suspend fun librarySection(section: String, owner: SpotifyBrowseOwner): List<SpotifyBrowseItem> = spotifyRead(generation = owner.requestGeneration) { token -> api.librarySection(token, section) }
    suspend fun album(id: String): SpotifyAlbum = spotifyRead { token -> api.album(token, id) }
    internal suspend fun album(id: String, owner: SpotifyBrowseOwner): SpotifyAlbum = spotifyRead(generation = owner.requestGeneration) { token -> api.album(token, id) }
    suspend fun playlist(id: String): SpotifyPlaylist = spotifyRead { token -> api.playlist(token, id) }
    internal suspend fun playlist(id: String, owner: SpotifyBrowseOwner): SpotifyPlaylist = spotifyRead(generation = owner.requestGeneration) { token -> api.playlist(token, id) }
    suspend fun artist(id: String): SpotifyArtistDetail = spotifyRead { token -> api.artist(token, id) }
    internal suspend fun artist(id: String, owner: SpotifyBrowseOwner): SpotifyArtistDetail = spotifyRead(generation = owner.requestGeneration) { token -> api.artist(token, id) }
    suspend fun profile(): SpotifyAccount = auth.refreshProfile()

    fun login(context: Context = this.context): Result<Unit> = auth.launchAuthorization(context)
    fun reloadAuthorization() = auth.reloadState()
    fun logoutWebApi() {
        com.ambient.tv.notifications.notifyLogin("spotify", com.ambient.tv.notifications.NoticePhase.INFO)
        auth.logout()
        stop()
        // The receiver's stored sign-in belongs to this account: a new account picks it anew.
        java.io.File(context.filesDir, "spotify-credentials").deleteRecursively()
    }

    init {
        runtime.register(this)
    }

    private companion object {
        const val PLAYBACK_START_TIMEOUT_MS = 8_000L
        const val RECEIVER_START_TIMEOUT_MS = 10_000L
    }
}
