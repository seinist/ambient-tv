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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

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
    /** MPV: SVP state, its engine's busy share (%) and the renderer's GPU time per frame. */
    val svp: com.ambient.tv.ui.player.backend.SvpState? = null,
    val svpEngineShare: Double? = null,
    /** MPV: motion search per source picture (ms), the time a source picture may take, and the profile state. */
    val svpSearchMs: Double? = null,
    val svpFrameMs: Double? = null,
    val svpSimplified: Boolean = false,
    val renderGpuMs: Double? = null,
    val renderBudgetMs: Double? = null,
)

/** Backend methods belong on the player/main looper. Hardware IO is collected separately. */
@Composable
internal fun rememberMediaPerformance(
    handle: PlaybackHandle?,
    level: Int,
    hasVideo: Boolean,
    interval: Long,
    demand: MediaPerformanceDemand = mediaPerformanceDemand(level, hasVideo, true) { true },
    session: PlaybackDiagnosticsScope?,
): MediaPerformanceReading? {
    if (handle == null || session == null || !session.canSample || !demand.hasMetrics) return null
    val frameSource = rememberSharedFrameDropSource()
    val media3 = handle as? Media3PlaybackHandle
    // Event-only consumers do not start the full Nerd Stats polling loop.
    val stats = if (media3 != null && demand.media3Events) rememberMedia3NerdStats(media3.player, false) else null
    val currentStats by rememberUpdatedState(stats)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var reading by remember(handle, demand, session, hasVideo) { mutableStateOf<MediaPerformanceReading?>(null) }
    LaunchedEffect(handle, demand, session, hasVideo, interval, frameSource, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            reading = null
            val resumedAt = android.os.SystemClock.elapsedRealtime()
            var previous: FrameDropReading? = null
            try {
                while (isActive && session.isCurrentRenderer(handle)) {
                    reading = runCatching {
                        readOwnedPlaybackSample({ session.isCurrentRenderer(handle) }, handle::reopenGeneration) {
                            val current = if (demand.frameCounters) frameSource.read(handle)
                                .takeIf { it.realtimeMs >= resumedAt } else null
                            // Only the opt-in display accepts the configured longer sample interval.
                            val frame = if (demand.frameWindow) current?.let {
                                frameDropWindow(previous, it, maxElapsedMs = interval + 750L)
                            } else null
                            previous = current
                            val audio = if (demand.shows("audioCodec") || demand.shows("audioBitrate"))
                                frameSource.readAudio(handle, demand.shows("audioCodec"), demand.shows("audioBitrate"))
                            else null
                            when (handle) {
                                is Media3PlaybackHandle -> {
                                    val s = currentStats
                                    MediaPerformanceReading(frame = frame,
                                        decoder = if (demand.shows("decoder")) {
                                            if (hasVideo) s?.videoDecoderName ?: s?.audioDecoderName else s?.audioDecoderName
                                        } else null,
                                        sourceFps = if (demand.shows("source")) handle.player.videoFormat?.frameRate?.toDouble()?.takeIf { it > 0 } else null,
                                        bufferMs = if (demand.shows("buffer")) handle.player.totalBufferedDuration.takeIf { it >= 0L } else null,
                                        bandwidthEstimate = s?.bandwidthEstimateBitsPerSecond.takeIf { demand.shows("bandwidth") },
                                        dropped = current?.dropped.takeIf { demand.shows("dropped") },
                                        audioUnderruns = s?.audioUnderruns?.toLong().takeIf { demand.shows("underruns") },
                                        averageProcessingOffsetUs = if (demand.shows("processing"))
                                            handle.readUiVideoCounters()?.counters?.averageProcessingOffsetUs else null,
                                        audioCodec = audio?.codec, audioBitrate = audio?.bitrate)
                                }
                                is MpvPlaybackController -> MediaPerformanceReading(frame = frame,
                                    decoder = if (hasVideo && demand.shows("decoder")) handle.decoder() else null,
                                    sourceFps = if (demand.shows("source")) handle.containerFps() else null,
                                    bufferMs = if (demand.shows("buffer")) handle.cacheDurationSeconds()?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() } else null,
                                    cacheBytesPerSecond = if (demand.shows("cache")) handle.cacheSpeedBytesPerSecond() else null,
                                    dropped = current?.dropped.takeIf { demand.shows("dropped") },
                                    avSyncSeconds = if (demand.shows("avSync")) handle.avSyncSeconds() else null,
                                    audioCodec = audio?.codec, audioBitrate = audio?.bitrate,
                                    svp = if (demand.shows("svp")) handle.svpState() else null,
                                    svpEngineShare = if (demand.shows("svp")) handle.svpEngineShare() else null,
                                    svpSearchMs = if (demand.shows("svp")) handle.svpSearchMsPerPicture() else null,
                                    svpFrameMs = if (demand.shows("svp")) handle.svpSourceFrameMs() else null,
                                    svpSimplified = demand.shows("svp") && handle.svpProfileSimplified(),
                                    renderGpuMs = if (demand.shows("renderGpu")) handle.renderGpuMsPerFrame() else null,
                                    renderBudgetMs = if (demand.shows("renderGpu"))
                                        handle.targetVideoFps()?.takeIf { it > 0.0 }?.let { 1000.0 / it } else null)
                                is VlcPlaybackController -> {
                                    val needSource = demand.shows("source") && current == null
                                    val needLostAudio = demand.shows("lostAudio")
                                    val s = if (needSource || needLostAudio)
                                        handle.performanceStats(sourceFps = needSource, lostAudio = needLostAudio) else null
                                    MediaPerformanceReading(frame = frame,
                                        sourceFps = if (demand.shows("source")) {
                                            if (current != null) current.sourceFps else s?.videoFps
                                        } else null,
                                        dropped = current?.dropped.takeIf { demand.shows("dropped") },
                                        lostAudioBuffers = s?.lostAudioBuffers?.toLong(),
                                        audioCodec = audio?.codec, audioBitrate = audio?.bitrate)
                                }
                                else -> null
                            }
                        }
                    }.getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        null
                    }
                    if (!session.isCurrentRenderer(handle)) break
                    if (reading == null) previous = null
                    delay(interval)
                }
            } finally { reading = null }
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
            if (level >= 1 && visible("target")) frame.targetFps?.let { PerformanceLine(stringResource(R.string.performance_media_target_fps),
                com.ambient.tv.ui.player.frameTargetLabel(formatFrameTargetFps(it), frame.smoothing, stringResource(R.string.mpv_smoothing))) }
        }
    }
    if (level < 1) return
    if (hasVideo && visible("dropped")) reading.dropped?.let { PerformanceLine(stringResource(R.string.performance_media_dropped), it.toString()) }
    if (visible("buffer")) formatNerdDurationMs(reading.bufferMs)?.let { PerformanceLine(stringResource(R.string.performance_media_buffer), it) }
    if (hasVideo && visible("svp")) reading.svp?.let { svp ->
        val status = when {
            svp.active -> stringResource(R.string.performance_svp_running)
            svp.reason == com.ambient.tv.ui.player.backend.SvpInactiveReason.STARTING -> stringResource(R.string.performance_svp_starting)
            svp.reason == com.ambient.tv.ui.player.backend.SvpInactiveReason.OVERLOAD -> stringResource(R.string.performance_svp_overload)
            else -> stringResource(R.string.performance_svp_inactive)
        }
        val note = when {
            reading.svpSimplified -> stringResource(R.string.performance_svp_simplified)
            svp.custom && com.ambient.tv.ui.player.backend.svpSearchTooHeavy(reading.svpSearchMs, reading.svpFrameMs) ->
                stringResource(R.string.performance_svp_too_heavy)
            else -> null
        }
        PerformanceLine(stringResource(R.string.performance_media_svp), formatSvpLoad(status, reading.svpEngineShare,
            reading.svpSearchMs, reading.svpFrameMs, stringResource(R.string.performance_svp_search), note))
    }
    if (hasVideo && visible("renderGpu")) formatRenderGpu(reading.renderGpuMs, reading.renderBudgetMs)?.let {
        PerformanceLine(stringResource(R.string.performance_media_render_gpu), it)
    }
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

/** "läuft · Engine 46 %": the engine gives up above about 85 % of the time. */
internal fun formatSvpLoad(status: String, engineShare: Double?, searchMs: Double? = null, frameMs: Double? = null,
                           searchLabel: String = "Search", note: String? = null): String = buildString {
    append(status)
    engineShare?.let { append(String.format(java.util.Locale.getDefault(), " · Engine %.0f %%", it)) }
    // Motion search per source picture against the time one picture may take: "Search 112 / 42 ms".
    searchMs?.takeIf { it.isFinite() && it >= 0.0 }?.let { search ->
        append(" · ").append(searchLabel).append(' ')
        append(frameMs?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { String.format(java.util.Locale.getDefault(), "%.0f / %.0f ms", search, it) }
            ?: String.format(java.util.Locale.getDefault(), "%.0f ms", search))
    }
    note?.let { append(" · ").append(it) }
}

/** "16.5 / 16.7 ms": renderer GPU time per frame against the time one output frame may take. */
internal fun formatRenderGpu(gpuMs: Double?, budgetMs: Double?): String? {
    val gpu = gpuMs?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val budget = budgetMs?.takeIf { it.isFinite() && it > 0.0 }
    return if (budget == null) String.format(java.util.Locale.getDefault(), "%.1f ms", gpu)
    else String.format(java.util.Locale.getDefault(), "%.1f / %.1f ms", gpu, budget)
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
