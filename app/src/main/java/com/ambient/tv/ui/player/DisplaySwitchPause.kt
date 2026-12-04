package com.ambient.tv.ui.player

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.coroutines.resume
import kotlin.math.abs

/** How playback is held while HDMI renegotiates (Kodi: "Delay after change of refresh rate"). */
internal enum class DisplaySwitchHold { NONE, PAUSE, MUTE }

internal enum class DisplaySwitchOutcome { NOT_HELD, RESUMED, RESUMED_AFTER_TIMEOUT, USER_TOOK_OVER, CANCELLED }

internal object DisplaySwitchPause {
    /** Upper bound for the DisplayManager confirmation before the configured delay starts anyway. */
    const val CONFIRM_TIMEOUT_MS = 6_000L
    /** A position jump larger than this while held is a user seek, not decoder drift. */
    const val USER_SEEK_TOLERANCE_MS = 1_500L
    const val POLL_MS = 100L
}

/** Hold every real mode change, even when the user configured no additional delay.
 * Live without timeshift cannot hold its clock, so it is muted instead. */
internal fun displaySwitchHoldFor(targetKey: String?, currentKey: String?, delayMs: Int, isLive: Boolean, timeshift: Boolean): DisplaySwitchHold = when {
    targetKey == null || targetKey == currentKey -> DisplaySwitchHold.NONE
    isLive && !timeshift -> DisplaySwitchHold.MUTE
    else -> DisplaySwitchHold.PAUSE
}

/**
 * Whether the held player was taken over by the user. Only an explicit play does that for live
 * TV: its position moves on internal reopens (zero-copy switch, timeshift live edge). For VOD a
 * jump counts as a user seek, unless the engine reopened the stream itself in between.
 */
internal fun displaySwitchUserTookOver(
    wantsToPlay: Boolean, isLive: Boolean, pausedAtMs: Long, positionMs: Long, reopened: Boolean,
): Boolean = wantsToPlay ||
    (!isLive && !reopened && abs(positionMs - pausedAtMs) > DisplaySwitchPause.USER_SEEK_TOLERANCE_MS)

/** The window covering an app-requested HDMI change must outlast confirmation plus delay. */
internal fun displaySwitchTransitionExtraMs(delayMs: Int): Long =
    if (delayMs <= 0) 0L else DisplaySwitchPause.CONFIRM_TIMEOUT_MS + delayMs

/** Main-thread, identity-scoped temporary display pause. A replacement must inherit Play,
 * but an explicit Pause/Play or a superseded owner invalidates the old automatic resume. */
internal class DisplaySwitchIntent<T : Any> {
    private var lease: Pair<T, Any>? = null
    fun begin(owner: T): Any = Any().also { lease = owner to it }
    fun isHeld(owner: T?): Boolean = owner != null && lease?.first === owner
    fun owns(owner: T, token: Any): Boolean = isHeld(owner) && lease?.second === token
    fun cancel(owner: T?) { if (isHeld(owner)) lease = null }
    fun finish(owner: T, token: Any) { if (owns(owner, token)) lease = null }
}
internal val DisplaySwitchPlayIntent = DisplaySwitchIntent<PlaybackHandle>()

/** Engine surface the hold needs; [PlaybackHandle] in production, a fake in tests. */
internal interface DisplaySwitchPlayer {
    fun wantsToPlay(): Boolean
    fun positionMs(): Long
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setOutputMuted(muted: Boolean)
    /** Bumped by the engine whenever it reopens the stream on its own (decoder switch, fallback). */
    fun reopenGeneration(): Int = 0
    /** HDMI audio came back after the switch ([HdmiAudioWatch]); the engine reopens its sink. */
    fun reopenAudioOutput() = Unit
    /** Bumped by every seek the user asks the app for (timeline, keys, phone, DLNA). */
    fun userSeekVersion(): Int = 0
    fun finishHold() = Unit
}

internal fun PlaybackHandle.asDisplaySwitchPlayer(): DisplaySwitchPlayer {
    val handle = this
    return object : DisplaySwitchPlayer {
        override fun wantsToPlay() = handle.wantsToPlay()
        override fun positionMs() = handle.status().positionMs
        private var token: Any? = null
        override fun play() {
            val held = token
            if (held == null || DisplaySwitchPlayIntent.owns(handle, held)) handle.play()
        }
        override fun pause() {
            token = DisplaySwitchPlayIntent.begin(handle)
            handle.pause()
        }
        override fun finishHold() {
            token?.let { DisplaySwitchPlayIntent.finish(handle, it) }
            token = null
        }
        override fun seekTo(positionMs: Long) = handle.seekTo(positionMs)
        override fun setOutputMuted(muted: Boolean) = handle.setOutputMuted(muted)
        override fun reopenGeneration() = handle.reopenGeneration()
        override fun reopenAudioOutput() = handle.reopenAudioOutput()
        override fun userSeekVersion() = BackgroundPlaybackSession.externalSeekVersion
    }
}

/**
 * Holds playback around one display mode request: pause (or mute), request, wait for the
 * DisplayManager confirmation (bounded), wait the configured delay, then resume.
 * A user play while paused ends the hold without auto-resume. A seek the user asked the app
 * for keeps the hold and its resume (it is no Play/Pause decision); an unexplained jump of
 * the position still counts as the user taking over. When [stillOwned] is false
 * (title or engine changed) nothing is resumed. Other cancellation resumes immediately.
 * With [hdmiAudio] the resume also waits for HDMI audio to come back (at least its minimum wait
 * after the request) and reopens the audio output first, like Kodi after a refresh change.
 */
internal suspend fun holdForDisplaySwitch(
    player: DisplaySwitchPlayer,
    hold: DisplaySwitchHold,
    delayMs: Int,
    isLive: Boolean,
    request: () -> Unit,
    awaitConfirmed: suspend (timeoutMs: Long) -> Boolean,
    stillOwned: () -> Boolean,
    /** Already paused before the first rendered frame by [DisplayPlaybackStartup]. */
    initiallyPaused: Boolean = false,
    hdmiAudio: HdmiAudioWatch? = null,
    nowMs: () -> Long = android.os.SystemClock::elapsedRealtime,
): DisplaySwitchOutcome {
    val effective = if (hold == DisplaySwitchHold.PAUSE && !initiallyPaused && !player.wantsToPlay()) DisplaySwitchHold.NONE else hold
    if (effective == DisplaySwitchHold.NONE) {
        if (hdmiAudio == null) {
            request()
            return DisplaySwitchOutcome.NOT_HELD
        }
        // Not held, but the sink can still drop out: reopen it once HDMI audio is back.
        hdmiAudio.start()
        try {
            val requestedAt = nowMs()
            request()
            if (awaitHdmiAudioAfterSwitch(hdmiAudio, requestedAt, nowMs) && stillOwned()) player.reopenAudioOutput()
        } finally {
            hdmiAudio.stop()
        }
        return DisplaySwitchOutcome.NOT_HELD
    }
    var pausedAt = player.positionMs()
    var generation = player.reopenGeneration()
    val seekVersion = player.userSeekVersion()
    var userTookOver = false
    var completed = false
    var audioReplugged = false
    if (effective == DisplaySwitchHold.PAUSE) {
        if (!initiallyPaused) player.pause()
    } else player.setOutputMuted(true)
    hdmiAudio?.start()
    try {
        val requestedAt = if (hdmiAudio != null) nowMs() else 0L
        request()
        val confirmed = coroutineScope {
            val waiting = async {
                val ok = awaitConfirmed(DisplaySwitchPause.CONFIRM_TIMEOUT_MS)
                delay(delayMs.toLong())
                if (hdmiAudio != null) audioReplugged = awaitHdmiAudioAfterSwitch(hdmiAudio, requestedAt, nowMs)
                ok
            }
            while (waiting.isActive) {
                val reopened = player.reopenGeneration() != generation
                if (effective == DisplaySwitchHold.PAUSE &&
                    displaySwitchUserTookOver(player.wantsToPlay(), isLive || initiallyPaused ||
                        player.userSeekVersion() != seekVersion, pausedAt, player.positionMs(), reopened)) {
                    userTookOver = true
                    waiting.cancel()
                    break
                }
                if (reopened) {
                    // The engine restarted the stream itself: its new position is the held one.
                    generation = player.reopenGeneration()
                    pausedAt = player.positionMs()
                }
                delay(DisplaySwitchPause.POLL_MS)
            }
            if (userTookOver) false else waiting.await()
        }
        completed = true
        return when {
            userTookOver -> DisplaySwitchOutcome.USER_TOOK_OVER
            confirmed -> DisplaySwitchOutcome.RESUMED
            else -> DisplaySwitchOutcome.RESUMED_AFTER_TIMEOUT
        }
    } finally {
        withContext(NonCancellable) {
            hdmiAudio?.stop()
            val owned = stillOwned()
            if (audioReplugged && owned) runBestEffort { player.reopenAudioOutput() }
            try {
                if (effective == DisplaySwitchHold.MUTE) {
                    // Unmute even when the title changed: the engine can be reused by the next title.
                    runBestEffort { player.setOutputMuted(false) }
                } else if (!userTookOver && owned) {
                    // Never replay the opening seconds: the start lease held the initial frame,
                    // and a real resume position (including late source seeks) must survive HDMI.
                    player.play()
                }
            } finally { player.finishHold() }
            if (!completed) Timber.i("DisplaySwitchPause cancelled owned=%s", owned)
        }
    }
}

/** Suspends until the physical display reports [targetKey], or false after [timeoutMs]. */
internal suspend fun awaitDisplayMode(activity: Activity?, targetKey: String, timeoutMs: Long): Boolean {
    if (activity == null) return false
    if (DisplayRefreshRateMatcher.currentModeKey(activity) == targetKey) return true
    val manager = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
    return withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    if (DisplayRefreshRateMatcher.currentModeKey(activity) == targetKey && continuation.isActive) {
                        manager.unregisterDisplayListener(this)
                        continuation.resume(true)
                    }
                }
            }
            manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            continuation.invokeOnCancellation { manager.unregisterDisplayListener(listener) }
            // The mode can have changed between the first check and the registration.
            if (DisplayRefreshRateMatcher.currentModeKey(activity) == targetKey && continuation.isActive) {
                manager.unregisterDisplayListener(listener)
                continuation.resume(true)
            }
        }
    } ?: false
}
