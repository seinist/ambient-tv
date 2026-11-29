@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.performance

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.player.*
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class MediaPerformanceReading(
    val frame: FrameDropSample? = null,
    val decoder: String? = null,
    val sourceFps: Double? = null,
    val bufferMs: Long? = null,
    val cacheBytesPerSecond: Long? = null,
    val bandwidthEstimate: Long? = null,
    val dropped: Long? = null,
    val audioUnderruns: Long? = null,
    val avSyncSeconds: Double? = null,
    val averageProcessingOffsetUs: Long? = null,
    val lostAudioBuffers: Long? = null,
    val audioCodec: String? = null,
    val audioBitrate: Long? = null,
)

/** Backend methods belong on the player/main looper. Hardware IO is collected separately. */
@Composable
internal fun rememberMediaPerformance(handle: PlaybackHandle?, level: Int, hasVideo: Boolean, interval: Long): MediaPerformanceReading? {
    if (handle == null || (!hasVideo && level == 0)) return null
    val detailed = level == 2
    val frameSource = rememberSharedFrameDropSource()
    val media3 = handle as? Media3PlaybackHandle
    val stats = if (media3 != null && detailed) rememberMedia3NerdStats(media3.player, true) else null
    val currentStats by rememberUpdatedState(stats)
    var reading by remember(handle, level, hasVideo) { mutableStateOf<MediaPerformanceReading?>(null) }
    LaunchedEffect(handle, level, hasVideo, interval, frameSource) {
        var previous: FrameDropReading? = null
        while (isActive) {
            reading = runCatching {
                val current = if (hasVideo) frameSource.read(handle) else null
                // The ordinary watchdog retains its short window. Only the opt-in display
                // accepts a longer configured measurement interval.
                val frame = current?.let { frameDropWindow(previous, it, maxElapsedMs = interval + 750L) }
                previous = current
                when (handle) {
                    is Media3PlaybackHandle -> {
                        val s = currentStats
                        MediaPerformanceReading(frame = frame, decoder = if (hasVideo) s?.videoDecoderName ?: s?.audioDecoderName else s?.audioDecoderName,
                            sourceFps = if (hasVideo && detailed) handle.player.videoFormat?.frameRate?.toDouble()?.takeIf { it > 0 } else null,
                            bufferMs = handle.player.totalBufferedDuration.takeIf { it >= 0L },
                            bandwidthEstimate = s?.bandwidthEstimateBitsPerSecond,
                            dropped = current?.dropped, audioUnderruns = s?.audioUnderruns?.toLong(),
                            averageProcessingOffsetUs = s?.averageVideoProcessingOffsetUs,
                            audioCodec = if (level >= 1) handle.player.audioFormat?.sampleMimeType else null,
                            audioBitrate = if (level >= 1) handle.player.audioFormat?.bitrate?.toLong()?.takeIf { it > 0L } else null)
                    }
                    is MpvPlaybackController -> MediaPerformanceReading(frame = frame,
                        decoder = if (detailed && hasVideo) handle.decoder() else null,
                        sourceFps = if (hasVideo && detailed) handle.containerFps() else null,
                        bufferMs = if (level >= 1) handle.cacheDurationSeconds()?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() } else null,
                        cacheBytesPerSecond = if (detailed) handle.cacheSpeedBytesPerSecond() else null,
                        dropped = current?.dropped, avSyncSeconds = if (hasVideo && detailed) handle.avSyncSeconds() else null,
                        audioCodec = if (level >= 1) handle.audioCodec() else null,
                        audioBitrate = if (level >= 1) handle.audioBitrateBitsPerSecond() else null)
                    is VlcPlaybackController -> {
                        val s = if (level >= 1) handle.runtimeStats(includeCounters = detailed) else null
                        MediaPerformanceReading(frame = frame, sourceFps = s?.videoFps.takeIf { hasVideo },
                            dropped = current?.dropped, lostAudioBuffers = s?.lostAudioBuffers?.toLong(),
                            audioCodec = s?.audioCodec, audioBitrate = s?.audioBitrateBitsPerSecond)
                    }
                    else -> null
                }
            }.getOrNull()
            if (reading == null) previous = null
            delay(interval)
        }
    }
    return reading
}

@Composable
internal fun MediaPerformanceLines(reading: MediaPerformanceReading?, level: Int, showFps: Boolean, hasVideo: Boolean = true, visible: (String) -> Boolean = { true }) {
    reading ?: return
    if (showFps) {
        reading.frame?.let { frame ->
            val fps = formatFrameOutputFps(frame.actualFps)
            val value = if (frame.estimated) "≈" + fps else fps
            if (visible("output")) PerformanceLine(stringResource(R.string.performance_media_output_fps), value)
            if (level >= 1 && visible("target")) frame.targetFps?.let { PerformanceLine(stringResource(R.string.performance_media_target_fps), formatFrameTargetFps(it)) }
        }
    }
    if (level < 1) return
    if (hasVideo && visible("dropped")) reading.dropped?.let { PerformanceLine(stringResource(R.string.performance_media_dropped), it.toString()) }
    if (visible("buffer")) formatNerdDurationMs(reading.bufferMs)?.let { PerformanceLine(stringResource(R.string.performance_media_buffer), it) }
    if (!hasVideo || level == 2) {
        if (visible("audioCodec")) reading.audioCodec?.takeIf { it.isNotBlank() }?.let { PerformanceLine(stringResource(R.string.player_audio), it) }
        if (visible("audioBitrate")) formatNerdBitrate(reading.audioBitrate)?.let { PerformanceLine(stringResource(R.string.player_nerd_audio_bitrate), it) }
    }
    if (level < 2) return
    if (visible("decoder")) reading.decoder?.takeIf { it.isNotBlank() }?.let { PerformanceLine(stringResource(R.string.performance_media_decoder), it.take(35)) }
    if (hasVideo && visible("source")) formatNerdFps(reading.sourceFps)?.let { PerformanceLine(stringResource(R.string.performance_media_source_fps), it) }
    if (visible("bandwidth")) formatNerdBitrate(reading.bandwidthEstimate)?.let { PerformanceLine(stringResource(R.string.performance_media_bandwidth), it) }
    if (visible("cache")) formatNerdByteRate(reading.cacheBytesPerSecond)?.let { PerformanceLine(stringResource(R.string.performance_media_cache_rate), it) }
    if (visible("underruns")) reading.audioUnderruns?.let { PerformanceLine(stringResource(R.string.performance_media_audio_underruns), it.toString()) }
    if (visible("lostAudio")) reading.lostAudioBuffers?.let { PerformanceLine(stringResource(R.string.performance_media_lost_audio), it.toString()) }
    if (hasVideo && visible("avSync")) formatNerdSeconds(reading.avSyncSeconds)?.let { PerformanceLine(stringResource(R.string.performance_media_av_sync), it) }
    if (hasVideo && visible("processing")) reading.averageProcessingOffsetUs?.let { PerformanceLine(stringResource(R.string.performance_media_processing_offset),
        String.format(java.util.Locale.getDefault(), "%+.1f ms", it / 1000.0)) }
}

/** Keep top-left playback diagnostics clear; game diagnostics use the opposite horizontal edge. */
internal fun hardwareOverlayPosition(preferred: Int, topLeftOccupied: Boolean, avoidBottom: Boolean = false): Int =
    hardwareOverlayPosition(preferred, topLeftOccupied, avoidBottom, rightPanelOpen = false) ?: 0

/** A right-hand drawer never covers the overlay; a conflicting left corner uses the lower left. */
internal fun hardwareOverlayPosition(preferred: Int, topLeftOccupied: Boolean, avoidBottom: Boolean, rightPanelOpen: Boolean): Int? {
    val corner = preferred.coerceIn(0, 3).let { if (avoidBottom && it >= 2) it - 2 else it }
    if (!rightPanelOpen) return if (corner == 0 && topLeftOccupied) 1 else corner
    val left = corner and 2
    return if (left == 0 && topLeftOccupied) {
        if (avoidBottom) null else 2
    } else left
}

internal fun performanceOverlayAvailableWidth(windowWidthDp: Int, panelWidthDp: Int): Int =
    (windowWidthDp.coerceAtLeast(0) - panelWidthDp.coerceAtLeast(0)).coerceAtLeast(0)

internal fun gameDiagnosticsPosition(hardwareEnabled: Boolean, hardwarePosition: Int): Int =
    if (hardwareEnabled && hardwarePosition in listOf(0, 2)) 1 else 0

/** Both game overlays share the available width rather than overlap on handhelds. */
internal data class DiagnosticOverlaySizing(val widthDp: Int, val marginDp: Int)
internal fun diagnosticOverlaySizing(windowWidthDp: Int, paired: Boolean, preferredWidthDp: Int): DiagnosticOverlaySizing {
    val width = windowWidthDp.coerceAtLeast(1)
    val margin = if (width >= 680) 24 else 8
    val available = (width / (if (paired) 2 else 1) - 2 * margin).coerceAtLeast(1)
    return DiagnosticOverlaySizing(minOf(preferredWidthDp, available), margin)
}

/** The most actionable graph gets the first slot on shorter displays. */
internal enum class GameDiagnosticGraph { CORE, PACING, WSI, INTERVAL }
internal fun gameDiagnosticGraphs(heightDp: Int, pacingIssue: Boolean, wsiIssue: Boolean, intervalAvailable: Boolean): List<GameDiagnosticGraph> {
    val budget = when {
        heightDp < 540 -> 1
        heightDp < 800 -> 2
        else -> 4
    }
    return buildList {
        if (wsiIssue) add(GameDiagnosticGraph.WSI)
        if (pacingIssue) add(GameDiagnosticGraph.PACING)
        add(GameDiagnosticGraph.CORE)
        if (intervalAvailable) add(GameDiagnosticGraph.INTERVAL)
    }.take(budget)
}

internal fun performanceHeightBudget(windowHeight: Int, avoidBottom: Boolean): Int =
    (windowHeight - if (avoidBottom) (windowHeight / 3).coerceAtLeast(48) else 48).coerceAtLeast(1)

internal fun performanceDetailRows(heightBudget: Int, graph: Boolean): Int =
    ((heightBudget - if (graph) 250 else 160) / 17).coerceIn(0, 22)
