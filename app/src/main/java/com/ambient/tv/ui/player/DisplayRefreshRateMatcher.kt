package com.ambient.tv.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Display
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.hardware.display.DisplayManager
import com.ambient.tv.data.local.AppPreferences
import timber.log.Timber
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.math.abs

/** Walks [ContextWrapper] chains; Compose's LocalContext is often not the Activity itself. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

data class SupportedDisplayMode(
    val key: String,
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
    /** Null on Android versions without per-mode HDR reporting. Empty means unsupported. */
    val hdrTypes: Set<Int>? = null,
) {
    val label: String get() = String.format(Locale.ROOT, "%d × %d · %.3f Hz", width, height, refreshRate)
}

/** Android window-mode requests implementing Kodi-style resolution/rate matching. */
object DisplayRefreshRateMatcher {
    private const val MAX_CADENCE_DIFF_HZ = 0.6f
    /** Highest 2× rate without the explicit high-rate opt-in (30→60 yes, 50→100 / 60→120 no). */
    private const val MAX_DEFAULT_DOUBLE_HZ = 61f
    /** 23.976 vs 23.976023…: rounding of the reported rate, not a real cadence mismatch. */
    internal const val EXACT_CADENCE_DIFF_HZ = 0.01f

    fun supportedModes(context: Context): List<SupportedDisplayMode> = runCatching {
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return emptyList()
        val display = context.findActivity()?.let(::getDisplayCompat)
            ?: manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return emptyList()
        display.supportedModes.map(::choice).distinctBy { it.key }
            .sortedWith(compareBy<SupportedDisplayMode>({ it.width * it.height }, { it.refreshRate }))
    }.getOrDefault(emptyList())

    fun currentModeId(activity: Activity?): Int? = activity?.let(::getDisplayCompat)?.mode?.modeId

    fun currentModeKey(activity: Activity?): String? = activity?.let(::getDisplayCompat)?.mode?.let(::modeKey)

    fun currentMode(activity: Activity?): SupportedDisplayMode? = activity?.let(::getDisplayCompat)?.mode?.let(::choice)

    fun modeKey(mode: Display.Mode): String = modeKey(mode.physicalWidth, mode.physicalHeight, mode.refreshRate)

    fun modeKey(width: Int, height: Int, refreshRate: Float): String =
        String.format(Locale.ROOT, "%dx%d@%.3f", width, height, refreshRate)

    fun parseVideoDimensions(value: String?): Pair<Int, Int>? {
        val match = Regex("(\\d{2,5})\\s*[x×]\\s*(\\d{2,5})").find(value.orEmpty()) ?: return null
        val width = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val height = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return width to height
    }

    fun setPreferredMode(activity: Activity?, key: String, allowedModes: Set<String> = emptySet()) {
        requestMode(activity, preferredMode(activity, key, allowedModes))
    }

    fun preferredMode(activity: Activity?, key: String, allowedModes: Set<String> = emptySet()): SupportedDisplayMode? {
        val target = findMode(activity, key) ?: return null
        if (allowedModes.isNotEmpty() && target.key !in allowedModes) return null
        return target
    }

    /** Requests [mode]; [transitionExtraMs] widens the HDMI-unplug suppression for a configured pause. */
    fun requestDisplayMode(activity: Activity?, mode: SupportedDisplayMode?, transitionExtraMs: Long = 0L) =
        requestMode(activity, mode, transitionExtraMs)

    /** Selects one of the two automatic policies, or preserves the legacy fixed/system policy. */
    fun matchContentFrameRate(
        activity: Activity?,
        contentFrameRate: Float,
        contentWidth: Int? = null,
        contentHeight: Int? = null,
        preferredModeKey: String = "system",
        fallbackModeKey: String? = null,
        allowedModes: Set<String> = emptySet(),
        allowDoubleRate: Boolean = true,
        allowThreeTwoPulldown: Boolean = true,
        preserveRefreshRate: Boolean = false,
        preserveOutputResolution: Boolean = false,
    ): SupportedDisplayMode? = contentFrameRateMode(
        activity, contentFrameRate, contentWidth, contentHeight, preferredModeKey, fallbackModeKey,
        allowedModes, allowDoubleRate, allowThreeTwoPulldown, preserveRefreshRate, preserveOutputResolution,
    ).also { requestMode(activity, it) }

    /** The mode [matchContentFrameRate] would request, without touching the window. */
    fun contentFrameRateMode(
        activity: Activity?,
        contentFrameRate: Float,
        contentWidth: Int? = null,
        contentHeight: Int? = null,
        preferredModeKey: String = "system",
        fallbackModeKey: String? = null,
        allowedModes: Set<String> = emptySet(),
        allowDoubleRate: Boolean = true,
        allowThreeTwoPulldown: Boolean = true,
        preserveRefreshRate: Boolean = false,
        preserveOutputResolution: Boolean = false,
        requiredHdrType: Int? = playbackHdrType(),
        /** Highest refresh rate the renderer wants (smoothing "Max. 60 fps"); null: none. */
        maxRefreshRate: Float? = null,
        /** The renderer interpolates and wants the cheapest clean multiple of the source (SVP "to the source"). */
        interpolationCadence: Boolean = false,
    ): SupportedDisplayMode? {
        if (activity == null) return null
        val display = getDisplayCompat(activity) ?: return null
        val all = hdrCompatibleDisplayModes(display.supportedModes.map(::choice), requiredHdrType).distinctBy { it.key }
        if (all.isEmpty()) {
            Timber.w("DisplayAuto no compatible mode for HDR type=%s; retaining current mode", requiredHdrType)
            return null
        }
        val permitted = all.filter { allowedModes.isEmpty() || it.key in allowedModes }
        val chosen = selectContentMode(
            all, choice(display.mode), contentFrameRate, contentWidth, contentHeight,
            preferredModeKey, fallbackModeKey, allowedModes, allowDoubleRate, allowThreeTwoPulldown,
            preserveRefreshRate, preserveOutputResolution,
        )
        val selected = capRefreshRate(permitted,
            if (interpolationCadence) interpolationCadenceMode(permitted, chosen, contentFrameRate, display.mode.refreshRate) else chosen,
            maxRefreshRate)
        Timber.i("DisplayAuto policy=%s source=%sx%s@%s selected=%s allowed=%d interpolate=%s rendererScale=%s",
            preferredModeKey, contentWidth, contentHeight, contentFrameRate, selected?.label ?: "unavailable",
            allowedModes.size, preserveRefreshRate, preserveOutputResolution)
        Timber.d("DisplayAuto available=%s", all.joinToString { it.key })
        return selected
    }

    /** Complete policy selection, independent of Android window calls and physical mode order. */
    internal fun selectContentMode(
        all: List<SupportedDisplayMode>, current: SupportedDisplayMode,
        contentFrameRate: Float, contentWidth: Int? = null, contentHeight: Int? = null,
        preferredModeKey: String = "system", fallbackModeKey: String? = null,
        allowedModes: Set<String> = emptySet(), allowDoubleRate: Boolean = true,
        allowThreeTwoPulldown: Boolean = true, preserveRefreshRate: Boolean = false,
        preserveOutputResolution: Boolean = false,
    ): SupportedDisplayMode? {
        val modes = all.filter { allowedModes.isEmpty() || it.key in allowedModes }
        if (modes.isEmpty()) return null
        val base = all.firstOrNull { it.key == preferredModeKey }
            ?: all.firstOrNull { it.key == fallbackModeKey }
            ?: all.firstOrNull { it.modeId == current.modeId }
            ?: all.firstOrNull { it.key == current.key } ?: modes.first()
        val cadenceTarget = contentFrameRate.takeIf { it > 0f && it.isFinite() }
        return when (preferredModeKey) {
            AppPreferences.DISPLAY_MODE_AUTO_CONTENT -> selectContentResolutionMode(
                modes, contentWidth, contentHeight, cadenceTarget, base,
                allowDoubleRate, allowThreeTwoPulldown, preserveRefreshRate,
            )
            AppPreferences.DISPLAY_MODE_AUTO_DISPLAY -> selectFullDisplayMode(
                modes, cadenceTarget, base, allowDoubleRate, allowThreeTwoPulldown, preserveRefreshRate,
            )
            else -> when {
                preserveOutputResolution -> selectRendererMode(modes, base, cadenceTarget, allowDoubleRate, allowThreeTwoPulldown, preserveRefreshRate)
                preserveRefreshRate -> selectInterpolationMode(modes, contentWidth, contentHeight, base, allowedModes.isNotEmpty())
                // A chosen mode pins its resolution. A whitelist still limits rates, but must not
                // jump back to the video size and ignore 30→60 / 3:2 modes at that resolution.
                // System keeps the whitelist's exact content-size match.
                allowedModes.isNotEmpty() && all.none { it.key == preferredModeKey } ->
                    selectWhitelistedMode(modes, contentWidth, contentHeight, cadenceTarget, base, allowDoubleRate, allowThreeTwoPulldown)
                cadenceTarget == null -> base
                else -> selectCadenceMode(modes.filter { it.width == base.width && it.height == base.height }, cadenceTarget, allowDoubleRate, allowThreeTwoPulldown) ?: base
            }
        }
    }

    /**
     * Applies a renderer's refresh-rate limit: above [cap], the fastest permitted mode at the same
     * resolution that stays within it (120 Hz → 60 Hz). Without such a mode, or no cap, unchanged.
     */
    internal fun capRefreshRate(modes: List<SupportedDisplayMode>, selected: SupportedDisplayMode?, cap: Float?): SupportedDisplayMode? {
        if (selected == null || cap == null || selected.refreshRate <= cap + 0.5f) return selected
        return modes.filter { it.width == selected.width && it.height == selected.height && it.refreshRate <= cap + 0.5f }
            .maxByOrNull { it.refreshRate } ?: selected
    }

    /**
     * SVP "to the source": among the modes at [selected]'s resolution, the refresh rate that leaves
     * the fewest pictures to synthesize per second while every output lands on a clean cadence —
     * an integer multiple k ≥ 2 of the source (r − fps synthesized per second: 25 → 50 Hz, 23.976 →
     * 47.952 Hz) or 2.5× (80 %: 23.976 → 59.94 Hz instead of 60.00 Hz, where every picture drifts).
     * Never above the current rate or 60 Hz, whichever is higher, so the load never rises. Without
     * such a mode, [selected] unchanged.
     */
    internal fun interpolationCadenceMode(
        modes: List<SupportedDisplayMode>, selected: SupportedDisplayMode?, fps: Float, currentRefresh: Float,
    ): SupportedDisplayMode? {
        if (selected == null || !(fps > 0f) || !fps.isFinite()) return selected
        val limit = maxOf(currentRefresh, 60f) + 0.5f
        fun cost(rate: Float): Float? {
            val ratio = rate / fps
            val whole = kotlin.math.round(ratio)
            return when {
                // 0.05 %: 23.976 fps on 48.000 or 60.000 Hz would drift through every phase.
                whole >= 2f && kotlin.math.abs(ratio - whole) <= whole * 0.0005f -> rate - fps
                kotlin.math.abs(ratio - 2.5f) <= 2.5f * 0.0005f -> rate * 0.8f
                else -> null
            }
        }
        return modes.filter { it.width == selected.width && it.height == selected.height && it.refreshRate <= limit }
            .mapNotNull { mode -> cost(mode.refreshRate)?.let { mode to it } }
            .minWithOrNull(compareBy<Pair<SupportedDisplayMode, Float>>({ it.second }, { it.first.refreshRate }))
            ?.first ?: selected
    }

    /** Match the source geometry where supported, including letterboxed sources such as 1920×800. */
    internal fun selectContentResolutionMode(
        modes: List<SupportedDisplayMode>, width: Int?, height: Int?, fps: Float?,
        base: SupportedDisplayMode?, double: Boolean, threeTwo: Boolean, preserveRefreshRate: Boolean,
    ): SupportedDisplayMode? {
        base ?: return null
        val contentWidth = width?.takeIf { it > 0 }
            ?: return selectRendererMode(modes, base, fps, double, threeTwo, preserveRefreshRate)
        val contentHeight = height?.takeIf { it > 0 }
            ?: return selectRendererMode(modes, base, fps, double, threeTwo, preserveRefreshRate)
        val exact = modes.filter { it.width == contentWidth && it.height == contentHeight }
        val fitting = modes.filter { it.width >= contentWidth && it.height >= contentHeight }
        val resolution = exact.firstOrNull()
            ?: fitting.minWithOrNull(compareBy<SupportedDisplayMode>({ it.width.toLong() * it.height }, { it.width }))
            ?: modes.maxByOrNull { it.width.toLong() * it.height }
            ?: return base
        val atResolution = modes.filter { it.width == resolution.width && it.height == resolution.height }
        if (preserveRefreshRate) {
            return atResolution.minByOrNull { abs(it.refreshRate - base.refreshRate) }
                ?.takeIf { abs(it.refreshRate - base.refreshRate) <= MAX_CADENCE_DIFF_HZ } ?: base
        }
        // A known source rate must honor the cadence switches. Falling back to the
        // nearest desktop rate could otherwise select disabled doubling or pulldown.
        if (fps != null) return selectCadenceMode(atResolution, fps, double, threeTwo)
        return atResolution.minByOrNull { abs(it.refreshRate - base.refreshRate) } ?: base
    }

    /** Keep the highest permitted physical output resolution so renderer upscalers can work. */
    internal fun selectFullDisplayMode(
        modes: List<SupportedDisplayMode>, fps: Float?, base: SupportedDisplayMode?,
        double: Boolean, threeTwo: Boolean, preserveRefreshRate: Boolean,
    ): SupportedDisplayMode? {
        base ?: return null
        val maximum = modes.maxByOrNull { it.width.toLong() * it.height } ?: return base
        val atResolution = modes.filter { it.width == maximum.width && it.height == maximum.height }
        if (preserveRefreshRate) return atResolution.minByOrNull { abs(it.refreshRate - base.refreshRate) } ?: base
        // A known source rate must honor the cadence switches. Falling back to the
        // nearest desktop rate could otherwise select disabled doubling or pulldown.
        if (fps != null) return selectCadenceMode(atResolution, fps, double, threeTwo)
        return atResolution.minByOrNull { abs(it.refreshRate - base.refreshRate) } ?: base
    }

    internal fun selectRendererMode(
        modes: List<SupportedDisplayMode>, base: SupportedDisplayMode?, fps: Float?,
        double: Boolean, threeTwo: Boolean, preserveRefreshRate: Boolean,
    ): SupportedDisplayMode? {
        base ?: return null
        if (preserveRefreshRate || fps == null) return base
        // Renderer scaling owns the final output: a content-resolution whitelist entry must
        // not move scaling back to the TV. Still honor the whitelist for cadence changes.
        return selectCadenceMode(modes.filter { it.width == base.width && it.height == base.height }, fps, double, threeTwo) ?: base
    }

    internal fun selectWhitelistedMode(
        allowedModes: List<SupportedDisplayMode>,
        contentWidth: Int?,
        contentHeight: Int?,
        contentFrameRate: Float?,
        fallbackMode: SupportedDisplayMode?,
        allowDoubleRate: Boolean,
        allowThreeTwoPulldown: Boolean,
    ): SupportedDisplayMode? {
        if ((contentWidth ?: 0) <= 0 || (contentHeight ?: 0) <= 0 || contentFrameRate == null) {
            return fallbackMode
        }
        val exactContentModes = allowedModes.filter { it.width == contentWidth && it.height == contentHeight }
        return selectCadenceMode(exactContentModes, contentFrameRate, allowDoubleRate, allowThreeTwoPulldown) ?: fallbackMode
    }

    /**
     * 2× rates of 100/120 Hz (50/60 fps sources) only when the user asked for them
     * ([AppPreferences.allowHighRefreshDoubling]). They double GPU presentation and composition
     * work at 4K and dropped frames on TVs that run 24/50/60 fine. Set per playback.
     */
    @Volatile
    var highRateDoubling: Boolean = false

    /** 2× before the native rate (30→60 even with a 30 Hz mode); [AppPreferences.preferDoubleRefreshRate]. */
    @Volatile
    var preferDoubleRate: Boolean = false

    internal fun selectCadenceMode(
        modes: List<SupportedDisplayMode>, fps: Float, double: Boolean, threeTwo: Boolean,
        highDouble: Boolean = highRateDoubling, preferDouble: Boolean = preferDoubleRate,
    ): SupportedDisplayMode? {
        if (!fps.isFinite() || fps <= 0f) return null
        // The video's native rate comes first (24→24, 25→25, 50→50): no judder, least GPU work.
        // Enabled double (24→48, 25→50, 30→60) and 3:2 (24→60) only apply when no native mode
        // exists. 2× above 60 Hz (50→100, 60→120) needs the explicit opt-in [highDouble].
        val doubleAllowed = double && (highDouble || fps * 2f <= MAX_DEFAULT_DOUBLE_HZ)
        // "Doppelte Bildrate bevorzugen" tries 2× first, at whatever resolution the policy chose.
        val multiples = (if (doubleAllowed && preferDouble) listOf(2f, 1f) else listOf(1f) + (if (doubleAllowed) listOf(2f) else emptyList())) +
            (if (threeTwo && fps in 23f..24.5f) listOf(2.5f) else emptyList())
        // Within a multiple the exact rate wins (minimum deviation). A near rate (24.000 Hz for
        // 23.976 fps) repeats or drops a frame periodically: logged, and smoothed by
        // "An Display synchronisieren" (mpv display-resample) where that is enabled.
        for (multiple in multiples) {
            val mode = modes.filter { abs(it.refreshRate - fps * multiple) <= MAX_CADENCE_DIFF_HZ }
                .minWithOrNull(compareBy<SupportedDisplayMode>({ abs(it.refreshRate - fps * multiple) }, { it.modeId }))
                ?: continue
            cadenceDeviationHz(mode.refreshRate, fps, multiple)?.let { deviation ->
                Timber.w("DisplayAuto cadence deviation fps=%.3f multiple=%.1f mode=%.3fHz diff=%.3fHz (one frame repeated/dropped every %.0f s)",
                    fps, multiple, mode.refreshRate, deviation, 1f / deviation)
            }
            return mode
        }
        return null
    }

    /** Deviation of [refreshRate] from [fps]×[multiple] when it is not an exact cadence match, else null. */
    internal fun cadenceDeviationHz(refreshRate: Float, fps: Float, multiple: Float): Float? =
        abs(refreshRate - fps * multiple).takeIf { it > EXACT_CADENCE_DIFF_HZ }

    internal fun selectInterpolationMode(modes: List<SupportedDisplayMode>, width: Int?, height: Int?, base: SupportedDisplayMode?, whitelisted: Boolean): SupportedDisplayMode? {
        base ?: return null
        if (!whitelisted) return base
        // SVP needs the display's target rate. Resolution matching must not collapse it to source FPS.
        return modes.filter { it.width == width && it.height == height && abs(it.refreshRate - base.refreshRate) <= MAX_CADENCE_DIFF_HZ }
            .minByOrNull { abs(it.refreshRate - base.refreshRate) } ?: base
    }

    fun restoreMode(activity: Activity?, modeId: Int?) {
        val window = activity?.window ?: return
        val params = window.attributes
        if (params.preferredDisplayModeId == (modeId ?: 0)) return
        PlaybackOutputTransition.begin(activity)
        params.preferredDisplayModeId = modeId ?: 0
        window.attributes = params
    }

    private fun findMode(activity: Activity?, key: String): SupportedDisplayMode? {
        if (key == "system") return null
        val display = activity?.let(::getDisplayCompat) ?: return null
        return display.supportedModes.map(::choice).firstOrNull { it.key == key }
    }

    private fun requestMode(activity: Activity?, mode: SupportedDisplayMode?, transitionExtraMs: Long = 0L) {
        val window = activity?.window ?: return
        mode ?: return
        val params = window.attributes
        if (params.preferredDisplayModeId == mode.modeId && currentModeKey(activity) == mode.key) return
        PlaybackOutputTransition.begin(activity, transitionExtraMs)
        params.preferredDisplayModeId = mode.modeId
        // Keep the renderer clock, audio and play intent running while HDMI renegotiates.
        // VideoSurfaceLayout updates the surface after DisplayManager reports the new mode.
        window.attributes = params
        Timber.i("Requested display mode ${mode.label} (id=${mode.modeId})")
    }

    private fun choice(mode: Display.Mode) = SupportedDisplayMode(
        key = modeKey(mode), modeId = mode.modeId,
        width = mode.physicalWidth, height = mode.physicalHeight, refreshRate = mode.refreshRate,
        hdrTypes = if (Build.VERSION.SDK_INT >= 34) runCatching { mode.supportedHdrTypes.toSet() }.getOrNull() else null,
    )

    private fun getDisplayCompat(activity: Activity): Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.display
    } else {
        @Suppress("DEPRECATION")
        activity.windowManager?.defaultDisplay
    }
}

internal data class DisplayContentFormat(val fps: Float, val width: Int?, val height: Int?) {
    val hasRate get() = fps.isFinite() && fps > 0f
    val hasSize get() = (width ?: 0) > 0 && (height ?: 0) > 0
}

/** Decoder callbacks can report size and cadence separately; an unknown field is not a reset. */
internal fun mergeDisplayContentFormat(previous: DisplayContentFormat?, fps: Float, width: Int?, height: Int?): DisplayContentFormat {
    val newWidth = width?.takeIf { it > 0 }
    val newHeight = height?.takeIf { it > 0 }
    val hasNewSize = newWidth != null && newHeight != null
    return DisplayContentFormat(
        fps = fps.takeIf { it.isFinite() && it > 0f } ?: previous?.fps ?: 0f,
        width = if (hasNewSize) newWidth else previous?.width,
        height = if (hasNewSize) newHeight else previous?.height,
    )
}

internal fun displayFormatNeedsSize(preferred: String, whitelisted: Boolean): Boolean =
    preferred == AppPreferences.DISPLAY_MODE_AUTO_CONTENT || whitelisted && preferred != AppPreferences.DISPLAY_MODE_AUTO_DISPLAY

/** An adaptive stream must not remain at 30 Hz after upgrading from 30 to 60 fps. */
internal fun displayRateUpgradeNeeded(policy: String, preferred: String, displayHz: Float?, contentFps: Float?): Boolean =
    policy in setOf("start", "start_stop") && preferred in setOf("system", AppPreferences.DISPLAY_MODE_AUTO_CONTENT, AppPreferences.DISPLAY_MODE_AUTO_DISPLAY) &&
        displayHz != null && displayHz.isFinite() && displayHz > 0f &&
        contentFps != null && contentFps.isFinite() && contentFps > displayHz + 1f

/**
 * Between two items the running mode stays when it already shows the next item without judder:
 * same output resolution and a refresh of 1× or (allowed) 2× the frame rate, e.g. 25 fps on the
 * 50 Hz the previous 50 fps (or doubled 25 fps) item used. Avoids an HDMI resync for a mode
 * that would only differ in being the native instead of the doubled rate.
 */
internal fun handoffKeepsCurrentMode(
    current: SupportedDisplayMode,
    selected: SupportedDisplayMode,
    fps: Float,
    allowDoubleRate: Boolean,
    highRateDoubling: Boolean,
): Boolean {
    if (current.key == selected.key) return true
    if (current.width != selected.width || current.height != selected.height) return false
    if (!fps.isFinite() || fps <= 0f || !current.refreshRate.isFinite()) return false
    val multiple = kotlin.math.round(current.refreshRate / fps).toInt()
    if (multiple !in 1..2) return false
    if (multiple == 2 && (!allowDoubleRate || current.refreshRate > 61f && !highRateDoubling)) return false
    return abs(current.refreshRate - fps * multiple) <= DisplayRefreshRateMatcher.EXACT_CADENCE_DIFF_HZ * multiple * 2
}

/** Start-only matching is complete only when the physical display accepted a full format. */
internal fun displayStartRequestConfirmed(format: DisplayContentFormat, needsSize: Boolean,
    selected: SupportedDisplayMode?, actualKey: String?): Boolean =
    format.hasRate && (!needsSize || format.hasSize) && selected != null && actualKey == selected.key

/** Keep playback and settings in sync when HDMI publishes a different set of modes. */
@Composable
internal fun rememberAvailableDisplayModes(context: Context? = androidx.compose.ui.platform.LocalContext.current): List<SupportedDisplayMode> {
    var modes by remember(context) { mutableStateOf(context?.let(DisplayRefreshRateMatcher::supportedModes).orEmpty()) }
    DisposableEffect(context) {
        val manager = context?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        fun refresh() { modes = context?.let(DisplayRefreshRateMatcher::supportedModes).orEmpty() }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = refresh()
            override fun onDisplayRemoved(displayId: Int) = refresh()
            override fun onDisplayChanged(displayId: Int) = refresh()
        }
        manager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        refresh()
        onDispose { manager?.unregisterDisplayListener(listener) }
    }
    return modes
}

/** Desktop mode a leaving player would restore, held while the next item of a hand-off loads. */
internal data class DisplayModeClaim(val modeId: Int?, val modeKey: String?)

/** One player's desktop mode; a hand-off can replace it with the mode an earlier player kept. */
internal class DisplayModeOrigin(var claim: DisplayModeClaim, var inherited: Boolean = false)

/**
 * Between two items (next episode, autoplay, playlist, channel change) the player leaves and the
 * next one mounts. Restoring the desktop mode in between switched HDMI twice, even when the next
 * item wanted the same mode. The leaving player defers its restore here instead: the next player
 * takes over the desktop mode and requests its own (no switch when equal, else one direct
 * switch). Works in either order (next player first or later). Without a next player the
 * restore runs once the hand-off has ended, or after [MAX_WAIT_MS].
 */
internal object DisplayModeHandoff {
    private const val SETTLE_MS = 1_500L
    private const val MAX_WAIT_MS = 30_000L
    private val scope = kotlinx.coroutines.MainScope()
    private val active = mutableListOf<DisplayModeOrigin>()
    private var pending: Job? = null
    private var deferred: DisplayModeClaim? = null

    /** A player's starting desktop mode: one a hand-off kept, else the current mode. */
    fun origin(activity: Activity?): DisplayModeOrigin = take()?.let { DisplayModeOrigin(it, inherited = true) }
        ?: DisplayModeOrigin(DisplayModeClaim(DisplayRefreshRateMatcher.currentModeId(activity), DisplayRefreshRateMatcher.currentModeKey(activity)))

    fun register(origin: DisplayModeOrigin) {
        active += origin
        // Mounted in the same frame the previous player left: its deferred mode is this one's too.
        take()?.let { origin.claim = it; origin.inherited = true }
    }

    fun unregister(origin: DisplayModeOrigin) {
        active.remove(origin)
    }

    fun defer(activity: Activity, claim: DisplayModeClaim) {
        // The next player is already there: hand the desktop mode over directly.
        active.lastOrNull()?.let { next ->
            next.claim = claim
            next.inherited = true
            Timber.i("DisplayHandoff next player keeps the current mode")
            return
        }
        pending?.cancel()
        deferred = claim
        val window = java.lang.ref.WeakReference(activity)
        pending = scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(MAX_WAIT_MS) {
                BackgroundPlaybackSession.snapshot.first { !it.replacingSource }
                delay(SETTLE_MS)
            }
            if (deferred !== claim) return@launch
            deferred = null
            Timber.i("DisplayHandoff no next player; restoring desktop mode")
            DisplayRefreshRateMatcher.restoreMode(window.get(), claim.modeId)
        }
    }

    private fun take(): DisplayModeClaim? {
        val taken = deferred ?: return null
        deferred = null
        pending?.cancel()
        pending = null
        Timber.i("DisplayHandoff next player keeps the current mode")
        return taken
    }
}

/** Captures the desktop mode once; fixed output selection is independent of cadence matching. */
@Composable
fun rememberDisplayModeRequest(
    activity: Activity?,
    playbackKey: String,
    adjustmentKey: String,
    preferredModeKey: String,
    whitelist: Set<String>,
    allowDoubleRate: Boolean = true,
    allowThreeTwoPulldown: Boolean = true,
    metadataRoute: String? = LocalPlaybackMetadata.current?.route,
    switchPauseMs: Int = 0,
): (Float, Int?, Int?) -> Unit {
    val hdrSnapshot by BackgroundPlaybackSession.snapshot.collectAsState()
    val requiredHdrType = if (hdrSnapshot.active) playbackHdrType() else null
    val interpolation = BackgroundPlaybackSession.activeHandle()?.usesFrameInterpolation == true
    // mpv smoothing's "twice the source rate" target: the display is matched to 2× the content rate.
    val rateMultiplier = BackgroundPlaybackSession.activeHandle()?.displayRateMultiplier?.takeIf { it in 1f..4f } ?: 1f
    // Smoothing "Max. 60 fps": a faster display (120 Hz) is held at 60 Hz.
    val rateCap = BackgroundPlaybackSession.activeHandle()?.displayRateCap?.takeIf { it in 24f..240f }
    // SVP target "to the source": a clean multiple of the source rate with the least synthesis.
    val interpolationCadence = BackgroundPlaybackSession.activeHandle()?.interpolationFollowsSource == true
    activity?.let {
        val prefs = videoImagePreferences(it)
        DisplayRefreshRateMatcher.highRateDoubling = prefs.allowHighRefreshDoubling
        DisplayRefreshRateMatcher.preferDoubleRate = prefs.preferDoubleRefreshRate
    }
    val rendererScaling = BackgroundPlaybackSession.activeHandle()?.usesRendererScaling == true
    // Panel locks are keyed by PlaybackMetadata.route so they stay aligned with the OSD selector.
    val sessionFixedModeKey = metadataRoute?.let(PlaybackDisplayModeRevision::sessionFixedFor)
        .also { PlaybackDisplayModeRevision.tick }
    val availableModes = rememberAvailableDisplayModes(activity)
    var content by remember(activity, playbackKey) { mutableStateOf<DisplayContentFormat?>(null) }
    var switchedAtStart by remember(activity, playbackKey, adjustmentKey, preferredModeKey, whitelist, allowDoubleRate, allowThreeTwoPulldown, interpolation, rateMultiplier, rateCap, interpolationCadence, rendererScaling, availableModes, requiredHdrType) { mutableStateOf(false) }
    val latestPolicy by rememberUpdatedState(adjustmentKey)
    val latestPreferred by rememberUpdatedState(preferredModeKey)
    // The next item of a running hand-off takes over the desktop mode the previous player kept.
    val origin = remember(activity) { DisplayModeHandoff.origin(activity) }
    // Follow-up item: handed over from the previous player, or a new item in the same player.
    val firstPlaybackKey = remember(activity) { playbackKey }
    val followUpItem = origin.inherited || playbackKey != firstPlaybackKey
    val latestPlaybackKey by rememberUpdatedState(playbackKey)
    val latestSwitchPauseMs by rememberUpdatedState(switchPauseMs)
    val holdScope = rememberCoroutineScope()
    val holdJob = remember(activity, playbackKey) { arrayOfNulls<Job>(1) }
    // Pause, request, confirm and delay outlive format-driven effect restarts, not the title.
    fun switchWithPause(target: SupportedDisplayMode?): Job? {
        if (target == null) {
            DisplayPlaybackStartup.releaseIfWaiting(BackgroundPlaybackSession.activeHandle())
            return null
        }
        val delayMs = AppPreferences.normalizeDisplaySwitchPauseMs(latestSwitchPauseMs)
        val handle = BackgroundPlaybackSession.activeHandle()
        val metadata = BackgroundPlaybackSession.snapshot.value.metadata
        val isLive = metadata?.isLive == true
        val hold = if (handle == null) DisplaySwitchHold.NONE else displaySwitchHoldFor(
            target.key, DisplayRefreshRateMatcher.currentModeKey(activity), delayMs, isLive,
            timeshift = com.ambient.tv.livetv.LiveTimeshift.current != null,
        )
        val extraMs = displaySwitchTransitionExtraMs(delayMs)
        val key = playbackKey
        val mediaKey = metadata?.let { it.source to it.mediaId }
        val realSwitch = target.key != DisplayRefreshRateMatcher.currentModeKey(activity)
        if (!realSwitch) {
            // The desired mode is already active: a start held during format discovery can play.
            DisplayPlaybackStartup.releaseIfWaiting(handle)
            DisplayRefreshRateMatcher.requestDisplayMode(activity, target, extraMs)
            return null
        }
        val startup = if (hold == DisplaySwitchHold.PAUSE) DisplayPlaybackStartup.claim(handle) else null
        val stillOwned = {
            latestPlaybackKey == key && BackgroundPlaybackSession.activeHandle() === handle &&
                BackgroundPlaybackSession.snapshot.value.metadata?.let { it.source to it.mediaId } == mediaKey &&
                (startup == null || DisplayPlaybackStartup.owns(startup))
        }
        if (hold == DisplaySwitchHold.NONE || handle == null) {
            if (handle == null || activity == null || !realSwitch) {
                DisplayRefreshRateMatcher.requestDisplayMode(activity, target, extraMs)
                return null
            }
            // No hold, but still reopen the audio sink after HDMI audio renegotiates (not joined:
            // the mode logic must not wait for audio).
            holdScope.launch {
                holdForDisplaySwitch(
                    handle.asDisplaySwitchPlayer(), DisplaySwitchHold.NONE, delayMs, isLive,
                    request = { DisplayRefreshRateMatcher.requestDisplayMode(activity, target, extraMs) },
                    awaitConfirmed = { false },
                    stillOwned = stillOwned,
                    hdmiAudio = AndroidHdmiAudioWatch(activity.applicationContext),
                )
            }
            return null
        }
        return holdScope.launch {
            try {
                val outcome = holdForDisplaySwitch(
                    handle.asDisplaySwitchPlayer(), hold, delayMs, isLive,
                    request = { DisplayRefreshRateMatcher.requestDisplayMode(activity, target, extraMs) },
                    awaitConfirmed = { timeout -> awaitDisplayMode(activity, target.key, timeout) },
                    stillOwned = stillOwned,
                    initiallyPaused = startup != null,
                    hdmiAudio = activity?.let { AndroidHdmiAudioWatch(it.applicationContext) },
                )
                Timber.i("DisplaySwitchPause hold=%s delay=%dms target=%s outcome=%s", hold, delayMs, target.key, outcome)
            } finally {
                // holdForDisplaySwitch owns the resume; just retire the start lease.
                startup?.let { DisplayPlaybackStartup.finish(it, resume = false) }
            }
        }.also { holdJob[0] = it }
    }
    DisposableEffect(activity, playbackKey, metadataRoute) {
        onDispose {
            // Drop the panel lock with this playback so the next title can cadence-match again.
            metadataRoute?.let(PlaybackDisplayModeRevision::clearSessionFixedFor)
            // A new title cancels the auto-resume; stillOwned() keeps the engine paused.
            holdJob[0]?.cancel()
        }
    }
    DisposableEffect(activity) {
        DisplayModeHandoff.register(origin)
        onDispose {
            DisplayModeHandoff.unregister(origin)
            if (latestPolicy == "start_stop" || latestPolicy == "always" || (latestPolicy == "off" && latestPreferred != "system")) {
                // Next episode/video: keep the mode until the next player decides; Stop and minimize restore at once.
                if (BackgroundPlaybackSession.snapshot.value.replacingSource && activity != null) {
                    DisplayModeHandoff.defer(activity, origin.claim)
                } else {
                    DisplayRefreshRateMatcher.restoreMode(activity, origin.claim.modeId)
                }
            }
        }
    }
    LaunchedEffect(activity, playbackKey, adjustmentKey, preferredModeKey, whitelist, allowDoubleRate, allowThreeTwoPulldown, interpolation, rateMultiplier, rateCap, interpolationCadence, rendererScaling, content, sessionFixedModeKey, metadataRoute, availableModes, requiredHdrType) {
        // Re-read by route so a key change cannot apply the previous title's panel lock.
        val fixed = metadataRoute?.let(PlaybackDisplayModeRevision::sessionFixedFor)
        if (fixed != null) {
            if (fixed == "system") {
                DisplayPlaybackStartup.releaseIfWaiting(BackgroundPlaybackSession.activeHandle())
                DisplayRefreshRateMatcher.restoreMode(activity, origin.claim.modeId)
                return@LaunchedEffect
            }
            // The picked entry pins the resolution. Refresh still follows double rate and 3:2
            // pulldown; pinning the entry's own Hz kept 30 fps video on 30 Hz.
            holdJob[0]?.takeIf { it.isActive }?.join()
            val format = content
            if (adjustmentKey == "off" || format == null || !format.hasRate) {
                switchWithPause(DisplayRefreshRateMatcher.preferredMode(activity, fixed))?.join()
                return@LaunchedEffect
            }
            val selected = DisplayRefreshRateMatcher.contentFrameRateMode(
                activity, format.fps * rateMultiplier, format.width, format.height,
                fixed, origin.claim.modeKey, whitelist, allowDoubleRate, allowThreeTwoPulldown,
                preserveRefreshRate = interpolation,
                preserveOutputResolution = rendererScaling,
                requiredHdrType = requiredHdrType,
                maxRefreshRate = rateCap,
                interpolationCadence = interpolationCadence,
            )
            switchWithPause(selected)?.join()
            return@LaunchedEffect
        }
        // Let a running hold finish; a newer format must not request a second mode mid-resync.
        holdJob[0]?.takeIf { it.isActive }?.join()
        if (adjustmentKey == "off") {
            if (preferredModeKey == "system") {
                DisplayPlaybackStartup.releaseIfWaiting(BackgroundPlaybackSession.activeHandle())
                DisplayRefreshRateMatcher.restoreMode(activity, origin.claim.modeId)
            }
            else switchWithPause(DisplayRefreshRateMatcher.preferredMode(activity, preferredModeKey))?.join()
        } else if (adjustmentKey == "always" || !switchedAtStart ||
            displayRateUpgradeNeeded(adjustmentKey, preferredModeKey, activity?.let(androidx.core.content.ContextCompat::getDisplayOrDefault)?.refreshRate, content?.fps)) {
            val format = content ?: return@LaunchedEffect
            if (!format.hasRate && !format.hasSize) return@LaunchedEffect
            val needsSize = displayFormatNeedsSize(preferredModeKey, whitelist.isNotEmpty())
            if (needsSize && !format.hasSize) return@LaunchedEffect
            // During the first-frame gate wait for actual cadence, not just an early width/
            // height callback. Selecting a mode for 0 fps can force a second HDMI switch.
            if (DisplayPlaybackStartup.isWaiting(BackgroundPlaybackSession.activeHandle()) && !format.hasRate)
                return@LaunchedEffect
            // Decoder size/FPS callbacks arrive separately; settle them before requesting HDMI.
            // A newer format cancels this effect and starts with the complete source format.
            delay(500)
            // Next item of a hand-off: a running mode that already fits (1×/2×, same size) stays.
            if (followUpItem) {
                val current = DisplayRefreshRateMatcher.currentMode(activity)
                val selected = DisplayRefreshRateMatcher.contentFrameRateMode(
                    activity, format.fps * rateMultiplier, format.width, format.height,
                    preferredModeKey, origin.claim.modeKey, whitelist, allowDoubleRate, allowThreeTwoPulldown,
                    preserveRefreshRate = interpolation,
                    preserveOutputResolution = rendererScaling,
                    requiredHdrType = requiredHdrType,
                    maxRefreshRate = rateCap,
                    interpolationCadence = interpolationCadence,
                )
                if (current != null && selected != null && format.hasRate &&
                    (whitelist.isEmpty() || current.key in whitelist) &&
                    hdrCompatibleDisplayModes(listOf(current), requiredHdrType).isNotEmpty() &&
                    handoffKeepsCurrentMode(current, selected, format.fps * rateMultiplier, allowDoubleRate, DisplayRefreshRateMatcher.highRateDoubling)) {
                    Timber.i("DisplayHandoff keeps %s for %s fps (target %s)", current.key, format.fps, selected.key)
                    switchedAtStart = true
                    DisplayPlaybackStartup.releaseIfWaiting(BackgroundPlaybackSession.activeHandle())
                    return@LaunchedEffect
                }
            }
            // One bounded retry covers a request issued while the window/HDMI output is settling.
            // Never clear the mode or pause/recreate the decoder to force a physical switch.
            repeat(2) { attempt ->
                val selected = DisplayRefreshRateMatcher.contentFrameRateMode(
                    activity, format.fps * rateMultiplier, format.width, format.height,
                    preferredModeKey, origin.claim.modeKey, whitelist, allowDoubleRate, allowThreeTwoPulldown,
                    preserveRefreshRate = interpolation,
                    preserveOutputResolution = rendererScaling,
                    requiredHdrType = requiredHdrType,
                    maxRefreshRate = rateCap,
                    interpolationCadence = interpolationCadence,
                ) ?: run {
                    DisplayPlaybackStartup.releaseIfWaiting(BackgroundPlaybackSession.activeHandle())
                    return@LaunchedEffect
                }
                // Only the first request may pause; a retry must not hold playback a second time.
                if (attempt == 0) switchWithPause(selected)?.join()
                else DisplayRefreshRateMatcher.requestDisplayMode(activity, selected)
                delay(3_000)
                val actual = DisplayRefreshRateMatcher.currentModeKey(activity)
                // Do not latch an absent or ignored request. Later format/HDMI updates may retry.
                switchedAtStart = displayStartRequestConfirmed(format, needsSize, selected, actual)
                if (actual == selected.key) {
                    PlaybackOutputTransition.settle()
                    Timber.i("DisplayAuto confirmed physical mode=%s", actual)
                    return@LaunchedEffect
                }
                Timber.w("DisplayAuto attempt=%d requested=%s actual=%s; display/system did not apply the request",
                    attempt + 1, selected.key, actual)
            }
        }
    }
    return remember(activity, playbackKey) { { fps, width, height -> content = mergeDisplayContentFormat(content, fps, width, height) } }
}

/** Preserve the active output standard (including converted SDR), not merely the title badge. */
internal fun playbackHdrType(): Int? {
    val snapshot = BackgroundPlaybackSession.snapshot.value
    if (!snapshot.active || snapshot.metadata?.hasVideo != true) return null
    val standard = BackgroundPlaybackSession.activeHandle()?.uiHdrStandard()
        ?: snapshot.metadata.handheldHdrStandard
    return when (standard) {
        HdrStandard.HDR10 -> Display.HdrCapabilities.HDR_TYPE_HDR10
        HdrStandard.HDR10_PLUS -> Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS
        HdrStandard.HLG -> Display.HdrCapabilities.HDR_TYPE_HLG
        HdrStandard.DOLBY_VISION -> Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
        null -> null
    }
}

/** Unknown capabilities remain eligible; an explicit negative must never be chosen automatically. */
internal fun hdrCompatibleDisplayModes(modes: List<SupportedDisplayMode>, required: Int?): List<SupportedDisplayMode> =
    if (required == null) modes else modes.filter { it.hdrTypes == null || required in it.hdrTypes }
