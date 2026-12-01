@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.media3.ui.AspectRatioFrameLayout

enum class PlayerResizeMode { FIT, ZOOM, STRETCH }
enum class PlayerAspectPreset(val ratio: Float?) {
    AUTO(null),
    RATIO_16_9(16f / 9f),
    RATIO_4_3(4f / 3f),
    RATIO_21_9(21f / 9f),
}

internal const val VIDEO_MIN_ZOOM = 0.5f
// A landscape video needs more than 2x to reach a portrait phone's full height.
internal const val VIDEO_MAX_ZOOM = 8f

data class VideoPresentation(
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val aspectRatio: Float? = null,
    val zoom: Float = 1f,
    /** Translation in fractions of the viewport, positive towards right/bottom. */
    val panX: Float = 0f,
    val panY: Float = 0f,
)

/** Explicit formats always show the complete, distorted picture inside the viewport. */
internal fun VideoPresentation.normalized(): VideoPresentation {
    val ratio = aspectRatio?.takeIf { it.isFinite() && it > 0f }
    return if (ratio != null) copy(
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT, aspectRatio = ratio, zoom = 1f, panX = 0f, panY = 0f,
    ) else {
        val safeZoom = zoom.takeIf { it.isFinite() }?.coerceIn(VIDEO_MIN_ZOOM, VIDEO_MAX_ZOOM) ?: 1f
        copy(aspectRatio = null, zoom = safeZoom,
            panX = if (safeZoom > 1f) panX.takeIf { it.isFinite() }?.coerceIn(-4f, 4f) ?: 0f else 0f,
            panY = if (safeZoom > 1f) panY.takeIf { it.isFinite() }?.coerceIn(-4f, 4f) ?: 0f else 0f)
    }
}

/** Common presentation target implemented by every playback backend. */
interface VideoPresentationTarget {
    fun applyVideoPresentation(presentation: VideoPresentation)
}

internal fun videoResizeMode(key: String): Int = when (key) {
    "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    "stretch" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

internal fun videoAspectRatio(key: String?): Float? = when (key) {
    "16:9" -> 16f / 9f
    "4:3" -> 4f / 3f
    "21:9" -> 21f / 9f
    else -> null
}

/** Provider dimensions are the initial FIT fallback until the decoder reports display geometry. */
internal fun sourceAspectRatioHint(width: Int?, height: Int?): Float? {
    val validWidth = width?.takeIf { it > 0 } ?: return null
    val validHeight = height?.takeIf { it > 0 } ?: return null
    return (validWidth.toFloat() / validHeight)
        .takeIf { it.isFinite() && it in 0.25f..4f }
}

internal fun VideoPresentation.resizeKey(): String = when (resizeMode) {
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "zoom"
    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "stretch"
    else -> "fit"
}

internal fun VideoPresentation.aspectKey(): String = when {
    aspectRatio == null -> "auto"
    kotlin.math.abs(aspectRatio - (16f / 9f)) < 0.01f -> "16:9"
    kotlin.math.abs(aspectRatio - (4f / 3f)) < 0.01f -> "4:3"
    kotlin.math.abs(aspectRatio - (21f / 9f)) < 0.01f -> "21:9"
    else -> "auto"
}

internal fun VideoPresentation.playerResizeMode(): PlayerResizeMode = when (resizeMode) {
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> PlayerResizeMode.ZOOM
    AspectRatioFrameLayout.RESIZE_MODE_FILL -> PlayerResizeMode.STRETCH
    else -> PlayerResizeMode.FIT
}

internal fun VideoPresentation.playerAspectPreset(): PlayerAspectPreset = when (aspectKey()) {
    "16:9" -> PlayerAspectPreset.RATIO_16_9
    "4:3" -> PlayerAspectPreset.RATIO_4_3
    "21:9" -> PlayerAspectPreset.RATIO_21_9
    else -> PlayerAspectPreset.AUTO
}

/** CLOCK_TIME: only the daily stop time is running (moment in [SleepTimerConfig.alsoStopRealtimeMs]). */
enum class SleepTimerKind { OFF, DURATION, END_OF_ITEM, PAUSE_INACTIVITY, USER_INACTIVITY, CLOCK_TIME }

// Keep the unified and legacy player menus in sync.
internal val pauseSleepTimerMinutes = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)

data class SleepTimerConfig(
    val kind: SleepTimerKind = SleepTimerKind.OFF,
    val minutes: Int = 0,
    val deadlineRealtimeMs: Long? = null,
    /** Daily stop time (Settings → Playback), next to the user's timer; whichever comes first stops. */
    val alsoStopRealtimeMs: Long? = null,
) {
    /** The earliest fixed moment this timer stops at: a DURATION deadline or the daily stop time. */
    val timedDeadlineMs: Long?
        get() = listOfNotNull(deadlineRealtimeMs?.takeIf { kind == SleepTimerKind.DURATION }, alsoStopRealtimeMs).minOrNull()
}

/** The outgoing crop only carries over between moving-video items when explicitly enabled. */
internal fun handheldInitialVideoPresentation(previous: VideoPresentation, previousHasVideo: Boolean,
    autoFill: Boolean, keepZoom: Boolean): VideoPresentation =
    when {
        keepZoom && previousHasVideo -> previous.normalized()
        autoFill -> VideoPresentation(resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
        else -> VideoPresentation()
    }
