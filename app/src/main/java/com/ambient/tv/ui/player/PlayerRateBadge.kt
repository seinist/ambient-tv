@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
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

/** Sample only while this OSD badge is composed. Share renderer reads with the stats overlays. */
@Composable
internal fun PlaybackRateBadge(
    hasVideo: Boolean,
    nominalFps: Double? = null,
    audioFallbackBits: Long? = null,
    handle: PlaybackHandle? = BackgroundPlaybackSession.activeHandle(),
) {
    val source = rememberSharedFrameDropSource()
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val ownership = remember { BackgroundPlaybackSession.snapshot.map { it.generation to it.replacingSource }.distinctUntilChanged() }
    val session by ownership.collectAsState(initial = BackgroundPlaybackSession.snapshot.value.let { it.generation to it.replacingSource })
    var frame by remember(handle, hasVideo, session) { mutableStateOf<FrameDropSample?>(null) }
    var bitrate by remember(handle, hasVideo, session) { mutableStateOf<Long?>(null) }
    LaunchedEffect(handle, hasVideo, source, session) {
        frame = null
        bitrate = null
        if (handle == null || session.second) return@LaunchedEffect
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
        else nominalFps?.takeIf { it.isFinite() && it > 0.0 }?.let {
            stringResource(R.string.performance_media_source_fps) + ": " + formatFrameOutputFps(it, locale)
        }
    } else formatNerdBitrate(bitrate) ?: formatNerdBitrate(audioFallbackBits)?.let { "≈$it" }
    label?.let { MetaBadge(it) }
}
