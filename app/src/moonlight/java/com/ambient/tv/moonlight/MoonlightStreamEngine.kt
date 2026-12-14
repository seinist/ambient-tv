package com.ambient.tv.moonlight

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.view.Surface
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.NvConnectionListener
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.nvstream.input.KeyboardPacket
import com.limelight.nvstream.input.MouseButtonPacket
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.collect

/**
 * One owner for the native Moonlight GameStream connection.
 *
 * A native stream is neither Media3 nor Libretro; it never changes their playback state.
 * Disconnecting closes the transport only. It does NOT invoke NvHTTP.quitApp() or shut down
 * Sunshine/Windows. Old native callbacks are ignored via the immutable session generation.
 */
@Singleton
class MoonlightStreamEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val transport: MoonlightNativeTransport,
    private val crypto: MoonlightKeystoreCryptoProvider,
    private val libraryStore: MoonlightLibraryStore,
) {
    private data class Active(
        val generation: Long,
        val owner: Any,
        val hostId: String,
        val appId: Int,
        val profile: MoonlightStreamProfile,
        val browseLease: java.io.Closeable,
        var connection: NvConnection? = null,
        var advertisedControllerMask: Int = 0,
        var video: MoonlightMediaCodecRenderer? = null,
        var audio: MoonlightAudioTrackRenderer? = null,
        var started: Boolean = false,
        var clipboardReceiving: Boolean = false,
        val clipboardConsent: MoonlightClipboardConsent = MoonlightClipboardConsent(),
        @Volatile var cancelled: Boolean = false,
        @Volatile var networkPoor: Boolean = false,
        @Volatile var touchSupported: Boolean? = null,
        var stopIssued: Boolean = false,
        /** Moonlight reports the app launch as a stage named after the app. */
        @Volatile var launchStage: String? = null,
        var preparation: Job? = null,
        var audioFocus: AudioFocusRequest? = null,
        val audioFocusIntent: MoonlightAudioFocusIntent = MoonlightAudioFocusIntent(),
        val audioFocusReconciler: MoonlightAudioFocusReconciler = MoonlightAudioFocusReconciler(),
        var callbackWatchdog: Job? = null,
        var metricsJob: Job? = null,
        var trustJob: Job? = null,
        val inputMailbox: MoonlightInputMailbox = MoonlightInputMailbox(),
        val inputLatency: MoonlightLatencyHistogram = MoonlightLatencyHistogram(),
        val inputLatestLatency: MoonlightLatencyHistogram = MoonlightLatencyHistogram(),
        val inputOperationLatency: MoonlightLatencyHistogram = MoonlightLatencyHistogram(),
        val measurementId: String = java.util.UUID.randomUUID().toString(),
    )

    private val lock = Any()
    private val inputGate = Any()
    private val inputExecutor = java.util.concurrent.ThreadPoolExecutor(0, 1, 15L,
        java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task -> Thread({
            runBestEffort { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            task.run()
        }, "moonlight-input").apply { isDaemon = true } })
    private val inputOwnership = MoonlightInputOwnership()
    private val heldKeyboard = mutableMapOf<Short, Byte>()
    // Protected by lock, including the foreground device sensor subscription reader.
    private val motionRequests = mutableMapOf<Pair<Int, Byte>, Pair<Int, Long>>()
    private var localMotionEnabled = false
    private var localMotionEpoch = 0L
    private val pendingMotion = mutableMapOf<Pair<Int, Byte>, MotionReport>()
    private val motionTimers = MoonlightMotionTimers()
    private data class MotionReport(val x: Float, val y: Float, val z: Float, val localEpoch: Long?, val assignment: Long?)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val revision = AtomicLong(0)
    private val mutable = MutableStateFlow(MoonlightStreamStatus())
    val status: StateFlow<MoonlightStreamStatus> = mutable.asStateFlow()
    private val ownerBusy = MutableStateFlow(false)
    private val mutableRumble = MutableSharedFlow<MoonlightRumble>(extraBufferCapacity = 16)
    val rumbleEvents = mutableRumble.asSharedFlow()

    // A conflated revision, not a sensor sample stream. Only demand/ownership
    // changes publish; ordinary button/axis packets and motion samples do not.
    private val mutableLocalMotionRevision = MutableStateFlow(0L)
    val localMotionRevision: StateFlow<Long> = mutableLocalMotionRevision.asStateFlow()
    // All callers hold lock, so concurrent native/UI invalidations cannot be lost.
    private fun invalidateLocalMotionLocked() { mutableLocalMotionRevision.value++ }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var active: Active? = null
    private var localControllerMask = 0
    private val remoteControllerPorts = mutableSetOf<Int>()
    private val localCaps = mutableMapOf<Int, MoonlightPadCapabilities>()
    private val remoteCaps = mutableMapOf<Int, MoonlightPadCapabilities>()

    /** All calls are non-blocking for the Compose UI, including HTTPS launch negotiation. */
    fun start(owner: Any, hostId: String, appId: Int, surface: Surface, profile: MoonlightStreamProfile,
              displayRefreshHz: Float? = null, displayHdr10: Boolean? = null,
              resumeOnly: Boolean = false, excludedVideoFormats: Int = 0,
              safeDecoder: Boolean = false): Boolean {
        if (!MoonlightFeature.nativeAvailable || !surface.isValid || appId <= 0 || !prefs.moonlightEnabled) {
            com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream start rejected: surfaceValid=${surface.isValid} app=$appId enabled=${prefs.moonlightEnabled}")
            return false
        }
        val valid = runCatching { profile.validated() }.getOrNull() ?: run {
            com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream start rejected: invalid stream profile")
            return false
        }
        val session = synchronized(lock) {
            if (active != null) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream start rejected: previous session still active phase=${mutable.value.phase} stopIssued=${active?.stopIssued}")
                return false
            }
            Active(revision.incrementAndGet(), owner, hostId, appId, valid,
                com.ambient.tv.data.browse.BrowseWorkBudget.enterSession(
                    com.ambient.tv.data.browse.BrowseSessionKind.MOONLIGHT,
                )).also {
                active = it
                ownerBusy.value = true
                mutable.value = MoonlightStreamStatus(MoonlightStreamPhase.CONNECTING, owner = owner, generation = it.generation)
                invalidateLocalMotionLocked()
            }
        }
        com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream start generation=${session.generation} app=$appId ${valid.width}x${valid.height}@${valid.fps} resumeOnly=$resumeOnly safeDecoder=$safeDecoder")
        session.preparation = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val target = transport.verifiedHost(hostId)
                com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: host verified")
                // Playback authorization has just refreshed the pinned catalog. Reuse it only
                // for this exact freshly verified peer; direct entry or stale data still fetches.
                val cached = withContext(Dispatchers.IO) {
                    libraryStore.catalog(hostId)?.takeIf { it.peerIdentity == target.identity &&
                        libraryStore.isCatalogFresh(hostId, 15_000L) && libraryStore.isRecentlyOnline(hostId) }
                }
                val apps = cached?.apps ?: transport.loadApplications(target).apps
                val app = apps.firstOrNull { it.id == appId }
                    ?: throw SecurityException("App is no longer published by this paired host")
                val videoFormat = withContext(Dispatchers.IO) {
                    MoonlightHardwareVideo.initialize(context)
                    MoonlightHardwareVideo.supportedFormat(valid,
                        appHdrSupported = app.hdrSupported,
                        displayHdr10 = displayHdr10 ?: MoonlightHardwareVideo.displaySupportsHdr10(context),
                        hostCodecModes = target.hostCodecModes,
                    ) and excludedVideoFormats.inv()
                }
                if (videoFormat == 0) throw UnsupportedOperationException("No compatible hardware video decoder")
                if (!surface.isValid) throw IllegalStateException("Stream surface was destroyed")
                if (!isOwned(session)) return@launch
                if (!transport.current(target)) throw SecurityException("Moonlight host changed")
                if (!requestAudioFocus(session)) throw IllegalStateException("Audio focus denied")

                val rendererCaps = withContext(Dispatchers.IO) {
                    if (safeDecoder) 0 else runCatching {
                        MoonlightHardwareVideo.rendererCapabilities(valid, videoFormat)
                    }.getOrDefault(0)
                }
                if (!isOwned(session)) return@launch
                val decoderProfile = if (safeDecoder) valid.copy(experimentalLinearBlock = false) else valid
                val video = MoonlightMediaCodecRenderer(surface, decoderProfile, rendererCaps) { text, rejected ->
                    val remaining = videoFormat and rejected.inv()
                    val conservativeRetry = MoonlightHardwareVideo.hasAdvancedCapabilities(rendererCaps) ||
                        decoderProfile.experimentalLinearBlock
                    fail(session, text, retryable = conservativeRetry || rejected == 0 || remaining != 0,
                        rejectedVideoFormat = if (!conservativeRetry && remaining != 0) rejected else 0,
                        safeDecoderRetry = conservativeRetry)
                }
                val audio = MoonlightAudioTrackRenderer(valid.pacing, session.audioFocusIntent) { text -> fail(session, text, retryable = true) }
                val audioConfig = when (valid.audioChannels) {
                    6 -> MoonBridge.AUDIO_CONFIGURATION_51_SURROUND
                    8 -> MoonBridge.AUDIO_CONFIGURATION_71_SURROUND
                    else -> MoonBridge.AUDIO_CONFIGURATION_STEREO
                }
                val initialMask = synchronized(lock) { localControllerMask or remoteMask() }
                val config = StreamConfiguration.Builder()
                    .setApp(NvApp(app.title, app.id, app.hdrSupported))
                    .setResolution(valid.width, valid.height)
                    .setRefreshRate(valid.fps)
                    .setLaunchRefreshRate(valid.fps)
                    .setClientRefreshRateX100(displayRefreshHz?.takeIf { it.isFinite() && it in 1f..999f }
                        ?.let { (it * 100f).roundToInt() } ?: valid.fps * 100)
                    .setBitrate(valid.bitrateKbps)
                    .setSupportedVideoFormats(videoFormat)
                    .setAudioConfiguration(audioConfig)
                    // Match the pinned official client. NvConnection detects VPN/remote routes
                    // and overrides this LAN maximum to 1024 bytes for those connections.
                    .setMaxPacketSize(1392)
                    .setRemoteConfiguration(StreamConfiguration.STREAM_CFG_AUTO)
                    .setAttachedGamepadMask(initialMask)
                    .setColorSpace(MoonBridge.COLORSPACE_REC_709)
                    .setColorRange(MoonBridge.COLOR_RANGE_LIMITED)
                    .build()
                val connection = NvConnection(
                    context.applicationContext,
                    ComputerDetails.AddressTuple(target.profile.host, target.profile.port),
                    target.httpsPort, prefs.moonlightDeviceId, config, crypto, target.pinnedCertificate,
                ).apply { setAmbientStartPolicy(resumeOnly, target.serverId) }
                val stillOwned = synchronized(lock) {
                    if (active !== session || session.cancelled) false else {
                        session.connection = connection
                        session.launchStage = app.title
                        session.advertisedControllerMask = 0
                        session.video = video
                        session.audio = audio
                        mutable.value = MoonlightStreamStatus(
                            MoonlightStreamPhase.CONNECTING, app.title, "Sunshine GameStream",
                            owner = owner, generation = session.generation,
                        )
                        true
                    }
                }
                if (!stillOwned) {
                    releaseAudioFocus(session)
                    return@launch
                }
                session.trustJob = scope.launch {
                    combine(prefs.changes().onStart { emit(Unit) }, transport.trustRevisions) { _, _ -> Unit }
                        .collect {
                            if (isOwned(session) && !transport.current(target))
                                fail(session, context.getString(com.ambient.tv.R.string.moonlight_identity_changed))
                        }
                }
                // NvConnection spawns its own native start thread; callbacks are generation-gated.
                if (isOwned(session)) {
                    MoonBridge.consumeCallbackFailure()
                    com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: connecting videoFormat=$videoFormat")
                    connection.start(audio, video, callbacks(session))
                    // Also covers failures before connectionStarted can launch the normal telemetry job.
                    startCallbackWatchdog(session)
                }
            } catch (cancel: CancellationException) {
                stopSession(session)
                throw cancel
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream generation=${session.generation}: preparation failed: ${error.javaClass.simpleName}: ${error.message}")
                fail(session, context.getString(if (error is SecurityException)
                    com.ambient.tv.R.string.moonlight_identity_changed else com.ambient.tv.R.string.moonlight_stream_failed))
            }
        }
        session.preparation?.start()
        return true
    }

    /** Failed sessions can still own native teardown even after their public phase changes. */
    fun isBusy(): Boolean = synchronized(lock) { active != null }

    /** Public FAILED is not a native-idle signal; only confirmed teardown clears ownerBusy. */
    suspend fun awaitIdle(timeoutMs: Long): Boolean = awaitMoonlightOwnerIdle(ownerBusy, timeoutMs)

    fun generation(owner: Any): Long? = synchronized(lock) { active?.takeIf { it.owner === owner }?.generation }
    fun stop(owner: Any, generation: Long? = null) {
        val current = synchronized(lock) { active?.takeIf { it.owner === owner &&
            (generation == null || it.generation == generation) } } ?: return
        stopSession(current)
    }

    fun owns(owner: Any): Boolean = synchronized(lock) {
        active?.let { it.owner === owner && !it.cancelled } == true
    }

    private fun stopSession(session: Active) {
        synchronized(lock) {
            if (active !== session || session.stopIssued) return
            session.cancelled = true
            motionTimers.clear()
            invalidateLocalMotionLocked()
            session.audioFocusIntent.retire()
            session.audioFocusReconciler.retire()
            session.callbackWatchdog?.cancel()
            session.callbackWatchdog = null
            session.clipboardConsent.request(false)
            session.inputMailbox.close()
            session.stopIssued = true
            com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: stop requested started=${session.started}")
            session.metricsJob?.cancel()
            session.trustJob?.cancel()
            mutable.value = mutable.value.copy(
                phase = if (mutable.value.phase == MoonlightStreamPhase.FAILED) MoonlightStreamPhase.FAILED else MoonlightStreamPhase.STOPPING,
                clipboardSupported = false, clipboardReceiving = false)
        }
        val preparation = session.preparation
        preparation?.cancel()
        scope.launch(Dispatchers.IO) {
            val watchdog = scope.launch {
                kotlinx.coroutines.delay(6000)
                synchronized(lock) {
                    if (active === session) {
                        com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream generation=${session.generation}: teardown still running after 6 s")
                        mutable.value = mutable.value.copy(
                            phase = MoonlightStreamPhase.FAILED, error = "Moonlight teardown is still running",
                            retryable = false)
                    }
                }
            }
            try {
            // Gate packets immediately on retirement; pause/flush on the teardown worker.
            synchronized(lock) { session.audio }?.applyFocusIntent()
            preparation?.join()
            val connection = synchronized(lock) { session.connection }
            // No more input can enter after cancellation; drain the previous JNI call.
            synchronized(inputGate) {
                // A cancelled mailbox must not replay presses. Neutralize inputs already handed
                // to the host before native stop (which may keep the remote game running).
                if (connection != null && session.started) {
                    if (session.clipboardReceiving) {
                        runBestEffort { MoonBridge.setAmbientClipboardReception(false) }
                        session.clipboardReceiving = false
                    }
                    val mask = synchronized(lock) { desiredControllerMask() }.toShort()
                    for (port in 0..3) if (mask.toInt() and (1 shl port) != 0)
                        runBestEffort { connection.sendControllerInput(port.toShort(), mask, 0, 0, 0, 0, 0, 0, 0) }
                    // The mailbox is closed: neutralize motion directly before stopping native transport.
                    val gyros = synchronized(lock) { (localCaps.keys + remoteCaps.keys).filter { port ->
                        localCaps[port]?.gyroscope == true || remoteCaps[port]?.gyroscope == true
                    } }
                    gyros.forEach { port -> runBestEffort { connection.sendControllerMotionEvent(port.toByte(),
                        MoonBridge.LI_MOTION_TYPE_GYRO, 0f, 0f, 0f) } }
                    heldKeyboard.keys.forEach { key ->
                        runBestEffort { connection.sendKeyboardInput(key, KeyboardPacket.KEY_UP, 0, 0) }
                    }
                    inputOwnership.pressedMouseButtons().forEach { button ->
                        runBestEffort { connection.sendMouseButtonUp(button.toByte()) }
                    }
                    inputOwnership.activeTouchIds().forEach { id ->
                        runBestEffort { connection.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL, id,
                            0f, 0f, 0f, 0f, 0f, (-1).toShort()) }
                    }
                }
                heldKeyboard.clear()
                inputOwnership.clear()
                synchronized(lock) { motionRequests.clear(); pendingMotion.clear(); motionTimers.clear(); localMotionEnabled = false; localMotionEpoch++ }
            }
            var stopped = false
            repeat(3) {
                if (!stopped) {
                    stopped = runCatching { connection?.stop() }.isSuccess
                    if (!stopped) kotlinx.coroutines.delay(250)
                }
            }
            if (!stopped) {
                synchronized(lock) {
                    if (active === session) {
                        session.stopIssued = false
                        mutable.value = mutable.value.copy(phase = MoonlightStreamPhase.FAILED,
                            error = "Moonlight teardown failed; retry or restart the app", retryable = false)
                    }
                }
                return@launch
            }
            if (connection != null) MoonBridge.releaseStoppedSessionRefs()
            finishStopped(session)
            } finally { watchdog.cancel() }
        }
    }

    private fun isOwned(session: Active): Boolean = synchronized(lock) {
        active === session && !session.cancelled
    }

    /**
     * Keep UI callbacks independent of JNI and its locks. A session-local bounded mailbox
     * preserves discrete edges and reservations; only equivalent adjacent analog updates
     * can replace each other. Overflow ends the session rather than losing a release.
     */
    private fun enqueueInput(owner: Any, key: Any? = null, operation: () -> Unit) {
        val session = synchronized(lock) { active?.takeIf { it.owner === owner && !it.cancelled } } ?: return
        enqueueInput(session, key, operation)
    }

    /** Native callbacks/timers already know their generation; never resolve them against a replacement owner. */
    private fun enqueueInput(session: Active, key: Any? = null, operation: () -> Unit) {
        val offeredAt = System.nanoTime()
        val offer = session.inputMailbox.offerTimed(key, offeredAt) { queuedAt ->
            synchronized(inputGate) {
                if (isOwned(session)) {
                    val started = System.nanoTime()
                    session.inputLatency.recordUs((started - queuedAt) / 1000L)
                    session.inputLatestLatency.recordUs((started - offeredAt) / 1000L)
                    try { operation() } finally { session.inputOperationLatency.recordUs((System.nanoTime() - started) / 1000L) }
                }
            }
        }
        scheduleInputDrain(session, offer)
    }

    private fun scheduleInputDrain(session: Active, offer: MoonlightInputMailbox.Offer) {
        when (offer) {
            MoonlightInputMailbox.Offer.START -> inputExecutor.execute {
                while (true) {
                    val task = session.inputMailbox.take() ?: break
                    if (runCatching { task() }.isFailure) {
                        fail(session, "Moonlight input dispatch failed", retryable = true)
                        break
                    }
                }
            }
            MoonlightInputMailbox.Offer.OVERFLOW -> fail(session, "Moonlight input queue overflow", retryable = true)
            else -> Unit
        }
    }

    private fun enqueueRelative(owner: Any, kind: String, dx: Int, dy: Int, limit: Int,
                                operation: (NvConnection, Int, Int) -> Unit) {
        val session = synchronized(lock) { active?.takeIf { it.owner === owner && !it.cancelled } } ?: return
        val offeredAt = System.nanoTime()
        val offer = session.inputMailbox.offerRelativeTimed(kind, dx.coerceIn(-limit, limit),
            dy.coerceIn(-limit, limit), limit, offeredAt) { x, y, oldestAt, latestAt ->
            synchronized(inputGate) {
                val conn = synchronized(lock) {
                    active?.takeIf { it === session && it.started && !it.cancelled }?.connection
                }
                if (conn != null) {
                    val started = System.nanoTime()
                    session.inputLatency.recordUs((started - oldestAt) / 1000L)
                    session.inputLatestLatency.recordUs((started - latestAt) / 1000L)
                    try { operation(conn, x, y) } finally { session.inputOperationLatency.recordUs((System.nanoTime() - started) / 1000L) }
                }
            }
        }
        scheduleInputDrain(session, offer)
    }

    /** Hotplug-capable GameStream controller mask, shared with authenticated Companion phones. */
    private fun desiredControllerMask(): Int = localControllerMask or remoteMask()

    /** All native calls are outside the session lock; callbacks must not block on JNI. */
    private data class PadFrame(
        val connection: NvConnection?,
        val mask: Short,
        val arrivals: List<Pair<Int, MoonlightPadCapabilities>>,
    )

    private fun padFrame(owner: Any, change: () -> Unit): PadFrame = synchronized(lock) {
        val owned = active?.takeIf { it.owner === owner && !it.cancelled }
            ?: return@synchronized PadFrame(null, 0, emptyList())
        change()
        val session = owned.takeIf { it.started }
        val nextMask = desiredControllerMask()
        val newPorts = if (session == null) emptyList() else (0..3).filter { port ->
            nextMask and (1 shl port) != 0 &&
                session.advertisedControllerMask and (1 shl port) == 0
        }
        if (session != null) session.advertisedControllerMask = session.advertisedControllerMask and nextMask
        PadFrame(session?.connection, nextMask.toShort(), newPorts.map { port ->
            port to (if (port in remoteControllerPorts) remoteCaps[port] else localCaps[port]
                ?: MoonlightPadCapabilities())
        }.map { (port, caps) -> port to (caps ?: MoonlightPadCapabilities()) })
    }

    private fun sendArrivals(frame: PadFrame) {
        val connection = frame.connection ?: return
        for ((port, caps) in frame.arrivals) {
            var flags = 0
            if (caps.analogTriggers) flags = flags or MoonBridge.LI_CCAP_ANALOG_TRIGGERS.toInt()
            if (caps.rumble) flags = flags or MoonBridge.LI_CCAP_RUMBLE.toInt()
            if (caps.accelerometer) flags = flags or MoonBridge.LI_CCAP_ACCEL.toInt()
            if (caps.gyroscope) flags = flags or MoonBridge.LI_CCAP_GYRO.toInt()
            val result = runCatching { connection.sendControllerArrivalEvent(port.toByte(), frame.mask,
                MoonBridge.LI_CTYPE_XBOX, caps.buttons, flags.toShort()) }.getOrDefault(-1)
            if (result == 0) synchronized(lock) {
                active?.takeIf { it.connection === connection && !it.cancelled }?.let {
                    it.advertisedControllerMask = it.advertisedControllerMask or (1 shl port)
                }
            }
        }
    }

    fun sendGamepad(owner: Any,
        port: Short, mask: Short, buttons: Int, lt: Byte, rt: Byte,
        lx: Short, ly: Short, rx: Short, ry: Short,
        capabilities: MoonlightPadCapabilities = MoonlightPadCapabilities(),
    ) {
        enqueueInput(owner, MoonlightPadUpdateKey(false, port.toInt(), mask.toInt(), buttons, lt, rt, lx, ly, rx, ry, capabilities)) {
            if (port.toInt() !in 0..3) return@enqueueInput
            val removed = synchronized(lock) {
                (0..3).filter { p ->
                    p !in remoteControllerPorts && localControllerMask and (1 shl p) != 0 &&
                        (mask.toInt() and (1 shl p) == 0 ||
                            p == port.toInt() && localCaps[p]?.assignmentId != capabilities.assignmentId)
                }
            }
            removed.forEach { resetMotionPort(owner, it) }
            val frame = padFrame(owner) {
                val previousMask = localControllerMask
                val previousCapabilities = localCaps[port.toInt()]
                localControllerMask = mask.toInt() and 0xF
                localCaps.keys.retainAll((0..3).filter { localControllerMask and (1 shl it) != 0 }.toSet())
                if (localControllerMask and (1 shl port.toInt()) != 0) {
                    if (localCaps.put(port.toInt(), capabilities) != capabilities)
                        active?.let { it.advertisedControllerMask = it.advertisedControllerMask and (1 shl port.toInt()).inv() }
                }
                if (previousMask != localControllerMask || previousCapabilities != localCaps[port.toInt()])
                    invalidateLocalMotionLocked()
            }
            sendArrivals(frame)
            runBestEffort {
                frame.connection?.sendControllerInput(port, frame.mask, buttons, lt, rt, lx, ly, rx, ry)
            }
        }
    }

    /** Phone claims and physical devices never silently share a port. */
    fun remoteReservedPorts(owner: Any): Set<Int> = synchronized(lock) {
        if (active?.owner === owner) remoteControllerPorts.toSet() else emptySet()
    }

    fun setRemotePortActive(owner: Any, port: Int, enabled: Boolean) {
        enqueueInput(owner) {
            if (port !in 0..3) return@enqueueInput
            val changed = synchronized(lock) { (port in remoteControllerPorts) != enabled }
            if (changed) resetMotionPort(owner, port)
            val frame = padFrame(owner) {
                if (enabled) {
                    remoteControllerPorts.add(port)
                    remoteCaps.putIfAbsent(port, MoonlightPadCapabilities(rumble = true))
                } else {
                    remoteControllerPorts.remove(port)
                    remoteCaps.remove(port)
                    motionRequests.keys.removeAll { it.first == port }
                    pendingMotion.keys.removeAll { it.first == port }
                    motionTimers.cancelPort(port)
                }
                if (changed) invalidateLocalMotionLocked()
            }
            sendArrivals(frame)
            if (!enabled) runBestEffort {
                frame.connection?.sendControllerInput(port.toShort(), frame.mask, 0,
                    0, 0, 0, 0, 0, 0)
            }
        }
    }

    fun sendRemoteGamepad(owner: Any,
        port: Int, buttons: Int, lt: Byte, rt: Byte,
        lx: Short, ly: Short, rx: Short, ry: Short,
    ) {
        enqueueInput(owner, MoonlightPadUpdateKey(true, port, 0, buttons, lt, rt, lx, ly, rx, ry, null)) {
            if (port !in remoteReservedPorts(owner)) return@enqueueInput
            val frame = padFrame(owner) {}
            sendArrivals(frame)
            runBestEffort {
                frame.connection?.sendControllerInput(port.toShort(), frame.mask, buttons,
                    lt, rt, lx, ly, rx, ry)
            }
        }
    }

    fun setRemoteMotionCapabilities(owner: Any, port: Int, mask: Int) {
        enqueueInput(owner) {
            if (port !in remoteReservedPorts(owner)) return@enqueueInput
            val previous = synchronized(lock) { remoteCaps[port] }
            if (previous?.gyroscope == true && mask and 2 == 0) {
                neutralMotion(owner, port, MoonBridge.LI_MOTION_TYPE_GYRO)
                synchronized(lock) { motionRequests.remove(port to MoonBridge.LI_MOTION_TYPE_GYRO) }
            }
            if (previous?.accelerometer == true && mask and 1 == 0) synchronized(lock) {
                val key = port to MoonBridge.LI_MOTION_TYPE_ACCEL
                pendingMotion.remove(key); motionTimers.cancel(key); motionRequests.remove(key)
            }
            val frame = padFrame(owner) {
                val old = remoteCaps[port] ?: MoonlightPadCapabilities()
                val next = old.copy(accelerometer = mask and 1 != 0,
                    gyroscope = mask and 2 != 0)
                if (old != next) {
                    remoteCaps[port] = next
                    active?.let { it.advertisedControllerMask = it.advertisedControllerMask and (1 shl port).inv() }
                }
            }
            sendArrivals(frame)
        }
    }

    fun activeSize(owner: Any): Pair<Int, Int>? = synchronized(lock) {
        val session = active?.takeIf { it.owner === owner && !it.cancelled } ?: return@synchronized null
        val video = session.video?.metrics()
        if (video != null && video.width > 0 && video.height > 0) video.width to video.height
        else session.profile.width to session.profile.height
    }

    private fun remoteMask(): Int =
        remoteControllerPorts.fold(0) { mask, port -> mask or (1 shl port) }

    fun sendKeyboard(owner: Any, virtualKey: Short, pressed: Boolean, modifiers: Byte) {
        enqueueInput(owner) {
            val conn = synchronized(lock) { active?.takeIf { it.owner === owner && it.started && !it.cancelled }?.connection }
            val direction = if (pressed) KeyboardPacket.KEY_DOWN else KeyboardPacket.KEY_UP
            if (conn != null && runCatching { conn.sendKeyboardInput(virtualKey, direction, modifiers, 0) }.isSuccess) {
                if (pressed) heldKeyboard[virtualKey] = modifiers else heldKeyboard.remove(virtualKey)
            }
        }
    }

    fun sendMousePosition(owner: Any, x: Int, y: Int, width: Int, height: Int) {
        enqueueInput(owner, Triple("position", width, height)) {
            if (width !in 1..32767 || height !in 1..32767) return@enqueueInput
            val conn = synchronized(lock) { active?.takeIf { it.owner === owner && it.started && !it.cancelled }?.connection }
            runBestEffort {
                conn?.sendMousePosition(x.coerceIn(0, width).toShort(), y.coerceIn(0, height).toShort(),
                    width.toShort(), height.toShort())
            }
        }
    }

    fun sendMouseButton(owner: Any, pressed: Boolean, button: Int = 1, source: Int = 0) {
        enqueueInput(owner) {
            val conn = synchronized(lock) { active?.takeIf { it.owner === owner && it.started && !it.cancelled }?.connection }
            if (conn == null) return@enqueueInput
            val transition = inputOwnership.mouse(button, source, pressed) ?: return@enqueueInput
            runBestEffort {
                if (transition) conn.sendMouseButtonDown(button.toByte())
                else conn.sendMouseButtonUp(button.toByte())
            }
        }
    }

    fun sendMouseScroll(owner: Any, clicks: Int) {
        enqueueRelative(owner, "scroll", clicks, 0, 8) { conn, x, _ ->
            conn.sendMouseScroll(x.toByte())
        }
    }

    /** Normalized multi-contact touchscreen events; native GameStream owns remote touch state. */
    fun sendTouchEvent(owner: Any, type: Byte, pointerId: Int, x: Float, y: Float,
                       pressure: Float = 1f, source: Int = 0): Int {
        val id = inputOwnership.touchId(source, pointerId) ?: return MoonBridge.LI_ERR_UNSUPPORTED
        if (!x.isFinite() || !y.isFinite() || !pressure.isFinite()) return MoonBridge.LI_ERR_UNSUPPORTED
        val session = synchronized(lock) { active?.takeIf { it.owner === owner && it.started && !it.cancelled } }
            ?: return MoonBridge.LI_ERR_UNSUPPORTED
        if (session.touchSupported == false) return MoonBridge.LI_ERR_UNSUPPORTED
        fun dispatch(): Int {
            if (!isOwned(session)) return MoonBridge.LI_ERR_UNSUPPORTED
            val conn = session.connection ?: return MoonBridge.LI_ERR_UNSUPPORTED
            if (!inputOwnership.acceptsTouch(id, type)) return 0
            val result = runCatching {
                conn.sendTouchEvent(type, id, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f),
                    pressure.coerceIn(0f, 1f), 0f, 0f, (-1).toShort())
            }.getOrDefault(MoonBridge.LI_ERR_UNSUPPORTED)
            if (result == 0) inputOwnership.acceptedTouch(id, type)
            return result
        }
        // Only the first actual DOWN probes host support synchronously. The result is fixed for
        // this connection, so later contacts and MOVE events use the ordered worker.
        if (session.touchSupported == null) synchronized(inputGate) {
            val result = dispatch()
            if (type == MoonBridge.LI_TOUCH_EVENT_DOWN) {
                if (result == 0) session.touchSupported = true
                else if (result == MoonBridge.LI_ERR_UNSUPPORTED) session.touchSupported = false
            }
            return result
        }
        enqueueInput(session, if (type == MoonBridge.LI_TOUCH_EVENT_MOVE) "touch:$id" else null) {
            val result = dispatch()
            if (result != 0 && type != MoonBridge.LI_TOUCH_EVENT_MOVE)
                fail(session, "Moonlight touch input failed", retryable = true)
        }
        return 0
    }

    /** Enable physical sensor delivery only while the owning Activity accepts gameplay. */
    fun setLocalMotionEnabled(owner: Any, enabled: Boolean) {
        val (session, stoppedPorts) = synchronized(lock) {
            val current = active?.takeIf { it.owner === owner && !it.cancelled } ?: return
            if (localMotionEnabled == enabled) return
            localMotionEnabled = enabled
            localMotionEpoch++
            invalidateLocalMotionLocked()
            val ports = if (enabled) emptyList() else (0..3).filter {
                localControllerMask and (1 shl it) != 0 && it !in remoteControllerPorts
            }
            // Cancel physical deadlines at the focus/menu transition itself,
            // not after the ordered neutral report eventually reaches JNI.
            for (port in ports) {
                motionTimers.cancelPort(port)
                pendingMotion.keys.removeAll { it.first == port }
            }
            current to ports
        }
        // An angular rate is not a button: silence alone can leave a virtual gyro
        // at its last non-zero value. Preserve a discrete neutral report on menu/focus loss.
        stoppedPorts.forEach { clearGyroscope(session, it, remote = false) }
    }

    fun clearRemoteMotion(owner: Any, port: Int) {
        val session = synchronized(lock) { active?.takeIf { it.owner === owner && !it.cancelled } } ?: return
        clearGyroscope(session, port, remote = true)
    }

    private fun clearGyroscope(session: Active, port: Int, remote: Boolean) {
        if (port !in 0..3) return
        val owner = session.owner
        enqueueInput(session) {
            val matches = synchronized(lock) { (port in remoteControllerPorts) == remote }
            if (matches) {
                neutralMotion(owner, port, MoonBridge.LI_MOTION_TYPE_GYRO)
                synchronized(lock) {
                    val key = port to MoonBridge.LI_MOTION_TYPE_ACCEL
                    pendingMotion.remove(key); motionTimers.cancel(key)
                }
            }
        }
    }

    fun localMotionRate(owner: Any, port: Int, type: Byte, assignment: Long, generation: Long): Int = synchronized(lock) {
        val caps = localCaps[port]
        if (active?.let { it.owner === owner && it.generation == generation && it.started && !it.cancelled } != true ||
            !localMotionEnabled || caps?.assignmentId != assignment || assignment == 0L || port !in 0..3 || port in remoteControllerPorts ||
            localControllerMask and (1 shl port) == 0 ||
            (type == MoonBridge.LI_MOTION_TYPE_ACCEL && !caps.accelerometer) ||
            (type == MoonBridge.LI_MOTION_TYPE_GYRO && !caps.gyroscope)) 0
        else motionRequests[port to type]?.first ?: 0
    }

    fun sendLocalMotion(owner: Any, port: Int, type: Byte, x: Float, y: Float, z: Float, assignment: Long, generation: Long) {
        val session: Active
        val epoch: Long
        synchronized(lock) {
            if (localMotionRate(owner, port, type, assignment, generation) == 0) return
            session = active ?: return
            epoch = localMotionEpoch
        }
        // Keep the validated session, and check its epoch again before native delivery.
        sendMotionReport(session, port, type, x, y, z, epoch, assignment)
    }

    /** Motion from the authenticated Companion stream, in GameStream wire units. */
    fun sendMotion(owner: Any, port: Int, type: Byte, x: Float, y: Float, z: Float) {
        val session = synchronized(lock) { active?.takeIf { it.owner === owner && !it.cancelled } } ?: return
        sendMotionReport(session, port, type, x, y, z, null, null)
    }

    /** Called only by the ordered input worker. No JNI call under the session lock. */
    private fun neutralMotion(owner: Any, port: Int, type: Byte) {
        val conn = synchronized(lock) {
            val key = port to type
            pendingMotion.remove(key); motionTimers.cancel(key)
            val request = motionRequests[key]
            if (request != null) motionRequests[key] = request.first to 0L
            val caps = if (port in remoteControllerPorts) remoteCaps[port] else localCaps[port]
            if (type == MoonBridge.LI_MOTION_TYPE_GYRO && caps?.gyroscope == true)
                active?.takeIf { it.owner === owner && it.started && !it.cancelled }?.connection
            else null
        }
        runBestEffort { conn?.sendControllerMotionEvent(port.toByte(), type, 0f, 0f, 0f) }
    }

    private fun resetMotionPort(owner: Any, port: Int) {
        neutralMotion(owner, port, MoonBridge.LI_MOTION_TYPE_GYRO)
        synchronized(lock) {
            motionRequests.keys.removeAll { it.first == port }
            pendingMotion.keys.removeAll { it.first == port }
            motionTimers.cancelPort(port)
            active?.let { it.advertisedControllerMask = it.advertisedControllerMask and (1 shl port).inv() }
        }
    }

    private fun motionAllowed(owner: Any, key: Pair<Int, Byte>, sample: MotionReport): Boolean {
        val (port, type) = key
        val caps = if (sample.localEpoch == null) remoteCaps[port] else localCaps[port]
        val present = if (sample.localEpoch == null) port in remoteControllerPorts
            else localMotionEnabled && localMotionEpoch == sample.localEpoch && caps?.assignmentId == sample.assignment &&
                port !in remoteControllerPorts &&
                localControllerMask and (1 shl port) != 0
        return active?.let { it.owner === owner && !it.cancelled } == true && present &&
            (if (type == MoonBridge.LI_MOTION_TYPE_GYRO) caps?.gyroscope == true else caps?.accelerometer == true)
    }

    private fun sendMotionReport(session: Active, port: Int, type: Byte,
                                 x: Float, y: Float, z: Float, localEpoch: Long?, assignment: Long?) {
        if (port !in 0..3 || !x.isFinite() || !y.isFinite() || !z.isFinite() ||
            (type != MoonBridge.LI_MOTION_TYPE_ACCEL && type != MoonBridge.LI_MOTION_TYPE_GYRO)) return
        val key = port to type
        val sample = MotionReport(x, y, z, localEpoch, assignment)
        enqueueInput(session, Triple("motion", port, type)) {
            synchronized(lock) {
                if (!isOwned(session) || !motionAllowed(session.owner, key, sample)) return@enqueueInput
                pendingMotion[key] = sample
            }
            flushMotion(session, key)
        }
    }

    /** At most one deferred flush and one latest sample per controller/sensor. A rate-limited
     * final zero is retained, even if the Companion never repeats that sample. */
    private fun flushMotion(session: Active, key: Pair<Int, Byte>) {
        val dispatch = synchronized(lock) {
            if (!isOwned(session)) return
            val sample = pendingMotion[key] ?: return
            if (!motionAllowed(session.owner, key, sample)) {
                pendingMotion.remove(key); motionTimers.cancel(key); return
            }
            val request = motionRequests[key] ?: return
            if (!session.started || request.first <= 0) return
            val now = System.nanoTime()
            val wait = moonlightMotionWaitNanos(request.first, request.second, now)
            if (wait > 0) {
                motionTimers.startIfAbsent(key, scope, Dispatchers.IO, (wait + 999_999L) / 1_000_000L) { timer ->
                    // A reset may race with the timer's wakeup. Check before
                    // enqueueing and again on the ordered input worker.
                    val current = synchronized(lock) { isOwned(session) && motionTimers.isCurrent(key, timer) }
                    if (current) enqueueInput(session) {
                        val consumed = synchronized(lock) {
                            isOwned(session) && motionTimers.consume(key, timer)
                        }
                        if (consumed) flushMotion(session, key)
                    }
                }
                return
            }
            motionTimers.cancel(key)
            pendingMotion.remove(key)
            motionRequests[key] = request.first to now
            session.connection to sample
        }
        val (conn, sample) = dispatch
        val (port, type) = key
        val limit = if (type == MoonBridge.LI_MOTION_TYPE_ACCEL) 200f else 8000f
        runBestEffort { conn?.sendControllerMotionEvent(port.toByte(), type,
            sample.x.coerceIn(-limit, limit), sample.y.coerceIn(-limit, limit), sample.z.coerceIn(-limit, limit)) }
    }

    fun sendMouseMove(owner: Any, dx: Int, dy: Int) {
        enqueueRelative(owner, "mouse", dx, dy, 32767) { conn, x, y ->
            conn.sendMouseMove(x.toShort(), y.toShort())
        }
    }

    /** Remote text entry is explicit, short and independent of Android system-key controls. */
    fun sendText(owner: Any, text: String) {
        enqueueInput(owner) {
            val clean = moonlightBoundedText(text)
            if (clean.isEmpty()) return@enqueueInput
            val conn = synchronized(lock) { active?.takeIf { it.owner === owner && it.started && !it.cancelled }?.connection }
            runBestEffort { conn?.sendUtf8Text(clean) }
        }
    }

    /** Clipboard operations share the input teardown gate and require the exact owner/generation. */
    private fun clipboardSession(owner: Any, generation: Long): Active? = synchronized(lock) {
        active?.takeIf { it.owner === owner && it.generation == generation && it.started &&
            !it.cancelled && mutable.value.phase == MoonlightStreamPhase.STREAMING && mutable.value.clipboardSupported }
    }

    fun setClipboardReception(owner: Any, generation: Long, enabled: Boolean) {
        val (session, request) = synchronized(lock) {
            val target = clipboardSession(owner, generation) ?: return
            val request = target.clipboardConsent.request(enabled)
            // Revoke Java-side access immediately, even when native input is busy.
            mutable.value = mutable.value.copy(clipboardReceiving = false)
            target to request
        }
        enqueueInput(session, "clipboard-reception") {
            if (clipboardSession(owner, generation) !== session ||
                !session.clipboardConsent.isCurrent(request)) return@enqueueInput
            val accepted = runCatching { MoonBridge.setAmbientClipboardReception(enabled) }.getOrDefault(false)
            session.clipboardReceiving = enabled && accepted
            synchronized(lock) {
                if (active === session && !session.cancelled &&
                    session.clipboardConsent.acknowledge(request, accepted))
                    mutable.value = mutable.value.copy(clipboardReceiving = session.clipboardConsent.canReceive())
            }
        }
    }

    suspend fun sendClipboard(owner: Any, generation: Long, text: String): Boolean = withContext(Dispatchers.IO) {
        val frame = MoonlightClipboardWire.encode(text, kotlin.random.Random.nextInt()) ?: return@withContext false
        try {
            synchronized(inputGate) {
                // A panel may be revoked while this operation is waiting for the gate.
                coroutineContext.ensureActive()
                if (clipboardSession(owner, generation) == null) false
                else runCatching { MoonBridge.sendAmbientClipboard(frame) == 0 }.getOrDefault(false)
            }
        } finally { frame.fill(0) }
    }

    suspend fun takeClipboard(owner: Any, generation: Long): String? = withContext(Dispatchers.IO) {
        synchronized(inputGate) {
            coroutineContext.ensureActive()
            val session = clipboardSession(owner, generation) ?: return@synchronized null
            val permit = session.clipboardConsent.receivePermit() ?: return@synchronized null
            if (!session.clipboardReceiving) return@synchronized null
            val frame = runCatching { MoonBridge.takeAmbientClipboard() }.getOrNull() ?: return@synchronized null
            try {
                coroutineContext.ensureActive()
                if (session.clipboardConsent.receivePermit() !== permit || clipboardSession(owner, generation) !== session)
                    return@synchronized null
                val decoded = MoonlightClipboardWire.decode(frame)
                coroutineContext.ensureActive()
                decoded.takeIf { session.clipboardConsent.receivePermit() === permit &&
                    clipboardSession(owner, generation) === session }
            } finally { frame.fill(0) }
        }
    }

    private fun callbacks(session: Active): NvConnectionListener = object : NvConnectionListener {
        override fun stageStarting(stage: String) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: stage $stage")
        }
        override fun stageComplete(stage: String) = Unit
        override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) {
            com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream generation=${session.generation}: stage $stage failed error=$errorCode portFlags=$portFlags")
            val text = when (moonlightStartFailure(stage == session.launchStage, portFlags, errorCode)) {
                MoonlightStartFailure.LAUNCH_REJECTED ->
                    context.getString(com.ambient.tv.R.string.moonlight_launch_rejected, stage, errorCode)
                MoonlightStartFailure.LAUNCH_DROPPED ->
                    context.getString(com.ambient.tv.R.string.moonlight_launch_dropped, stage)
                MoonlightStartFailure.STREAM -> "Sunshine connection failed ($errorCode)"
            }
            fail(session, text)
        }
        override fun connectionStarted() {
            com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: connection started")
            val wasCancelled = synchronized(lock) {
                if (active !== session) return
                session.started = true
                invalidateLocalMotionLocked()
                if (!session.cancelled) {
                    val clipboardSupported = runCatching { MoonBridge.ambientClipboardSupported() }.getOrDefault(false)
                    mutable.value = mutable.value.copy(phase = MoonlightStreamPhase.STREAMING,
                        clipboardSupported = clipboardSupported, clipboardReceiving = false)
                    libraryStore.recordLaunch(session.hostId, session.appId)
                }
                session.cancelled
            }
            if (wasCancelled) stopSession(session)
            else scope.launch {
                enqueueInput(session) { if (isOwned(session)) sendArrivals(padFrame(session.owner) {}) }
                startMetrics(session)
            }
        }
        override fun connectionTerminated(errorCode: Int) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: connection terminated error=$errorCode cancelled=${session.cancelled}")
            if (errorCode != 0 && !session.cancelled)
                fail(session, "Sunshine stream disconnected ($errorCode)", retryable = true,
                    adaptNetworkQuality = session.networkPoor && session.profile.adaptiveQuality)
            else stopSession(session)
        }
        override fun connectionStatusUpdate(connectionStatus: Int) {
            if (isOwned(session)) session.networkPoor = connectionStatus == MoonBridge.CONN_STATUS_POOR
        }
        override fun displayMessage(message: String) {
            when (message) {
                NvConnection.AMBIENT_OTHER_APP_RUNNING ->
                    fail(session, context.getString(com.ambient.tv.R.string.moonlight_other_app_running))
                "ambient:resume-not-running" ->
                    fail(session, context.getString(com.ambient.tv.R.string.moonlight_stream_ended))
            }
        }
        override fun displayTransientMessage(message: String) = Unit
        override fun rumble(controllerNumber: Short, lowFreqMotor: Short, highFreqMotor: Short) {
            if (controllerNumber.toInt() !in 0..3 || !isOwned(session)) return
            mutableRumble.tryEmit(MoonlightRumble(controllerNumber.toInt(),
                lowFreqMotor.toInt() and 0xffff, highFreqMotor.toInt() and 0xffff, session.generation))
        }
        override fun rumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {
            // Trigger rumble is not advertised; do not map it to the ordinary motors.
        }
        override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {
            if (isOwned(session)) session.video?.setHdrMode(enabled, hdrMetadata)
        }
        override fun setMotionEventState(controllerNumber: Short, motionType: Byte, reportRateHz: Short) {
            val port = controllerNumber.toInt()
            if (port !in 0..3 ||
                (motionType != MoonBridge.LI_MOTION_TYPE_ACCEL && motionType != MoonBridge.LI_MOTION_TYPE_GYRO)) return
            enqueueInput(session) {
                if (!isOwned(session)) return@enqueueInput
                val rate = (reportRateHz.toInt() and 0xffff).coerceIn(0, 120)
                val key = port to motionType
                if (rate == 0 && motionType == MoonBridge.LI_MOTION_TYPE_GYRO)
                    neutralMotion(session.owner, port, motionType)
                synchronized(lock) {
                    if (!isOwned(session) || desiredControllerMask() and (1 shl port) == 0) return@enqueueInput
                    motionTimers.cancel(key)
                    if (rate == 0) pendingMotion.remove(key)
                    val previousRate = motionRequests[key]?.first ?: 0
                    motionRequests[key] = rate to 0L
                    if (previousRate != rate && port !in remoteControllerPorts)
                        invalidateLocalMotionLocked()
                }
                if (rate > 0) flushMotion(session, key)
            }
        }
        override fun setControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) = Unit
    }

    /** Keep the existing safety cadence even before connectionStarted, but bind
     * the poller and its atomic native failure read to this exact generation. */
    private fun startCallbackWatchdog(session: Active) {
        synchronized(lock) {
            if (active !== session || session.cancelled || session.callbackWatchdog != null) return
            session.callbackWatchdog = scope.launch(Dispatchers.IO) {
                while (isOwned(session)) {
                    kotlinx.coroutines.delay(500)
                    val failed = synchronized(lock) {
                        if (active !== session || session.cancelled) return@launch
                        // This JNI method is an atomic exchange, not a blocking device call.
                        MoonBridge.consumeCallbackFailure()
                    }
                    if (failed) {
                        fail(session, "Moonlight native callback failed", retryable = true)
                        break
                    }
                }
            }
        }
    }

    private fun startMetrics(session: Active) {
        synchronized(lock) {
            if (active !== session || session.cancelled || session.metricsJob != null) return
            session.metricsJob = scope.launch(Dispatchers.IO) {
                var lastReceived = 0L
                val videoHealth = MoonlightVideoHealth()
                var poorNetworkSeconds = 0
                var requiredHdrMissingSeconds = 0
                var lastMissing = 0L
                val avPolicy = MoonlightAvQueuePolicy()
                val networkBuffers = MoonlightNetworkBufferPolicy(session.profile.pacing)
                var appliedNetworkBuffers = MoonlightNetworkBufferPolicy.Targets()
                val metricsStartedAt = System.nanoTime()
                while (isOwned(session)) {
                    kotlinx.coroutines.delay(1000)
                    if (!isOwned(session)) break
                    val video = session.video?.metrics() ?: continue
                    val audio = runCatching { session.audio?.metrics() }.getOrNull() ?: MoonlightAudioMetrics()
                    requiredHdrMissingSeconds = if (session.profile.hdrMode == "on" &&
                        (video.hdrSignaled != true || !video.hdr || video.hdrTransitionPending || video.hdrOutputEvidence == "mismatch"))
                        requiredHdrMissingSeconds + 1 else 0
                    if (requiredHdrMissingSeconds >= 5) {
                        fail(session, "Required HDR10 signal or decoder output not established", retryable = false)
                        break
                    }
                    val rtt = synchronized(inputGate) {
                        if (isOwned(session)) runCatching { MoonBridge.getEstimatedRttInfo() }.getOrNull() else null
                    }
                    val pendingVideo = synchronized(inputGate) {
                        // Missing JNI evidence is not an empty queue. In particular,
                        // do not authorize audio queue reduction against a fabricated zero.
                        if (isOwned(session)) runCatching { MoonBridge.getPendingVideoFrames() }.getOrDefault(-1)
                            .coerceAtLeast(-1) else -1
                    }
                    val intervalReceived = (video.received - lastReceived).coerceAtLeast(0L)
                    val intervalMissing = (video.missing - lastMissing).coerceAtLeast(0L)
                    lastReceived = video.received
                    lastMissing = video.missing
                    val bufferTargets = networkBuffers.sample(rtt?.let { it.toInt().takeIf { n -> n >= 0 } },
                        session.networkPoor, intervalMissing, intervalReceived)
                    if (bufferTargets != appliedNetworkBuffers) {
                        synchronized(inputGate) {
                            if (isOwned(session)) runBestEffort {
                                MoonBridge.setNetworkBufferTargets(bufferTargets.audioReorderMs, bufferTargets.videoBufferTier)
                                appliedNetworkBuffers = bufferTargets
                            }
                        }
                    }
                    // Do not interrupt a healthy or static stream solely because of a noisy
                    // status callback. Only opt-in, sustained packet loss permits a resume.
                    val highLoss = intervalMissing > 2 && intervalMissing * 10 > intervalReceived + intervalMissing
                    poorNetworkSeconds = if (session.networkPoor && highLoss) poorNetworkSeconds + 1
                        else (poorNetworkSeconds - 1).coerceAtLeast(0)
                    if (session.profile.adaptiveQuality && session.profile.bitrateKbps > 1000 && poorNetworkSeconds >= 10) {
                        fail(session, "Moonlight network loss: reconnecting at lower bitrate", retryable = true,
                            adaptNetworkQuality = true)
                        break
                    }
                    val now = System.nanoTime()
                    val health = videoHealth.sample(now, metricsStartedAt, video, pendingVideo,
                        moonlightVideoBacklogThreshold(video.fps.takeIf { it > 0 } ?: session.profile.fps))
                    if (health.recover) session.video?.requestRecovery()
                    if (health.stalled) {
                        fail(session, "Moonlight decoder stopped producing frames", retryable = true,
                            safeDecoderRetry = video.compressedInputPath == "linear_block" ||
                                session.profile.experimentalLinearBlock)
                        break
                    }
                    val queueBalance = avPolicy.sample(now, audio, video, pendingVideo)
                    session.audio?.setQueueReduction(queueBalance.reductionMs, audio.audioGeneration)
                    // Capture diagnostic counters once outside the session lock.
                    val inputOldest = session.inputLatency.sample()
                    val inputLatest = session.inputLatestLatency.snapshot()
                    val inputOperation = session.inputOperationLatency.snapshot()
                    synchronized(lock) {
                        if (active === session && !session.cancelled)
                            mutable.value = mutable.value.copy(metrics = MoonlightStreamMetrics(
                                video, audio, rtt?.let { (it shr 32).toInt().takeIf { n -> n >= 0 } },
                                rtt?.let { it.toInt().takeIf { n -> n >= 0 } }, health.outputFps ?: 0.0,
                                health.callbackFps ?: 0.0, pendingVideo, session.networkPoor,
                                inputOldest.p95Ms, session.inputMailbox.depth(),
                                queueBalance.differenceMs, queueBalance.reductionMs, sampledAtNanos = now,
                                measurementId = session.measurementId, inputOldestHistogram = inputOldest.buckets,
                                inputLatestHistogram = inputLatest, inputOperationHistogram = inputOperation,
                                outputFpsKnown = health.outputFps != null, presentedFpsKnown = health.callbackFps != null))
                    }
                }
            }
        }
    }

    private fun requestAudioFocus(session: Active): Boolean {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            // Unchanged baseline: the system ducks short interruptions; the sink is
            // only muted and flushed for a real transient loss.
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ focus ->
                if (isOwned(session)) {
                    when (focus) {
                        AudioManager.AUDIOFOCUS_LOSS -> stopSession(session)
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            session.audioFocusIntent.suspendAudio()
                            reconcileAudioFocusAsync(session)
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            session.audioFocusIntent.grant()
                            reconcileAudioFocusAsync(session)
                        }
                    }
                }
            }, android.os.Handler(android.os.Looper.getMainLooper())).build()
        val granted = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) return false
        val keep = synchronized(lock) {
            if (active !== session || session.cancelled) false
            else { session.audioFocus = request; session.audioFocusIntent.grantInitial(); true }
        }
        if (!keep) audioManager.abandonAudioFocusRequest(request)
        return keep
    }

    /** AudioTrack pause/flush/play can block in the device service. Never do this on Main.
     * Each worker reads the latest session-owned snapshot under the sink lock, so reordered
     * workers cannot resurrect an older focus epoch.
     */
    private fun reconcileAudioFocusAsync(session: Active) {
        session.audioFocusReconciler.request(scope, Dispatchers.IO) {
            synchronized(lock) { session.audio.takeIf { active === session && !session.cancelled } }
                ?.applyFocusIntent()
        }
    }

    private fun releaseAudioFocus(session: Active) {
        val request = synchronized(lock) {
            session.audioFocus.also { session.audioFocus = null }
        } ?: return
        audioManager.abandonAudioFocusRequest(request)
    }

    private fun fail(session: Active, text: String, retryable: Boolean = false,
                     rejectedVideoFormat: Int = 0, adaptNetworkQuality: Boolean = false,
                     safeDecoderRetry: Boolean = false) {
        synchronized(lock) {
            if (active !== session || session.cancelled) return
            com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "Stream generation=${session.generation}: failed: $text retryable=$retryable")
            mutable.value = mutable.value.copy(phase = MoonlightStreamPhase.FAILED, error = text, retryable = retryable && (session.started || rejectedVideoFormat != 0 || safeDecoderRetry),
                rejectedVideoFormat = rejectedVideoFormat, adaptNetworkQuality = adaptNetworkQuality,
                safeDecoderRetry = safeDecoderRetry)
        }
        stopSession(session)
    }

    private fun finishStopped(session: Active) {
        val videoReleased = runCatching { session.video?.finishCleanup() != false }.getOrDefault(false)
        val audioReleased = runCatching { session.audio?.finishCleanup() != false }.getOrDefault(false)
        if (audioReleased) runBestEffort { releaseAudioFocus(session) }
        if (!videoReleased || !audioReleased) {
            synchronized(lock) { if (active === session) {
                session.stopIssued = false
                mutable.value = mutable.value.copy(phase = MoonlightStreamPhase.FAILED,
                    error = "Moonlight renderer teardown incomplete; retry or restart the app", retryable = false)
            } }
            return
        }
        synchronized(lock) {
            if (active !== session) return
            localControllerMask = 0
            remoteControllerPorts.clear()
            localCaps.clear(); remoteCaps.clear()
            active = null
            // Only confirmed transport, audio and decoder teardown retires the budget lease.
            session.browseLease.close()
            invalidateLocalMotionLocked()
            com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "Stream generation=${session.generation}: stopped")
            mutable.value = mutable.value.copy(
                phase = if (mutable.value.phase == MoonlightStreamPhase.FAILED)
                    MoonlightStreamPhase.FAILED else MoonlightStreamPhase.ENDED,
            )
            ownerBusy.value = false
        }
    }
}
