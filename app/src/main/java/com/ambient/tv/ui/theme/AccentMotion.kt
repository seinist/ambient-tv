package com.ambient.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.performance.PerformanceProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.sin

/** Optional decoration; ordinary focus feedback has its own, independent policy. */
enum class AccentMotionMode(val key: String) {
    OFF("off"), FOCUS("focus"), AMBIENT("ambient");

    companion object {
        const val DEFAULT = "off"
        fun fromKey(key: String?): AccentMotionMode = entries.firstOrNull { it.key == key } ?: OFF
    }
}

val LocalAccentMotionMode = staticCompositionLocalOf { AccentMotionMode.OFF }

/** The shell disables decoration while an intro or screensaver covers the content. */
val LocalAccentMotionAllowed = staticCompositionLocalOf { true }

/** Only draw callbacks read this state. Unfocused cards never subscribe to a clock. */
internal val LocalAccentMotionState = staticCompositionLocalOf<State<AccentMotionFrame>?> { null }

@Immutable
internal data class AccentMotionFrame(val phase: Float, val strength: Float) {
    companion object { val Rest = AccentMotionFrame(0f, 0f) }
}

/**
 * Retain the last rendered reflection while the focus border fades out.
 * Pure draw state: no independent frame clock or composition work while unfocused.
 */
internal class AccentMotionFrameRetention {
    var lastFrame = AccentMotionFrame.Rest
}

internal fun transitionedAccentMotionFrame(
    current: AccentMotionFrame?,
    retained: AccentMotionFrameRetention,
    focusOpacity: Float,
): AccentMotionFrame? {
    if (current != null) retained.lastFrame = current
    if (!focusOpacity.isFinite() || focusOpacity <= 0f) {
        if (current == null) retained.lastFrame = AccentMotionFrame.Rest
        return null
    }
    val frame = current ?: retained.lastFrame
    if (!frame.phase.isFinite() || !frame.strength.isFinite() || frame.strength <= 0f) return null
    // Stable focused controls share their owner's immutable frame. Only a genuine
    // focus fade needs a new strength projection for this draw consumer.
    if (focusOpacity >= 1f) return frame
    return frame.copy(strength = frame.strength * focusOpacity)
}

internal fun accentMotionAllowed(mode: AccentMotionMode, profile: PerformanceProfile): Boolean =
    mode != AccentMotionMode.OFF && profile.allowAccentMaterialMotion

/** Each gesture's own length: breathing is slow, the metal flash is quick. */
internal fun accentMotionDurationMs(gesture: AccentGesture): Long = when (gesture) {
    AccentGesture.BREATH -> 2_800L
    AccentGesture.SHEEN -> 2_600L
    AccentGesture.GLINT -> 1_300L
    AccentGesture.FLASH -> 620L
    AccentGesture.HALO -> 3_000L
    AccentGesture.IRIDESCENCE -> 4_200L
    AccentGesture.LAMP -> 2_600L
    AccentGesture.SPARKLE -> 1_300L
    AccentGesture.SMOKE -> 3_200L
    AccentGesture.GLOSS -> 2_600L
    AccentGesture.ENGRAVING -> 2_400L
    AccentGesture.NAP -> 2_600L
    AccentGesture.SPARK -> 1_800L
    AccentGesture.BRUSHED -> 1_800L
}

internal fun accentMotionDurationMs(style: AccentStyle): Long = accentMotionDurationMs(style.gesture)

/** Ambient repeats the gesture about every 12 s while focus rests; any input restarts the wait. */
@Suppress("UNUSED_PARAMETER")
internal fun accentMotionPeriodMs(gesture: AccentGesture): Long = 12_000L

internal fun accentMotionPeriodMs(style: AccentStyle): Long = accentMotionPeriodMs(style.gesture)

/** Breathing gestures swell and fade; travelling ones move at full strength between short fades. */
private fun accentMotionBreathes(gesture: AccentGesture) = gesture == AccentGesture.BREATH || gesture == AccentGesture.HALO

/** A zero-slope envelope starts and ends at the unchanged static material. */
internal fun accentMotionFrame(
    style: AccentStyle,
    elapsedMs: Long,
    ambientRepeat: Boolean = false,
): AccentMotionFrame = accentMotionFrame(style.gesture, elapsedMs, ambientRepeat)

internal fun accentMotionFrame(
    gesture: AccentGesture,
    elapsedMs: Long,
    ambientRepeat: Boolean = false,
): AccentMotionFrame {
    val duration = accentMotionDurationMs(gesture)
    if (elapsedMs <= 0L || elapsedMs >= duration) return AccentMotionFrame.Rest
    val phase = elapsedMs.toFloat() / duration
    val envelope = if (accentMotionBreathes(gesture)) {
        sin(PI * phase).toFloat().let { it * it }
    } else {
        // Smooth 15 % fade in/out, a constant gesture in between.
        val edge = (minOf(phase, 1f - phase) / .15f).coerceIn(0f, 1f)
        edge * edge * (3f - 2f * edge)
    }
    return AccentMotionFrame(phase, envelope * if (ambientRepeat) .8f else 1f)
}

// Start only once focus rests on a target. Firing after every D-pad step (140 ms) made
// navigation through rows flicker; 600 ms separates a resting focus from passing through.
internal const val ACCENT_MOTION_FOCUS_DELAY_MS = 600L
private const val ACCENT_MOTION_POLL_MS = 100L

/**
 * One finite light gesture, or gestures separated by long, frame-free ambient rests.
 * Input restarts the quiet delay; hidden windows await an observable gate without polling.
 * Keep the gates injectable so tests verify actual frame-clock requests, not just colors.
 */
internal suspend fun runAccentMotion(
    mode: AccentMotionMode,
    style: AccentStyle,
    setFrame: (AccentMotionFrame) -> Unit,
    nowMs: () -> Long,
    interacting: () -> Boolean,
    active: () -> Boolean,
    awaitActive: suspend () -> Unit,
    durationScale: () -> Float = { 1f },
) = runAccentMotion(mode, style.gesture, setFrame, nowMs, interacting, active, awaitActive, durationScale)

internal suspend fun runAccentMotion(
    mode: AccentMotionMode,
    gesture: AccentGesture,
    setFrame: (AccentMotionFrame) -> Unit,
    nowMs: () -> Long,
    interacting: () -> Boolean,
    active: () -> Boolean,
    awaitActive: suspend () -> Unit,
    durationScale: () -> Float = { 1f },
) {
    setFrame(AccentMotionFrame.Rest)
    if (mode == AccentMotionMode.OFF) return
    var repeat = false
    var waitUntil = nowMs() + ACCENT_MOTION_FOCUS_DELAY_MS
    var elapsedMs = 0.0
    var lastFrameNs = -1L
    try {
        while (true) {
            if (!active()) {
                setFrame(AccentMotionFrame.Rest)
                awaitActive()
                elapsedMs = 0.0
                lastFrameNs = -1L
                waitUntil = nowMs() + ACCENT_MOTION_FOCUS_DELAY_MS
                continue
            }
            val scale = durationScale()
            if (!scale.isFinite() || scale <= 0f || interacting()) {
                setFrame(AccentMotionFrame.Rest)
                elapsedMs = 0.0
                lastFrameNs = -1L
                waitUntil = nowMs() + ACCENT_MOTION_FOCUS_DELAY_MS
                delay(ACCENT_MOTION_POLL_MS)
                continue
            }
            val remainingWait = waitUntil - nowMs()
            if (remainingWait > 0L) {
                delay(remainingWait.coerceAtMost(ACCENT_MOTION_POLL_MS))
                continue
            }
            var interrupted = false
            withFrameNanos { frameNs ->
                // Input or a lifecycle event can arrive while the frame is queued.
                val currentScale = durationScale()
                if (!active() || interacting() || !currentScale.isFinite() || currentScale <= 0f) {
                    interrupted = true
                    setFrame(AccentMotionFrame.Rest)
                } else {
                    if (lastFrameNs >= 0L) {
                        elapsedMs += ((frameNs - lastFrameNs) / 1_000_000.0).coerceIn(0.0, 100.0) / currentScale
                    }
                    lastFrameNs = frameNs
                    setFrame(accentMotionFrame(gesture, elapsedMs.toLong(), repeat))
                }
            }
            if (interrupted) {
                elapsedMs = 0.0
                lastFrameNs = -1L
                waitUntil = nowMs() + ACCENT_MOTION_FOCUS_DELAY_MS
                continue
            }
            if (elapsedMs >= accentMotionDurationMs(gesture)) {
                setFrame(AccentMotionFrame.Rest)
                if (mode == AccentMotionMode.FOCUS) return
                repeat = true
                elapsedMs = 0.0
                lastFrameNs = -1L
                waitUntil = nowMs() + accentMotionPeriodMs(gesture) - accentMotionDurationMs(gesture)
            }
        }
    } finally {
        setFrame(AccentMotionFrame.Rest)
    }
}

/** A focused card and all its material-bearing children share this one finite clock. */
@Composable
internal fun AccentMotionScope(active: Boolean, content: @Composable () -> Unit) {
    val motion = rememberOwnedAccentMotion(active)
    CompositionLocalProvider(LocalAccentMotionState provides motion, content = content)
}

/** Standalone controls own a clock only while focused; card children reuse their parent. */
@Composable
internal fun rememberAccentMotionState(active: Boolean): State<AccentMotionFrame>? =
    LocalAccentMotionState.current ?: rememberOwnedAccentMotion(active)

@Composable
private fun rememberOwnedAccentMotion(active: Boolean): State<AccentMotionFrame>? {
    val mode = LocalAccentMotionMode.current
    if (!active || !LocalAccentMotionAllowed.current ||
        !accentMotionAllowed(mode, LocalPerformanceProfile.current)) return null
    val gesture = currentAccentGesture
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState = lifecycle.currentStateFlow.collectAsState()
    val window = LocalWindowInfo.current
    val scale = rememberAccentMotionDurationScale()
    val state = remember(gesture, mode) { mutableStateOf(AccentMotionFrame.Rest) }
    LaunchedEffect(gesture, mode, lifecycle, window, state) {
        fun foreground() = lifecycleState.value.isAtLeast(Lifecycle.State.RESUMED) &&
            window.isWindowFocused && scale.value > 0f
        runAccentMotion(
            mode = mode,
            gesture = gesture,
            setFrame = { state.value = it },
            nowMs = android.os.SystemClock::uptimeMillis,
            interacting = { BrowseWorkBudget.recentlyInteracting(quietMs = 100L) },
            active = ::foreground,
            awaitActive = { snapshotFlow { foreground() }.first { it } },
            durationScale = { scale.value },
        )
    }
    return state
}

/** Custom frame clocks must honor Android's animation setting just like animate*AsState. */
@Composable
private fun rememberAccentMotionDurationScale(): State<Float> = rememberAnimatorDurationScale()
