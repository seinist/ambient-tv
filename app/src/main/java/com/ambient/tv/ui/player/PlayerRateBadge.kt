@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.common.MetaBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.performance.rememberPlaybackDiagnosticsScope
import com.ambient.tv.ui.performance.isCurrentRenderer
import java.util.Locale

internal fun osdFpsLabel(fps: Double?, estimated: Boolean = false, locale: Locale = Locale.getDefault()): String? =
    fps?.takeIf { it.isFinite() && it >= 0.0 }?.let {
        (if (estimated) "≈" else "") + formatFrameOutputFps(it, locale) + " fps"
    }

internal fun osdNominalFps(values: List<String>): Double? = values.asSequence()
    .flatMap { it.split('·').asSequence() }
    .mapNotNull { it.trim().takeIf { label -> label.endsWith(" fps", ignoreCase = true) }
        ?.substringBeforeLast(' ')?.toDoubleOrNull() }
    .firstOrNull { it.isFinite() && it > 0.0 }

/** Common video rates; a measured rate this close to one of them is that rate. */
private val STANDARD_VIDEO_RATES = doubleArrayOf(23.976, 24.0, 25.0, 29.97, 30.0, 47.952, 48.0, 50.0, 59.94, 60.0, 100.0, 119.88, 120.0)

/** The nearest standard rate within 1.5 %, else null (a measurement that fits no format). */
internal fun standardVideoRate(measured: Double?): Double? {
    val fps = measured?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return STANDARD_VIDEO_RATES.minByOrNull { kotlin.math.abs(it - fps) }
        ?.takeIf { kotlin.math.abs(it - fps) <= it * 0.015 }
}

/**
 * The video's own frame rate as OSD text, written like the SVP chip ("23.976 fps", "25 fps"):
 * the nominal rate from the stream, else a measured rate snapped to the standard one.
 */
internal fun osdVideoRateLabel(nominalFps: Double?, measuredFps: Double? = null): String? {
    val rate = nominalFps?.takeIf { it.isFinite() && it > 0.0 } ?: standardVideoRate(measuredFps) ?: return null
    return com.ambient.tv.ui.player.backend.svpRate(rate) + " fps"
}

/**
 * Frame-rate chip of the codec bar. Video shows its own rate (steady, not the live measurement).
 * While SVP interpolates, the SVP chip takes this slot ("SVP 23.976 → 60"); while it warms up
 * the chip pulses between the accent and the plain OSD colour. Audio shows its bitrate.
 */
@Composable
internal fun PlaybackRateBadge(
    hasVideo: Boolean,
    nominalFps: Double? = null,
    audioFallbackBits: Long? = null,
    handle: PlaybackHandle? = BackgroundPlaybackSession.activeHandle(),
    svp: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** Running mpv smoothing (source, presented rates): its chip takes the slot like SVP's. */
    smoothing: Pair<Double, Double>? = null,
) {
    val compact = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val svpText = com.ambient.tv.ui.player.backend.svpBadgeLabel(svp, compact = compact)
    if (hasVideo && svpText != null) {
        MetaBadge(svpText, emphasized = true, pulse = com.ambient.tv.ui.player.backend.svpBadgeWarming(svp))
        return
    }
    val smoothingText = com.ambient.tv.ui.player.backend.smoothingBadgeLabel(
        androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.mpv_smoothing), smoothing, compact)
    if (hasVideo && smoothingText != null) {
        MetaBadge(smoothingText, emphasized = true)
        return
    }
    val nominal = nominalFps?.takeIf { it.isFinite() && it > 0.0 }
    // Only measure when the stream does not state its rate (or for the audio bitrate).
    val measure = !hasVideo || nominal == null
    val source = rememberSharedFrameDropSource()
    val session = rememberPlaybackDiagnosticsScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var frame by remember(handle, hasVideo, session, measure) { mutableStateOf<FrameDropSample?>(null) }
    var bitrate by remember(handle, hasVideo, session, measure) { mutableStateOf<Long?>(null) }
    LaunchedEffect(handle, hasVideo, source, session, lifecycle, measure) {
        if (handle == null || !session.canSample || !measure) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            frame = null
            bitrate = null
            val resumedAt = android.os.SystemClock.elapsedRealtime()
            var previous: FrameDropReading? = null
            try {
                while (isActive && session.isCurrentRenderer(handle)) {
                    if (hasVideo) {
                        val current = source.read(handle)
                        if (!session.isCurrentRenderer(handle)) break
                        // A shared cache entry can predate this visible measurement window.
                        if (current.realtimeMs >= resumedAt) {
                            // Smoothing measures display vsyncs, not the video's own rate.
                            frame = smoothFrameDrop(frame, frameDropWindow(previous, current)?.takeUnless { it.smoothing })
                            previous = current
                        }
                    } else {
                        val current = source.readAudio(handle, codec = false, bitrate = true).bitrate
                        if (!session.isCurrentRenderer(handle)) break
                        bitrate = current
                    }
                    delay(1000L)
                }
            } finally {
                frame = null
                bitrate = null
            }
        }
    }
    val label = if (hasVideo) osdVideoRateLabel(nominal, frame?.actualFps)
    else formatNerdBitrate(bitrate) ?: formatNerdBitrate(audioFallbackBits)?.let { "≈$it" }
    label?.let { MetaBadge(it) }
}
