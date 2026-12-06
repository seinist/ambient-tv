@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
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
 * While SVP interpolates, the SVP chip takes this slot ("SVP 23.976 → 60"). Audio shows its bitrate.
 */
@Composable
internal fun PlaybackRateBadge(
    hasVideo: Boolean,
    nominalFps: Double? = null,
    audioFallbackBits: Long? = null,
    handle: PlaybackHandle? = BackgroundPlaybackSession.activeHandle(),
    svp: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** Precomputed SVP chip text for chromes that receive a label (TVHeadend). */
    svpLabel: String? = null,
) {
    val svpText = svpLabel ?: com.ambient.tv.ui.player.backend.svpBadgeLabel(svp,
        compact = com.ambient.tv.ui.mobile.LocalHandheldUi.current)
    if (hasVideo && svpText != null) {
        MetaBadge(svpText, emphasized = true)
        return
    }
    val nominal = nominalFps?.takeIf { it.isFinite() && it > 0.0 }
    // Only measure when the stream does not state its rate (or for the audio bitrate).
    val measure = !hasVideo || nominal == null
    val source = rememberSharedFrameDropSource()
    val ownership = remember { BackgroundPlaybackSession.snapshot.map { it.generation to it.replacingSource }.distinctUntilChanged() }
    val session by ownership.collectAsState(initial = BackgroundPlaybackSession.snapshot.value.let { it.generation to it.replacingSource })
    var frame by remember(handle, hasVideo, session) { mutableStateOf<FrameDropSample?>(null) }
    var bitrate by remember(handle, hasVideo, session) { mutableStateOf<Long?>(null) }
    LaunchedEffect(handle, hasVideo, source, session, measure) {
        frame = null
        bitrate = null
        if (handle == null || session.second || !measure) return@LaunchedEffect
        var previous: FrameDropReading? = null
        while (isActive) {
            if (hasVideo) {
                val current = source.read(handle)
                frame = smoothFrameDrop(frame, frameDropWindow(previous, current))
                previous = current
            } else {
                bitrate = when (handle) {
                    is Media3PlaybackHandle -> handle.player.audioFormat?.bitrate?.toLong()
                    is MpvPlaybackController -> handle.audioBitrateBitsPerSecond()
                    is VlcPlaybackController -> handle.runtimeStats(includeCounters = false)?.audioBitrateBitsPerSecond
                    else -> null
                }?.takeIf { it > 0L }
            }
            delay(1000L)
        }
    }
    val label = if (hasVideo) osdVideoRateLabel(nominal, frame?.actualFps)
    else formatNerdBitrate(bitrate) ?: formatNerdBitrate(audioFallbackBits)?.let { "≈$it" }
    label?.let { MetaBadge(it) }
}
