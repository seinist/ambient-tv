@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.display

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.Window
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeColorFilter
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.HdrStandard
import com.ambient.tv.ui.player.HdrSupport
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.hdrDiagnosticDemand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import com.ambient.tv.ui.settings.HdrControlDisplayObserver
import com.ambient.tv.util.runBestEffort
import timber.log.Timber

/** Requested UI mode only. This is not a measurement of the TV's HDMI output. */
internal class UiHdrState(
    private val mainWindow: Window,
    internal val canvasHdrSupported: Boolean = true,
) : UiHdrOutput {
    internal val conversionExperiment = com.ambient.tv.ui.player.PlayerHdrWindowExperiment(mainWindow)
    /** Requested window budget is not proof of HDR pixels or HDMI output. */
    var requestedWindowHeadroom by mutableFloatStateOf(1f)
        private set
    var headroom by mutableFloatStateOf(1f)
        private set
    var failed by mutableStateOf(false)
        private set
    var sdrToHdrStatus by mutableStateOf(SdrToHdrStatus.OFF)
        private set
    private var conversionHandle: PlaybackHandle? = null
    private val windows = linkedSetOf(mainWindow)
    private val controller = UiHdrController(this)
    private var popupCount by mutableIntStateOf(0)
    private var ambientAutomatic = true
    private val ambient = mutableStateListOf<AmbientHdrLease>()
    private val nativeOutputs = mutableStateListOf<NativeUiHdrLease>()
    internal val nativeOwner: NativeUiHdrLease? get() = nativeOutputs.lastOrNull()
    private val ambientFailures = mutableSetOf<AmbientHdrLease>()
    private var ambientWindowSince = 0L
    internal val ambientOwner: AmbientHdrLease? get() {
        val priority = ambient.maxOfOrNull { it.priority } ?: return null
        return ambient.lastOrNull { it.priority == priority }
    }
    internal val suspended: Boolean get() = popupCount > 0

    internal fun configureMode(mode: String) {
        ambientAutomatic = normalizedUiHdrMode(mode) == "auto"
        reset()
    }

    internal fun attachAmbient(lease: AmbientHdrLease) {
        if (lease in ambient) return
        val oldOwner = ambientOwner
        if (ambientAutomatic && (oldOwner == null || lease.priority >= oldOwner.priority)) reset()
        ambient.add(lease)
    }

    internal fun detachAmbient(lease: AmbientHdrLease) {
        val wasOwner = ambientOwner === lease
        if (!ambient.remove(lease)) return
        ambientFailures.remove(lease)
        try { val _ = lease.update(null) } finally { if (ambientAutomatic && wasOwner) reset() }
    }

    internal fun attachNative(lease: NativeUiHdrLease) {
        if (lease in nativeOutputs) return
        if (ambientAutomatic && ambientOwner == null) reset()
        nativeOutputs.add(lease)
    }

    internal fun detachNative(lease: NativeUiHdrLease) {
        val wasOwner = nativeOwner === lease
        if (!nativeOutputs.remove(lease)) return
        if (ambientAutomatic && ambientOwner == null && wasOwner) reset()
    }

    internal fun updateNative(facts: UiHdrEligibility, identity: Any?) {
        // Native game output is independent. Never request a video conversion or
        // change its swapchain, shader, resolution or core because UI HDR changes.
        stopVideoConversion()
        if (failed) return
        update(facts, identity)
    }

    internal fun updateAmbient(facts: UiHdrEligibility, request: SdrToHdrRequest?, identity: Any?) {
        stopVideoConversion()
        if (failed) return
        val owner = ambientOwner ?: return
        ambient.filter { it !== owner }.forEach { val _ = it.update(null) }
        // SurfaceControlViewHost's public API cannot request a Canvas HDR color mode.
        // Keep only that Canvas in SDR; independent video/projectM HDR surfaces still work.
        if (owner.windowOutput && !canvasHdrSupported) {
            val _ = owner.update(null)
            controller.reset()
            headroom = 1f
            ambientWindowSince = 0L
            return
        }
        val safeRequest = request.takeIf { !suspended && !failed && owner.canRequest() && owner !in ambientFailures }
        if (owner.windowOutput) {
            // Configure the Canvas HDR target before publishing a shader request.
            val budget = ambientHdrHeadroom(facts, safeRequest)
            update(facts.copy(headroom = budget), identity)
            val status = owner.update(safeRequest.takeIf { headroom > 1f })
            if (headroom <= 1f) ambientWindowSince = 0L
            else if (ambientWindowSince == 0L) ambientWindowSince = SystemClock.elapsedRealtime()
            val unconfirmed = headroom > 1f && (facts.headroom == null || facts.headroom <= 1f) &&
                SystemClock.elapsedRealtime() - ambientWindowSince >= 2500L
            if (status == SdrToHdrStatus.FAILED || status == SdrToHdrStatus.UNAVAILABLE || unconfirmed) {
                ambientFailures.add(owner)
                val _ = owner.update(null)
                controller.reset()
                headroom = 1f
                ambientWindowSince = 0L
                Timber.w("Ambient HDR target not confirmed; retaining SDR for this presentation")
            }
        } else {
            val status = owner.update(safeRequest)
            // A confirmed PQ surface must request the HDR window even while the display
            // still reports SDR. Waiting for its ratio here makes the TV switch circular.
            update(ambientSurfaceHdrEligibility(facts, safeRequest, status), identity)
        }
    }

    internal fun updateVideoConversion(handle: PlaybackHandle?, request: SdrToHdrRequest?, enabled: Boolean) {
        // Revoke any previously owned request once, but never poll a renderer's
        // conversion/restore code merely because a normal SDR/HDR video is playing.
        if (!enabled || nativeOwner != null) {
            stopVideoConversion()
            if (enabled && !failed) sdrToHdrStatus = SdrToHdrStatus.UNAVAILABLE
            return
        }
        if (conversionHandle !== handle) stopVideoConversion()
        // A failed release cannot establish a second conversion owner. The old
        // surface may still be routed through the failed conversion path.
        if (failed) {
            sdrToHdrStatus = SdrToHdrStatus.FAILED
            return
        }
        conversionHandle = handle
        // Enforce the opt-in at the output boundary, not only in the polling caller.
        val safeRequest = request.takeIf { !suspended && !failed && ambientOwner == null }
        val result = handle?.updateSdrToHdr(safeRequest)
        sdrToHdrStatus = when {
            safeRequest == null || result == null -> SdrToHdrStatus.UNAVAILABLE
            else -> result
        }
    }

    private fun stopVideoConversion() {
        val handle = conversionHandle
        conversionHandle = null
        // Preserve the actual cleanup failure across subsequent idle/reset calls.
        if (handle == null && failed && sdrToHdrStatus == SdrToHdrStatus.FAILED) return
        sdrToHdrStatus = SdrToHdrStatus.OFF
        try {
            check(handle?.updateSdrToHdr(null) != SdrToHdrStatus.FAILED) { "Renderer rejected HDR conversion cleanup" }
        } catch (e: Exception) {
            failed = true
            // Roll back immediately, even when called outside the sample loop.
            // Never leave an HDR request alive after losing conversion ownership.
            controller.fail()
            headroom = 1f
            sdrToHdrStatus = SdrToHdrStatus.FAILED
            Timber.w(e, "SDR to HDR cleanup failed")
        }
    }

    override fun hdr(headroom: Float) {
        windows.forEach { request(it, headroom) }
        requestedWindowHeadroom = headroom
        Timber.d("UI HDR requested; headroom=%s (HDMI output unverified)", headroom)
    }

    override fun sdr() {
        // Attempt every window even if one vendor window implementation throws.
        var failure: Exception? = null
        windows.forEach { window ->
            try { request(window, 1f) } catch (e: Exception) { failure = e }
        }
        // A failed rollback is reported separately; never advertise successful HDR
        // after starting restoration even when one vendor window could not restore.
        requestedWindowHeadroom = 1f
        failure?.let { throw it }
    }

    private fun request(window: Window, ratio: Float) {
        if (ratio > 1f) {
            // setDesiredHdrHeadroom is API 35. COLOR_MODE_HDR without that cap washes SDR UI out.
            if (Build.VERSION.SDK_INT < 35) error("HDR UI headroom requires API 35")
            window.colorMode = ActivityInfo.COLOR_MODE_HDR
            window.setDesiredHdrHeadroom(minOf(ratio, UI_HDR_HEADROOM_CAP))
            // This getter confirms the request, not that the TV has changed its output mode.
            check(window.colorMode == ActivityInfo.COLOR_MODE_HDR)
        } else {
            window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
            if (Build.VERSION.SDK_INT >= 35) window.setDesiredHdrHeadroom(0f)
        }
    }

    internal fun update(eligibility: UiHdrEligibility, identity: Any?) {
        if (failed) return
        val requestedHeadroom = controller.update(
            eligibility.copy(windowReady = eligibility.windowReady && popupCount == 0),
            identity, SystemClock.elapsedRealtime())
        headroom = uiHdrRenderHeadroom(canvasHdrSupported, requestedHeadroom, eligibility.headroom,
            bootstrap = eligibility.forced)
        failed = failed || controller.failed
    }

    fun reset() {
        ambientWindowSince = 0L
        stopVideoConversion()
        ambient.forEach { lease ->
            try { val _ = lease.update(null) } catch (e: Exception) { failed = true; Timber.w(e, "Ambient HDR cleanup failed") }
        }
        controller.reset()
        headroom = 1f
        failed = failed || controller.failed
    }

    internal fun fail(error: Exception) {
        Timber.w(error, "UI HDR disabled; restoring default UI color mode")
        stopVideoConversion()
        ambient.forEach { runBestEffort { it.update(null) } }
        controller.fail()
        headroom = 1f
        failed = true
    }

    internal fun attach(window: Window) {
        if (!windows.add(window)) return
        if (canvasHdrSupported && requestedWindowHeadroom > 1f) try {
            request(window, requestedWindowHeadroom)
        } catch (e: Exception) { fail(e) }
    }

    internal fun detach(window: Window) {
        if (window === mainWindow) return
        if (window.colorMode == ActivityInfo.COLOR_MODE_HDR && requestedWindowHeadroom > 1f) try {
            request(window, 1f)
        } catch (e: Exception) { fail(e) }
        windows.remove(window)
    }

    // Compose Popup exposes no public Window API. Keep the entire UI in SDR while it is open.
    internal fun openPopup() {
        // Only the first unknown popup suspends the host; nested menus must
        // not repeat ambient/renderer cleanup or reset the window again.
        if (popupCount++ == 0) reset()
    }
    internal fun closePopup() { popupCount = (popupCount - 1).coerceAtLeast(0) }
}

internal val LocalUiHdrState = staticCompositionLocalOf<UiHdrState?> { null }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberUiHdrState(
    activity: Activity,
    mode: String,
    sdrToHdrEnabled: Boolean = false,
    sdrToHdrPeakNits: Int = 0,
    sdrToHdrReferenceWhiteNits: Int = 0,
    canvasHdrSupported: Boolean = true,
    handheld: Boolean = com.ambient.tv.ui.mobile.LocalHandheldUi.current,
    observeBackgroundVideo: Boolean = true,
): UiHdrState {
    val state = remember(activity, canvasHdrSupported) { UiHdrState(activity.window, canvasHdrSupported) }
    if (observeBackgroundVideo) {
        com.ambient.tv.ui.player.ObservePlayerHdrEnvironment(activity, state.conversionExperiment)
    }
    // Not a restart key: the renderers apply a new SDR white live, without leaving HDR.
    val referenceWhite by androidx.compose.runtime.rememberUpdatedState(sdrToHdrReferenceWhiteNits)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, mode, sdrToHdrEnabled, sdrToHdrPeakNits, lifecycle, observeBackgroundVideo) {
        // Mode changes, recreation and background transitions always start from the SDR baseline.
        val modeKey = normalizedUiHdrMode(mode)
        state.configureMode(modeKey)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var displayObserver: HdrControlDisplayObserver? = null
            try {
                // SDR never enters the request loop. Force does, even with no HDR video playing.
                if (Build.VERSION.SDK_INT < 34 || modeKey == "sdr" || state.failed ||
                    (modeKey == "force" && Build.VERSION.SDK_INT < 35)) awaitCancellation()
                val force = modeKey == "force"
                val displayChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1,
                    onBufferOverflow = BufferOverflow.DROP_OLDEST)
                // Reuse the view-scoped display listener and its removal fence. The
                // host samples its own full renderer-specific eligibility, so no
                // settings projection or duplicate capability queries are needed.
                val observer = HdrControlDisplayObserver(activity.window.decorView, {},
                    readRatio = { null }, read = { com.ambient.tv.ui.settings.HdrControlDisplayFacts() })
                displayObserver = observer
                observer.onInvalidated = { displayChanges.tryEmit(Unit) }
                try {
                    observer.start()
                } catch (e: Exception) {
                    // Vendor listener setup must not escape the lifecycle or leave
                    // a partially registered observer behind.
                    observer.close()
                    state.fail(e)
                    awaitCancellation()
                }
                val invalidations = merge(displayChanges,
                    snapshotFlow { state.suspended to referenceWhite }.drop(1).map { Unit })
                fun conversionEnabled() = observeBackgroundVideo && sdrToHdrEnabled && !force &&
                    !com.ambient.tv.ui.player.performanceProfile(activity).gateSdrToHdr
                observeUiHdrWorkDemand(
                    if (observeBackgroundVideo) BackgroundPlaybackSession.snapshot
                    else flowOf(BackgroundPlaybackSession.Snapshot()),
                    snapshotFlow { state.ambientOwner ?: state.nativeOwner },
                    force,
                    onIdle = {
                        // End/error/audio-only/lease disposal revoke the old request immediately.
                        state.reset()
                        if (!state.failed) state.updateVideoConversion(null, null, conversionEnabled())
                    },
                    onSample = sample@{
                        if (state.failed) {
                            observer.close()
                            return@sample false
                        }
                        // Unknown popups already synchronously revoke requests. Wait
                        // for the close event instead of querying hidden renderers.
                        if (state.suspended) return@sample true
                        try {
                            val display = observer.currentDisplay()
                            if (force) {
                                // Force is independent of the current media or renderer.
                                state.update(uiHdrEligibility(activity.window, display, mode, null),
                                    listOf("force", display?.displayId, display?.mode?.modeId))
                            } else {
                                val ambientOwner = state.ambientOwner
                                val nativeOwner = state.nativeOwner
                                if (ambientOwner != null) {
                                    val facts = uiHdrEligibility(activity.window, display, mode, HdrStandard.HDR10)
                                    val request = if (display != null && !state.suspended) sdrToHdrRequest(
                                        facts, true, display.hdrCapabilities?.desiredMaxLuminance,
                                        display.displayId, display.mode.modeId,
                                    ) else null
                                    state.updateAmbient(facts, request,
                                        listOf(ambientOwner, display?.displayId, display?.mode?.modeId))
                                } else if (nativeOwner != null) {
                                    val transfer = nativeOwner.output()
                                    val source = when (transfer) {
                                        NativeUiHdrTransfer.PQ -> HdrStandard.HDR10
                                        NativeUiHdrTransfer.HLG -> HdrStandard.HLG
                                        else -> null
                                    }
                                    val facts = uiHdrEligibility(activity.window, display, mode, source,
                                        linearHdrOutput = transfer == NativeUiHdrTransfer.SCRGB)
                                    state.updateNative(facts, listOf(nativeOwner, display?.displayId,
                                        display?.mode?.modeId, transfer))
                                } else {
                                    val snapshot = if (observeBackgroundVideo) BackgroundPlaybackSession.snapshot.value else null
                                    // A queued collector can race a newer playback owner.
                                    if (snapshot == null || snapshot.hdrDiagnosticDemand() == null) {
                                        state.reset()
                                        if (!state.failed) state.updateVideoConversion(null, null, conversionEnabled())
                                        return@sample !state.failed
                                    }
                                    val handle = BackgroundPlaybackSession.activeHandle()
                                    val enabled = conversionEnabled()
                                    val conversionDisplay = if (enabled && !state.suspended)
                                        uiHdrEligibility(activity.window, display, mode, HdrStandard.HDR10) else null
                                    val request = if (conversionDisplay != null && display != null) sdrToHdrRequest(
                                        conversionDisplay, true, display.hdrCapabilities?.desiredMaxLuminance,
                                        display.displayId, display.mode.modeId,
                                        allowSurfaceProbe = handle?.sdrToHdrPath()?.kind == SdrToHdrPlayerKind.MPV_VULKAN,
                                        requestedPeakNits = sdrToHdrPeakNits,
                                        requestedReferenceWhiteNits = referenceWhite,
                                    ) else null
                                    state.updateVideoConversion(handle, request, enabled)
                                    val source = handle?.uiHdrStandard()
                                    val facts = uiHdrEligibility(activity.window, display, mode, source)
                                    state.update(facts, listOf(snapshot.generation, display?.displayId, display?.mode?.modeId, source))
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            state.fail(e)
                        }
                        if (state.failed) {
                            observer.close()
                            state.reset()
                        }
                        !state.failed
                    },
                    invalidations = invalidations,
                )
            } finally {
                displayObserver?.close()
                state.reset()
            }
        }
    }
    DisposableEffect(state) { onDispose { state.reset() } }
    return state
}

internal fun uiHdrEligibility(
    window: Window, display: Display?, mode: String, source: HdrStandard?, linearHdrOutput: Boolean = false,
): UiHdrEligibility {
    val sdk = Build.VERSION.SDK_INT
    val normalized = normalizedUiHdrMode(mode)
    val automatic = normalized == "auto"
    val forced = normalized == "force"
    fun denied() = UiHdrEligibility(sdk, automatic, false, false, false, false, null, forced)
    if (Build.VERSION.SDK_INT < 34) return denied()
    val ready = (automatic || forced) && display?.isValid == true &&
        window.decorView.isAttachedToWindow && window.decorView.isHardwareAccelerated
    if (!ready) return denied()
    checkNotNull(display)
    val types = HdrSupport.enabledHdrTypes(display)
    val sourceType = when (source) {
        HdrStandard.HDR10 -> Display.HdrCapabilities.HDR_TYPE_HDR10
        HdrStandard.HLG -> Display.HdrCapabilities.HDR_TYPE_HLG
        HdrStandard.HDR10_PLUS -> Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS
        HdrStandard.DOLBY_VISION -> Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
        null -> null
    }
    return UiHdrEligibility(sdk, automatic, true, display.isHdr && types.isNotEmpty(), display.isWideColorGamut,
        (sourceType != null && sourceType in types) || (linearHdrOutput &&
            (Display.HdrCapabilities.HDR_TYPE_HDR10 in types || Display.HdrCapabilities.HDR_TYPE_HLG in types)),
        if (display.isHdrSdrRatioAvailable) display.hdrSdrRatio else null,
        forced)
}

@Composable
fun MatchUiHdrDialogWindow() {
    val state = LocalUiHdrState.current
    val view = LocalView.current
    DisposableEffect(state, view) {
        val window = view.findUiRenderWindow()
        if (window != null) state?.attach(window)
        else state?.openPopup()
        onDispose {
            if (window != null) state?.detach(window) else state?.closePopup()
        }
    }
}

@Composable
fun SuspendUiHdrForPopup() {
    val state = LocalUiHdrState.current
    DisposableEffect(state) {
        state?.openPopup()
        onDispose { state?.closePopup() }
    }
}

/**
 * Scale an sRGB design color into linear extended-sRGB. Near-white reaches the headroom cap.
 * Dark colors keep the same gain, so a dim focus frame does not flash up to the cap.
 * The cap bounds newly generated highlights, not pre-existing extended/HDR colors.
 */
fun uiHdrHighlight(color: Color, headroom: Float): Color {
    if (color == Color.Unspecified || !headroom.isFinite() || headroom <= 1f) return color
    val linear = color.convert(ColorSpaces.LinearExtendedSrgb)
    val peak = maxOf(linear.red, linear.green, linear.blue)
    if (peak <= 0f || peak > 1f) return color
    val cap = minOf(headroom, UI_HDR_HEADROOM_CAP)
    val scale = minOf(cap / peak, cap)
    return Color(
        (linear.red * scale).coerceAtMost(cap),
        (linear.green * scale).coerceAtMost(cap),
        (linear.blue * scale).coerceAtMost(cap),
        color.alpha,
        ColorSpaces.LinearExtendedSrgb,
    )
}

/** Last filter per gain: ColorMatrix compares by array identity, so a fresh filter per call
 * made every image painter look changed on each recomposition. */
private class CachedHdrFilter(val gain: Float, val filter: androidx.compose.ui.graphics.ColorFilter)
@Volatile private var cachedHdrFilter: CachedHdrFilter? = null

/** Same headroom gain for poster bitmaps. SDR (headroom ≤ 1) stays bit-exact, with no filter.
 * Equal headroom returns the same instance. */
fun uiHdrBitmapColorFilter(headroom: Float): androidx.compose.ui.graphics.ColorFilter? {
    if (Build.VERSION.SDK_INT < 36 || !headroom.isFinite() || headroom <= 1f) return null
    val gain = minOf(headroom, UI_HDR_HEADROOM_CAP)
    cachedHdrFilter?.takeIf { it.gain == gain }?.let { return it.filter }
    return newHdrFilter(gain)?.also { cachedHdrFilter = CachedHdrFilter(gain, it) }
}

/**
 * API 36 can apply the color-managed gain directly in the image Paint, without
 * an offscreen RenderEffect layer per poster. Operate on straight linear RGB,
 * preserve alpha and already-extended pixels, then return premultiplied color.
 * See https://developer.android.com/reference/android/graphics/RuntimeColorFilter
 */
internal const val UI_HDR_ARTWORK_FILTER_AGSL = """
    uniform float headroom;
    half4 main(half4 c) {
        if (c.a <= 0.0) return c;
        float3 rgb = toLinearSrgb(float3(c.rgb) / float(c.a));
        float peak = max(rgb.r, max(rgb.g, rgb.b));
        if (peak <= 0.0 || peak > 1.0) return c;
        return half4(fromLinearSrgb(rgb * headroom) * c.a, c.a);
    }
"""

@Volatile private var runtimeArtworkFilterFailed = false

@androidx.annotation.RequiresApi(36)
private fun linearHdrArtworkFilter(gain: Float): androidx.compose.ui.graphics.ColorFilter =
    android.graphics.RuntimeColorFilter(UI_HDR_ARTWORK_FILTER_AGSL).apply {
        setFloatUniform("headroom", gain)
    }.asComposeColorFilter()

private fun newHdrFilter(gain: Float): androidx.compose.ui.graphics.ColorFilter? {
    if (Build.VERSION.SDK_INT < 36 || runtimeArtworkFilterFailed) return null
    return try {
        linearHdrArtworkFilter(gain)
    } catch (error: Exception) {
        runtimeArtworkFilterFailed = true
        Timber.w(error, "Linear artwork color filter unavailable; using direct shader")
        null
    } catch (error: LinkageError) {
        runtimeArtworkFilterFailed = true
        Timber.w(error, "Linear artwork color filter unavailable; using direct shader")
        null
    }
}
