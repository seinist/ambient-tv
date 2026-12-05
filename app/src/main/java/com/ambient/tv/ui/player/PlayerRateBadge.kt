@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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

/** Sample only while this OSD badge is composed. Share renderer reads with the stats overlays. */
@Composable
internal fun PlaybackRateBadge(
    hasVideo: Boolean,
    nominalFps: Double? = null,
    audioFallbackBits: Long? = null,
    handle: PlaybackHandle? = BackgroundPlaybackSession.activeHandle(),
) {
    val source = rememberSharedFrameDropSource()
    val locale = LocalConfiguration.current.locales[0]
    var frame by remember(handle, hasVideo) { mutableStateOf<FrameDropSample?>(null) }
    var bitrate by remember(handle, hasVideo) { mutableStateOf<Long?>(null) }
    LaunchedEffect(handle, hasVideo, source) {
        frame = null
        bitrate = null
        if (handle == null) return@LaunchedEffect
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
    val label = if (hasVideo) {
        val sample = frame
        if (sample != null) osdFpsLabel(sample.actualFps, sample.estimated || handle is VlcPlaybackController, locale)
        else formatNerdFps(nominalFps)
    } else formatNerdBitrate(bitrate ?: audioFallbackBits)
    label?.let { MetaBadge(it) }
}
