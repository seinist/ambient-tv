package com.ambient.tv.ui.moonlight

import android.os.Bundle
import android.content.Context
import android.hardware.input.InputManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import android.view.Surface
import android.view.InputDevice
import kotlin.math.roundToInt
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.ambient.tv.ui.performance.LocalPerformanceSession
import com.ambient.tv.ui.performance.LocalPerformanceDrawerOpen
import com.ambient.tv.ui.performance.LocalPerformanceShowNow
import com.ambient.tv.ui.performance.PerformanceOsdSession
import com.ambient.tv.ui.performance.PerformanceOsdButton
import com.ambient.tv.ui.player.LocalOsdPlayer
import com.ambient.tv.ui.player.OsdPlayer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.ambient.tv.ui.display.LocalUiHdrState
import com.ambient.tv.ui.display.NativeUiHdrTransfer
import com.ambient.tv.ui.display.RegisterNativeUiHdrOutput
import com.ambient.tv.ui.display.rememberUiHdrState
import com.ambient.tv.moonlight.moonlightHasPresentedHdr10
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.ambient.tv.ui.player.ReferencePlayerOverlayBackground
import com.ambient.tv.ui.player.ReferencePlayerHeader
import com.ambient.tv.ui.player.ReferencePlayerClock
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.produceState
import androidx.compose.ui.layout.ContentScale
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.systemName
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.tv.material3.Text
import com.ambient.tv.BuildConfig
import com.ambient.tv.R
import com.ambient.tv.moonlight.MoonlightCompanionLink
import com.ambient.tv.moonlight.MoonlightDeviceFeedback
import com.ambient.tv.moonlight.MoonlightControllerRouter
import com.ambient.tv.moonlight.MoonlightKeyboardRouter
import com.ambient.tv.moonlight.MoonlightStreamEngine
import com.ambient.tv.moonlight.MoonlightSystemTransport
import com.ambient.tv.moonlight.MoonlightStreamPhase
import com.ambient.tv.moonlight.MoonlightStreamProfile
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Native fullscreen streaming surface. Intentionally separate from Android's movie/audio players
 * and Libretro core. Only an authenticated, paired Moonlight catalog may launch this Activity.
 *
 * Back opens the OSD on the first press; a second Back disconnects the stream WITHOUT terminating
 * the remote PC process. Controller button MODE toggles the same OSD. No hidden remote quit.
 */
@AndroidEntryPoint
class MoonlightStreamActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.ambient.tv.ui.UiLocaleContext.wrap(newBase))
    }

    @Inject lateinit var engine: MoonlightStreamEngine
    @Inject lateinit var preferences: AppPreferences
    @Inject lateinit var companion: MoonlightCompanionLink
    @Inject lateinit var moonlightTransport: MoonlightSystemTransport
    @Inject lateinit var libraryStore: com.ambient.tv.moonlight.MoonlightLibraryStore

    private val streamOwner = Any()
    private var inputProfile: com.ambient.tv.ui.gamepad.retro.RetroInputProfileContext? = null
    private val pointer by lazy { MoonlightPointerRouter(engine, streamOwner) }
    private var osdVisible by mutableStateOf(false)
    private var gameplayAllowed = false
    private var focusRevision by mutableStateOf(0)
    private var quitJob: Job? = null
    private var qualityProfile by mutableStateOf(MoonlightStreamProfile())
    private var sessionProfile by mutableStateOf(MoonlightStreamProfile())
    private val displaySession by lazy { MoonlightDisplaySession(this) }
    private var displayPreparation: Job? = null
    private var displayRestore: Job? = null
    private val displayManager by lazy { getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager }
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayReady && validLaunch) displayResult = displaySession.snapshot(displayResult.unavailable)
        }
    }
    private var displayResult by mutableStateOf(MoonlightDisplayResult())
    private var displayReady by mutableStateOf(false)
    private var validLaunch = false
    private var remoteQuitBusy by mutableStateOf(false)
    private var remoteQuitError by mutableStateOf(false)
    private val inputManager by lazy {
        getSystemService(Context.INPUT_SERVICE) as InputManager
    }
    private val feedback by lazy { MoonlightDeviceFeedback(input) }
    private val physicalMotion by lazy {
        com.ambient.tv.moonlight.MoonlightPhysicalMotion(
            deviceForPort = input::deviceIdForPort,
            assignmentForPort = { input.capabilities(it).assignmentId },
            generation = { engine.generation(streamOwner) },
            requestedRate = { port, type, assignment, generation ->
                engine.localMotionRate(streamOwner, port, type, assignment, generation)
            },
            send = { port, type, x, y, z, assignment, generation ->
                engine.sendLocalMotion(streamOwner, port, type, x, y, z, assignment, generation)
            },
        )
    }
    // Main-thread invalidation for local lifecycle/device changes.
    private val physicalMotionRevision = MutableStateFlow(0L)
    private fun invalidatePhysicalMotion() { physicalMotionRevision.value++ }

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            input.registerAttachedDevices()
            input.republish()
            invalidatePhysicalMotion()
        }
        override fun onInputDeviceChanged(deviceId: Int) {
            physicalMotion.stop()
            input.removeDevice(deviceId)
            input.registerAttachedDevices()
            input.republish()
            invalidatePhysicalMotion()
        }
        override fun onInputDeviceRemoved(deviceId: Int) {
            physicalMotion.stop()
            keyboard.removeDevice(deviceId)
            input.removeDevice(deviceId)
            invalidatePhysicalMotion()
        }
    }
    private val keyboard by lazy {
        MoonlightKeyboardRouter { virtualKey, pressed, modifiers ->
            engine.sendKeyboard(streamOwner, virtualKey, pressed, modifiers)
        }
    }
    private val input: MoonlightControllerRouter by lazy {
        MoonlightControllerRouter(
            output = { port, mask, buttons, lt, rt, lx, ly, rx, ry ->
                engine.sendGamepad(streamOwner, port, mask, buttons, lt, rt, lx, ly, rx, ry, input.capabilities(port.toInt()))
            },
            reservedPorts = { companion.reservedPorts() },
            onMenu = { showOsd(true) },
            profileContext = { inputProfile },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hostId = intent.getStringExtra(EXTRA_HOST_ID)?.takeIf { it.length in 1..64 }
        val appId = intent.getIntExtra(EXTRA_APP_ID, -1)
        if (!com.ambient.tv.moonlight.MoonlightFeature.nativeAvailable || hostId == null || appId <= 0) {
            finish()
            return
        }
        inputProfile = com.ambient.tv.ui.gamepad.retro.RetroInputProfileContext("moonlight", "gamestream", "$hostId:$appId")
        com.ambient.tv.ui.gamepad.retro.RetroInputSettings.lastPlayed.value = inputProfile
        qualityProfile = preferences.moonlightProfileFor(hostId)
        sessionProfile = qualityProfile
        validLaunch = true
        // A dedicated native GameStream activity must not leave Ambient's previous
        // background audio/video session running underneath it.
        com.ambient.tv.ui.player.BackgroundPlaybackSession.stop()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // TV stays landscape; a phone follows the user's rotation, so the desktop can also be
        // used upright (letterboxed over the ambient backdrop, as in the game player).
        requestedOrientation = if (com.ambient.tv.ui.mobile.isTelevision(this))
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.rumbleEvents.collect { rumble ->
                    if (gameplayAllowed && hasWindowFocus() &&
                        engine.generation(streamOwner) == rumble.generation) {
                        if (rumble.port in companion.reservedPorts()) companion.rumble(rumble)
                        else feedback.rumble(rumble)
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    combine(physicalMotionRevision, engine.localMotionRevision) { _, _ -> Unit }
                        .collectLatest {
                            com.ambient.tv.moonlight.reconcileMoonlightMotion(
                                allowed = { gameplayAllowed && hasWindowFocus() && engine.owns(streamOwner) },
                                refresh = physicalMotion::refresh,
                                stop = physicalMotion::stop,
                            )
                        }
                } finally { physicalMotion.stop() }
            }
        }
        setContent {
            val handheld = !com.ambient.tv.ui.mobile.isTelevision(this@MoonlightStreamActivity)
            val profile = remember { com.ambient.tv.ui.player.performanceProfile(this@MoonlightStreamActivity) }
            var hdrMode by remember { mutableStateOf(preferences.uiHdrModeKey) }
            LaunchedEffect(preferences) {
                preferences.changes().collect { hdrMode = preferences.uiHdrModeKey }
            }
            val hdrState = rememberUiHdrState(this@MoonlightStreamActivity, hdrMode,
                handheld = handheld, observeBackgroundVideo = false)
            CompositionLocalProvider(
                LocalUiHdrState provides hdrState,
                com.ambient.tv.ui.mobile.LocalHandheldUi provides handheld,
                com.ambient.tv.ui.performance.LocalPerformanceProfile provides profile,
            ) {
            // Same palette as the rest of the app: without it the panels fell back to
            // Material's default light scheme.
            com.ambient.tv.ui.theme.AmbientTvTheme(
                uiScale = preferences.uiScale,
                accentColorKey = preferences.accentColorKey,
                accentStyleKey = preferences.accentStyleKey,
                accentMotionKey = preferences.accentMotionKey,
                accentGestureKey = preferences.accentGestureKey,
                customAccentHex = preferences.customAccentHex,
                customPlaybackAccentHex = preferences.customPlaybackAccentHex,
                complementaryPlayback = preferences.dualAccentEnabled,
                themeModeKey = preferences.themeModeKey,
            ) {
            MoonlightStreamContent(
                engine = engine,
                owner = streamOwner,
                pointer = pointer,
                hostId = hostId,
                appId = appId,
                libraryStore = libraryStore,
                hostLabel = preferences.moonlightHosts.firstOrNull { it.id == hostId }?.let { it.name.ifBlank { it.host } }.orEmpty(),
                streamProfile = qualityProfile,
                sessionProfile = sessionProfile,
                displayReady = displayReady,
                displayResult = displayResult,
                onUpdateProfile = { profile ->
                    val validated = profile.validated()
                    preferences.setMoonlightHostProfile(hostId, validated)
                    qualityProfile = validated
                },
                onSendText = { engine.sendText(streamOwner, it) },
                onQuitRemote = { quitRemoteGame(hostId, appId) },
                remoteQuitBusy = remoteQuitBusy,
                remoteQuitError = remoteQuitError,
                controlsShown = osdVisible,
                focusRevision = focusRevision,
                showControls = { showOsd(true) },
                disconnect = ::disconnectAndFinish,
                closeControls = { showOsd(false) },
                onStarted = {
                    input.releaseAll()
                    companion.republishReservations()
                    companion.interaction(playing = false, menu = false)
                },
                onManualRetry = {
                    engine.stop(streamOwner)
                    prepareDisplay()
                },
                onCompanionMode = { phase, menu ->
                    val allowed = phase == MoonlightStreamPhase.STREAMING && !menu &&
                        hasWindowFocus() && engine.owns(streamOwner)
                    if (!allowed && gameplayAllowed) { releaseRemoteInputs(); feedback.cancelAll() }
                    gameplayAllowed = allowed
                    engine.setLocalMotionEnabled(streamOwner, allowed)
                    if (allowed) { input.refreshAssignments(); input.republish() }
                    else physicalMotion.stop()
                    companion.interaction(playing = allowed, menu = menu && hasWindowFocus())
                    invalidatePhysicalMotion()
                },
            )
            }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!validLaunch) return
        displayManager.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        prepareDisplay()
        input.registerAttachedDevices()
        inputManager.registerInputDeviceListener(deviceListener, null)
        invalidatePhysicalMotion()
        companion.attach(
            owner = streamOwner,
            title = getString(R.string.moonlight_title),
            usedPorts = { input.localUsedPorts() },
            profileContext = inputProfile,
            onMenu = { runOnUiThread { showOsd(!osdVisible) } },
        )
        companion.interaction(playing = false, menu = false)
    }

    private fun prepareDisplay() {
        displayPreparation?.cancel()
        displayRestore?.cancel()
        displayRestore = null
        sessionProfile = qualityProfile
        setSustainedMode(sessionProfile.pacing == "smooth")
        com.ambient.tv.ui.display.LowLatencyDisplayRequest.set(window, sessionProfile.lowLatencyDisplay, "moonlight")
        displayReady = false
        displayPreparation = lifecycleScope.launch {
            // Avoid an HDMI mode switch while a previous decoder still owns its surface.
            val stopped = engine.awaitIdle(20_000L)
            if (!stopped) {
                displayResult = displaySession.snapshot(unavailable = true)
                displayReady = true
                return@launch
            }
            displaySession.restore()
            displayResult = try {
                displaySession.prepare(sessionProfile, preferences.displayModeWhitelist,
                    preferences.displaySwitchPauseMs)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Moonlight display preparation failed")
                displaySession.restore()
                displaySession.snapshot(unavailable = true)
            }
            displayReady = true
        }
    }

    private fun setSustainedMode(enabled: Boolean) {
        // This is a media app with an optional streaming activity; do not reclassify the
        // entire application as an Android game. Smooth pacing may favor thermal stability.
        runBestEffort {
            val power = getSystemService(android.os.PowerManager::class.java)
            if (power?.isSustainedPerformanceModeSupported == true) window.setSustainedPerformanceMode(enabled)
        }
    }

    private fun restoreDisplayWhenIdle() {
        displayRestore?.cancel()
        displayRestore = lifecycleScope.launch {
            val idle = engine.awaitIdle(20_000L)
            if (idle) displaySession.restore()
            else timber.log.Timber.w("Moonlight: decoder teardown still busy; not requesting a competing display mode")
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode in setOf(KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) showOsd(!osdVisible)
            return true
        }
        if (gameplayAllowed && hasWindowFocus() && engine.owns(streamOwner) && (input.onKey(event) || keyboard.onKey(event))) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (gameplayAllowed && hasWindowFocus() && engine.owns(streamOwner) && input.onMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    private fun showOsd(visible: Boolean) {
        if (visible && !osdVisible) {
            gameplayAllowed = false
            releaseRemoteInputs()
            feedback.cancelAll()
        }
        osdVisible = visible
        if (visible) companion.interaction(playing = false, menu = hasWindowFocus())
    }

    private fun releaseRemoteInputs() {
        engine.setLocalMotionEnabled(streamOwner, false)
        physicalMotion.stop()
        invalidatePhysicalMotion()
        input.releaseAll()
        keyboard.releaseAll()
        pointer.release()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focusRevision++
        if (!hasFocus) {
            gameplayAllowed = false
            releaseRemoteInputs()
            feedback.cancelAll()
            companion.interaction(playing = false, menu = false)
        }
    }

    override fun onStop() {
        gameplayAllowed = false
        quitJob?.cancel()
        if (validLaunch) {
            inputManager.unregisterInputDeviceListener(deviceListener)
            displayManager.unregisterDisplayListener(displayListener)
        }
        feedback.cancelAll()
        companion.detach()
        releaseRemoteInputs()
        engine.stop(streamOwner)
        displayPreparation?.cancel()
        displayPreparation = null
        displayReady = false
        if (validLaunch) {
            setSustainedMode(false)
            com.ambient.tv.ui.display.LowLatencyDisplayRequest.set(window, false, "moonlight")
            restoreDisplayWhenIdle()
        }
        super.onStop()
    }

    /** Explicit host-side termination; never a side effect of Back or stream disconnect. */
    private fun quitRemoteGame(hostId: String, appId: Int) {
        if (!engine.owns(streamOwner) || remoteQuitBusy || engine.status.value.phase != MoonlightStreamPhase.STREAMING) return
        remoteQuitBusy = true
        remoteQuitError = false
        quitJob = lifecycleScope.launch {
            try {
                if (moonlightTransport.quitRemoteApp(hostId, appId)) disconnectAndFinish()
                else remoteQuitError = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                remoteQuitError = true
            } finally {
                remoteQuitBusy = false
            }
        }
    }

    private fun disconnectAndFinish() {
        releaseRemoteInputs()
        engine.stop(streamOwner)
        finish()
    }

    override fun onDestroy() {
        companion.detach()
        releaseRemoteInputs()
        engine.stop(streamOwner)
        displayPreparation?.cancel()
        displayRestore?.cancel()
        // A destroyed window no longer participates in Android mode selection. Never request
        // a competing HDMI switch while the old native decoder still owns its surface.
        if (validLaunch && !engine.isBusy()) displaySession.restore()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HOST_ID = "moonlight_host_id"
        const val EXTRA_APP_ID = "moonlight_app_id"
    }
}

private class MoonlightSurfaceBinding(val surface: Surface) {
    var streamGeneration by mutableStateOf<Long?>(null)
}

@Composable
private fun MoonlightStreamContent(
    engine: MoonlightStreamEngine,
    owner: Any,
    pointer: MoonlightPointerRouter,
    hostId: String,
    appId: Int,
    libraryStore: com.ambient.tv.moonlight.MoonlightLibraryStore,
    hostLabel: String,
    streamProfile: MoonlightStreamProfile,
    sessionProfile: MoonlightStreamProfile,
    displayReady: Boolean,
    displayResult: MoonlightDisplayResult,
    onUpdateProfile: (MoonlightStreamProfile) -> Unit,
    onSendText: (String) -> Unit,
    onQuitRemote: () -> Unit,
    remoteQuitBusy: Boolean,
    remoteQuitError: Boolean,
    controlsShown: Boolean,
    focusRevision: Int,
    showControls: () -> Unit,
    closeControls: () -> Unit,
    disconnect: () -> Unit,
    onCompanionMode: (MoonlightStreamPhase, Boolean) -> Unit,
    onStarted: () -> Unit,
    onManualRetry: () -> Unit,
) {
    val artworkRevision by libraryStore.artworkChanges.collectAsState()
    val trustRevision by libraryStore.trustRevisions.collectAsState()
    val artwork by produceState<com.ambient.tv.moonlight.MoonlightArtwork?>(null, hostId, appId, trustRevision, artworkRevision["$hostId:$appId"] ?: 0L) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { libraryStore.artworkInfo(hostId, appId) }
    }
    // Keep changing telemetry out of composition. The HDR lease needs only the confirmation bit
    // and the layout needs only negotiated dimensions.
    val playerStatus = remember(engine, owner) {
        engine.status.map { state ->
            val video = state.metrics.video
            val player = state.copy(metrics = com.ambient.tv.moonlight.MoonlightStreamMetrics(
                video = com.ambient.tv.moonlight.MoonlightVideoMetrics(width = video.width, height = video.height)))
            player to moonlightHasPresentedHdr10(state, owner, state.generation)
        }.distinctUntilChanged()
    }
    val observed by playerStatus.collectAsState(initial = engine.status.value to false)
    val (globalStatus, confirmedHdr) = observed
    val status = if (globalStatus.owner === owner) globalStatus else com.ambient.tv.moonlight.MoonlightStreamStatus()
    // Surface identity is separate from the mutable next-connection profile. No decoder or
    // remote app launch occurs while the physical display is still switching.
    var binding by remember { mutableStateOf<MoonlightSurfaceBinding?>(null) }
    RegisterNativeUiHdrOutput(
        active = displayReady && confirmedHdr && binding?.streamGeneration == status.generation,
    ) {
        val current = binding
        val generation = current?.streamGeneration
        val stream = engine.status.value
        if (displayReady && current != null && current.surface.isValid && generation != null &&
            engine.owns(owner) && moonlightHasPresentedHdr10(stream, owner, generation)
        ) NativeUiHdrTransfer.PQ else null
    }
    var startFailed by remember { mutableStateOf(false) }
    var retryRevision by remember { mutableStateOf(0) }
    var autoRetries by remember { mutableStateOf(0) }
    var resumeOnly by rememberSaveable(hostId, appId) { mutableStateOf(false) }
    // A successfully started remote app must not be relaunched on surface recreation.
    LaunchedEffect(status.phase) {
        if (status.phase == MoonlightStreamPhase.STREAMING) resumeOnly = true
    }
    var excludedVideoFormats by remember { mutableStateOf(0) }
    var safeDecoder by remember { mutableStateOf(false) }
    var effectiveProfile by remember(hostId, appId, sessionProfile) { mutableStateOf(sessionProfile) }
    LaunchedEffect(engine, hostId, appId, binding, displayReady, effectiveProfile, retryRevision) {
        startFailed = false
        val target = binding ?: return@LaunchedEffect
        if (!displayReady || !target.surface.isValid) return@LaunchedEffect
        // A resize/return from background can follow asynchronous teardown of the old stream.
        val idle = engine.awaitIdle(5_000L)
        if (!target.surface.isValid) return@LaunchedEffect
        if (!idle) {
            startFailed = true
            return@LaunchedEffect
        }
        // Hint the compositor only when the chosen system mode already matches the cadence.
        // Do not override a fixed output mode, resolution policy or failed HDMI switch.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val hz = displayResult.mode?.refreshRate
            val compatible = hz != null && (kotlin.math.abs(hz - sessionProfile.fps) < .6f ||
                kotlin.math.abs(hz - sessionProfile.fps * 2) < .6f)
            val hint = if (sessionProfile.matchDisplayRefresh &&
                sessionProfile.displayOutputMode == MoonlightStreamProfile.DISPLAY_SYSTEM &&
                compatible && !displayResult.unavailable) sessionProfile.fps.toFloat() else 0f
            runBestEffort { target.surface.setFrameRate(hint, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS) }
        }
        if (engine.start(owner, hostId, appId, target.surface, effectiveProfile,
                displayResult.mode?.refreshRate, displayResult.hdr10, resumeOnly = resumeOnly,
                excludedVideoFormats = excludedVideoFormats, safeDecoder = safeDecoder)) {
            val generation = engine.generation(owner)
            target.streamGeneration = generation
            try {
                onStarted()
                awaitCancellation()
            } finally {
                target.streamGeneration = null
                if (generation != null) engine.stop(owner, generation)
            }
        } else startFailed = true
    }
    LaunchedEffect(status.generation, status.phase, status.retryable, displayReady) {
        if (displayReady && status.phase == MoonlightStreamPhase.FAILED && status.retryable && autoRetries < 2) {
            delay(1000L * (autoRetries + 1))
            autoRetries++
            resumeOnly = true
            excludedVideoFormats = excludedVideoFormats or status.rejectedVideoFormat
            safeDecoder = safeDecoder || status.safeDecoderRetry
            if (status.adaptNetworkQuality) effectiveProfile = effectiveProfile.reducedNetworkBitrate()
            retryRevision++
        }
    }
    val performanceSession = remember(owner, hostId, appId) { PerformanceOsdSession() }
    var panel by remember { mutableStateOf(MoonlightPlaybackPage.NONE) }
    var panelOrigin by remember { mutableStateOf(MoonlightPlaybackPage.NONE) }
    var showMobileHint by remember { mutableStateOf(false) }
    LaunchedEffect(status.phase, controlsShown, focusRevision) {
        showMobileHint = status.phase == MoonlightStreamPhase.STREAMING && !controlsShown
        if (showMobileHint) { delay(3000); showMobileHint = false }
    }
    LaunchedEffect(controlsShown, status.phase) {
        if (!controlsShown) {
            panel = MoonlightPlaybackPage.NONE
            panelOrigin = MoonlightPlaybackPage.NONE
        } else if (status.phase != MoonlightStreamPhase.STREAMING &&
            panel in setOf(MoonlightPlaybackPage.TEXT, MoonlightPlaybackPage.OSD, MoonlightPlaybackPage.PERFORMANCE)) {
            // A disconnected session must not leave the live controls or a stale
            // focus target active. The normal retry action remains reachable.
            panel = MoonlightPlaybackPage.NONE
            panelOrigin = MoonlightPlaybackPage.NONE
        }
    }
    LaunchedEffect(status.phase, controlsShown, panel, focusRevision, startFailed) {
        onCompanionMode(status.phase, controlsShown || panel != MoonlightPlaybackPage.NONE ||
            status.phase != MoonlightStreamPhase.STREAMING || startFailed)
    }
    val resumeFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val textFocus = remember { FocusRequester() }
    val infoFocus = remember { FocusRequester() }
    val performanceFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    val disconnectFocus = remember { FocusRequester() }
    LaunchedEffect(controlsShown, status.phase, panel, startFailed) {
        if ((controlsShown || status.phase != MoonlightStreamPhase.STREAMING || startFailed) &&
            panel == MoonlightPlaybackPage.NONE) {
            withFrameNanos { }
            runBestEffort {
                val target = when {
                    controlsShown && status.phase == MoonlightStreamPhase.STREAMING &&
                        panelOrigin == MoonlightPlaybackPage.TEXT -> textFocus
                    controlsShown && panelOrigin == MoonlightPlaybackPage.INFO -> infoFocus
                    controlsShown && panelOrigin != MoonlightPlaybackPage.NONE -> settingsFocus
                    controlsShown && status.phase == MoonlightStreamPhase.STREAMING -> resumeFocus
                    startFailed || status.phase in setOf(MoonlightStreamPhase.FAILED, MoonlightStreamPhase.ENDED) -> retryFocus
                    else -> disconnectFocus
                }
                target.requestFocus()
                if (panelOrigin != MoonlightPlaybackPage.NONE) panelOrigin = MoonlightPlaybackPage.NONE
            }
        }
    }
    BackHandler(enabled = panel == MoonlightPlaybackPage.NONE) {
        if (controlsShown) disconnect() else showControls()
    }
    val backPanel = {
        panel = when (panel) {
            MoonlightPlaybackPage.ROOT -> MoonlightPlaybackPage.NONE
            MoonlightPlaybackPage.PERFORMANCE -> MoonlightPlaybackPage.OSD
            else -> MoonlightPlaybackPage.ROOT
        }
    }
    val inputEnabled by rememberUpdatedState(!controlsShown && panel == MoonlightPlaybackPage.NONE &&
        status.phase == MoonlightStreamPhase.STREAMING && !startFailed)
    CompositionLocalProvider(
        LocalPerformanceSession provides performanceSession,
        LocalPerformanceDrawerOpen provides (panel != MoonlightPlaybackPage.NONE),
        LocalPerformanceShowNow provides closeControls,
    ) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val video = status.metrics.video
        val width = video.width.takeIf { it > 0 } ?: sessionProfile.width
        val height = video.height.takeIf { it > 0 } ?: sessionProfile.height
        val aspect = width.toFloat() / height.coerceAtLeast(1)
        val surfaceWidth = minOf(maxWidth, maxHeight * aspect)
        val surfaceHeight = surfaceWidth / aspect
        val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
        val density = androidx.compose.ui.platform.LocalDensity.current
        // Trackpad speed: one view pixel moves the remote cursor by stream/view pixels.
        LaunchedEffect(pointer, streamProfile.touchMode, width, surfaceWidth) {
            pointer.touchMode = streamProfile.touchMode
            val viewPixels = with(density) { surfaceWidth.toPx() }
            pointer.streamScale = if (viewPixels > 0f) width / viewPixels else 1f
        }
        // Bars around the picture (upright phone, or a wider phone screen) take the blurred
        // colours of the stream, exactly like the game player; no copies without bars.
        var streamView by remember { mutableStateOf<SurfaceView?>(null) }
        val bars = surfaceWidth < maxWidth * .97f || surfaceHeight < maxHeight * .97f
        val reduced = com.ambient.tv.ui.performance.LocalPerformanceProfile.current.let { it.reducedEffects || it.reducedPlayback }
        if (handheld && bars) com.ambient.tv.ui.player.AmbientSurfaceBackdropLayer(
            surface = streamView,
            enabled = true,
            landscape = maxWidth > maxHeight,
            modifier = Modifier.fillMaxSize(),
            sampling = status.phase == MoonlightStreamPhase.STREAMING,
            reducedEffects = reduced,
        )
        AndroidView(
            modifier = Modifier.size(surfaceWidth, surfaceHeight),
            factory = { context ->
                SurfaceView(context).apply {
                    isFocusableInTouchMode = true
                    pointer.attach(this)
                    streamView = this
                    setOnTouchListener { v, event -> inputEnabled && v.hasWindowFocus() && engine.owns(owner) && pointer.touch(v, event) }
                    setOnGenericMotionListener { v, event -> inputEnabled && v.hasWindowFocus() && engine.owns(owner) && pointer.mouse(v, event) }
                    setOnCapturedPointerListener { v, event -> inputEnabled && v.hasWindowFocus() && engine.owns(owner) && pointer.mouse(v, event, captured = true) }
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            if (streamView === this@apply) binding = MoonlightSurfaceBinding(holder.surface)
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            pointer.release(this@apply)
                            if (streamView === this@apply) binding = null
                        }
                    })
                }
            },
            update = {},
        )
        if (displayReady && !startFailed && status.phase == MoonlightStreamPhase.STREAMING) {
            MoonlightPerformanceOverlay(engine.status, owner,
                draw = !controlsShown || panel != MoonlightPlaybackPage.NONE,
                avoidTopRight = showMobileHint && !com.ambient.tv.ui.mobile.isTelevision(LocalContext.current))
        }
        if (showMobileHint && !controlsShown && status.phase == MoonlightStreamPhase.STREAMING &&
            !com.ambient.tv.ui.mobile.isTelevision(LocalContext.current)) {
            TvActionButton(stringResource(R.string.moonlight_player_options), showControls,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp), icon = Icons.Filled.Settings)
        }
        if (!displayReady || controlsShown || status.phase != MoonlightStreamPhase.STREAMING || startFailed) {
            ReferencePlayerOverlayBackground()
            ReferencePlayerClock(Modifier.align(Alignment.TopEnd).padding(top = deviceDp(32.dp, 12.dp), end = deviceDp(48.dp, 16.dp)))
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = deviceDp(58.dp, 16.dp), end = deviceDp(58.dp, 16.dp), bottom = deviceDp(32.dp, 12.dp)),
                verticalArrangement = Arrangement.spacedBy(deviceDp(12.dp, 6.dp)),
            ) {
                ReferencePlayerHeader(
                    title = status.title.ifBlank { stringResource(R.string.moonlight_title) },
                    artworkUrl = artwork?.file?.let { android.net.Uri.fromFile(it).toString() },
                    artworkAspectRatio = artwork?.aspectRatio ?: 2f / 3f,
                    artworkContentScale = ContentScale.Fit,
                    contextLine = listOf(systemName(MediaSystem.MOONLIGHT), hostLabel).filter { it.isNotBlank() }.joinToString(" · "),
                    contextSystem = MediaSystem.MOONLIGHT,
                    subtitle = if (!displayReady) stringResource(R.string.moonlight_display_switching)
                    else if (startFailed) stringResource(R.string.moonlight_stream_failed)
                    else status.error ?: stringResource(when (status.phase) {
                        MoonlightStreamPhase.STREAMING -> R.string.moonlight_stream_running
                        MoonlightStreamPhase.ENDED -> R.string.moonlight_stream_ended
                        MoonlightStreamPhase.FAILED -> R.string.moonlight_stream_failed
                        else -> R.string.moonlight_stream_connecting
                    }),
                )
                if (status.phase == MoonlightStreamPhase.STREAMING && !startFailed) {
                    com.ambient.tv.ui.player.PlayerTechBadgeRow {
                        val detailed by engine.status.collectAsState()
                        if (detailed.owner === owner && detailed.generation == status.generation &&
                            detailed.phase == MoonlightStreamPhase.STREAMING) {
                            val metrics = detailed.metrics
                            val video = metrics.video
                            com.ambient.tv.ui.common.MetaBadge(systemName(MediaSystem.MOONLIGHT), emphasized = true)
                            video.mime.takeIf { it.isNotBlank() }?.let {
                                com.ambient.tv.ui.common.MetaBadge(com.ambient.tv.ui.player.playerCodecLabel(it))
                            }
                            if (video.width > 0 && video.height > 0) com.ambient.tv.ui.common.MetaBadge("${video.width}×${video.height}")
                            val rate = when {
                                metrics.presentedFpsKnown -> com.ambient.tv.ui.player.osdFpsLabel(metrics.presentedFps)
                                metrics.outputFpsKnown -> com.ambient.tv.ui.player.osdFpsLabel(metrics.outputFps, estimated = true)
                                else -> null
                            }
                            rate?.let { com.ambient.tv.ui.common.MetaBadge(it) }
                        }
                    }
                }
                // As in the regular video/game OSD: primary action at left, options at right.
                DeviceActionRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (startFailed || status.phase in setOf(MoonlightStreamPhase.FAILED, MoonlightStreamPhase.ENDED)) {
                            PlayerIconButton(Icons.Filled.PlayArrow, stringResource(R.string.moonlight_retry_connection), {
                                autoRetries = 0
                                excludedVideoFormats = 0
                                safeDecoder = false
                                effectiveProfile = sessionProfile
                                resumeOnly = status.retryable || resumeOnly
                                onManualRetry()
                                retryRevision++
                            }, modifier = Modifier.focusRequester(retryFocus), primary = true)
                        }
                        if (status.phase == MoonlightStreamPhase.STREAMING && controlsShown) {
                            PlayerIconButton(Icons.Filled.PlayArrow, stringResource(R.string.moonlight_stream_resume),
                                closeControls, modifier = Modifier.focusRequester(resumeFocus), primary = true)
                        }
                        // Stop sits with the transport actions at the left, as in the other players.
                        PlayerIconButton(Icons.Filled.Stop, stringResource(R.string.moonlight_stream_disconnect),
                            disconnect, modifier = Modifier.focusRequester(disconnectFocus))
                    }
                    DeviceActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (status.phase == MoonlightStreamPhase.STREAMING) {
                            PlayerIconButton(Icons.Filled.Keyboard, stringResource(R.string.moonlight_player_input_short),
                                {
                                    panelOrigin = MoonlightPlaybackPage.TEXT
                                    panel = MoonlightPlaybackPage.TEXT
                                }, modifier = Modifier.focusRequester(textFocus))
                        }
                        if (status.phase == MoonlightStreamPhase.STREAMING) {
                            CompositionLocalProvider(
                                LocalOsdPlayer provides OsdPlayer.MOONLIGHT,
                            ) {
                                PerformanceOsdButton(Modifier.focusRequester(performanceFocus))
                            }
                        }
                        PlayerIconButton(Icons.Filled.Info, stringResource(R.string.moonlight_player_info_short),
                            {
                                panelOrigin = MoonlightPlaybackPage.INFO
                                panel = MoonlightPlaybackPage.INFO
                            }, modifier = Modifier.focusRequester(infoFocus))
                        PlayerIconButton(Icons.Filled.Settings, stringResource(R.string.moonlight_player_options),
                            {
                                panelOrigin = MoonlightPlaybackPage.ROOT
                                panel = MoonlightPlaybackPage.ROOT
                            },
                            modifier = Modifier.focusRequester(settingsFocus))
                    }
                }
            }
        }
        MoonlightPlaybackPanel(
            page = panel,
            status = status,
            metricsSource = engine.status,
            streamProfile = streamProfile,
            activeProfile = effectiveProfile,
            displayResult = displayResult,
            onUpdateProfile = onUpdateProfile,
            onPage = { panel = it },
            onBack = backPanel,
            onShowPerformance = {
                panel = MoonlightPlaybackPage.NONE
                panelOrigin = MoonlightPlaybackPage.NONE
                closeControls()
            },
            onSendText = onSendText,
            onClipboardReception = { generation, enabled -> engine.setClipboardReception(owner, generation, enabled) },
            onSendClipboard = { generation, text -> engine.sendClipboard(owner, generation, text) },
            onTakeClipboard = { generation -> engine.takeClipboard(owner, generation) },
            onQuitRemote = onQuitRemote,
            remoteQuitBusy = remoteQuitBusy,
            remoteQuitError = remoteQuitError,
        )
    }
    }
    DisposableEffect(engine, hostId, appId) {
        onDispose { engine.stop(owner) }
    }
}
