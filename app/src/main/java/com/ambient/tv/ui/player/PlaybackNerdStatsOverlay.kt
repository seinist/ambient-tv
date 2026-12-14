package com.ambient.tv.ui.player

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.player.backend.MpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcRuntimeStats

/** One labeled value in the live Stats-for-Nerds overlay. */
data class NerdStatsOverlayRow(
    val label: String,
    val value: String,
    val warn: Boolean = false,
    val metricId: String = "",
    val graphValue: Double? = null,
)

internal fun statsNerdRow(id: String, label: String, value: String, warn: Boolean = false, graphValue: Double? = null) =
    NerdStatsOverlayRow(label, value, warn, id, graphValue)

/** Compact sectioned model shared across Media3 / MPV / VLC overlay presentation. */
data class NerdStatsOverlayModel(
    val video: List<NerdStatsOverlayRow> = emptyList(),
    val audio: List<NerdStatsOverlayRow> = emptyList(),
    val system: List<NerdStatsOverlayRow> = emptyList(),
) {
    val isEmpty: Boolean get() = video.isEmpty() && audio.isEmpty() && system.isEmpty()
}

/** Localized field labels so builders stay unit-testable without Android resources. */
data class NerdStatsOverlayLabels(
    val video: String = "Video",
    val audio: String = "Audio",
    val videoDecoder: String = "Video decoder",
    val audioDecoder: String = "Audio decoder",
    val videoBitrate: String = "Video bitrate",
    val audioBitrate: String = "Audio bitrate",
    val surface: String = "Surface",
    val renderedFrames: String = "Rendered frames",
    val droppedFrames: String = "Dropped frames",
    val skippedFrames: String = "Skipped frames",
    val lostFrames: String = "Lost frames",
    val displayedFrames: String = "Displayed frames",
    val decoderDrops: String = "Decoder drops",
    val fps: String = "FPS",
    val hardwareDecode: String = "Hardware decode",
    val audioOutput: String = "Output plan",
    val bitstream: String = "Bitstream",
    val active: String = "Planned (unconfirmed)",
    val audioUnderruns: String = "Audio underruns",
    val lostAudioBuffers: String = "Lost audio buffers",
    val playedAudioBuffers: String = "Played audio buffers",
    val ao: String = "AO",
    val vo: String = "VO",
    val avSync: String = "A/V sync",
    val backend: String = "Backend",
    val bufferHealth: String = "Buffer health",
    val networkThroughput: String = "Network throughput",
    val cacheSpeed: String = "Cache speed",
    val displayRefresh: String = "Display refresh",
    val inputRead: String = "Input read",
    val modePassthrough: String = "Passthrough",
    val modeDtsCore: String = "DTS core",
    val modeLocalAc3: String = "Local AC3",
    val modePcm: String = "PCM",
    val videoFilters: String = "Video filters",
    val deinterlacer: String = "Deinterlacer",
    val upscaler: String = "Upscaler",
    val frameInterpolation: String = "Frame interpolation",
    val cadence: String = "Display cadence",
    val doubleRate: String = "Double frame rate",
    val pulldown: String = "3:2 pulldown",
    val switching: String = "switching…",
)

@Composable
fun rememberNerdStatsOverlayLabels(): NerdStatsOverlayLabels {
    val context = LocalContext.current
    return remember(context) { nerdStatsOverlayLabels(context) }
}

internal fun nerdStatsOverlayLabels(context: Context): NerdStatsOverlayLabels = NerdStatsOverlayLabels(
    video = context.getString(R.string.player_nerd_section_video),
    audio = context.getString(R.string.player_nerd_section_audio),
    videoDecoder = context.getString(R.string.player_nerd_video_decoder),
    audioDecoder = context.getString(R.string.player_nerd_audio_decoder),
    videoBitrate = context.getString(R.string.player_nerd_video_bitrate),
    audioBitrate = context.getString(R.string.player_nerd_audio_bitrate),
    surface = context.getString(R.string.player_nerd_surface),
    renderedFrames = context.getString(R.string.player_nerd_rendered_frames),
    droppedFrames = context.getString(R.string.player_nerd_dropped_frames),
    skippedFrames = context.getString(R.string.player_nerd_skipped_frames),
    lostFrames = context.getString(R.string.player_nerd_lost_frames),
    displayedFrames = context.getString(R.string.player_nerd_displayed_frames),
    decoderDrops = context.getString(R.string.player_nerd_decoder_drops),
    fps = context.getString(R.string.player_nerd_fps),
    hardwareDecode = context.getString(R.string.player_nerd_hardware_decode),
    audioOutput = context.getString(R.string.audio_route_output_plan),
    bitstream = context.getString(R.string.player_nerd_bitstream),
    active = context.getString(R.string.audio_route_bitstream_unconfirmed),
    audioUnderruns = context.getString(R.string.player_nerd_audio_underruns),
    lostAudioBuffers = context.getString(R.string.player_nerd_lost_audio_buffers),
    playedAudioBuffers = context.getString(R.string.player_nerd_played_audio_buffers),
    ao = context.getString(R.string.player_nerd_ao),
    vo = context.getString(R.string.player_nerd_vo),
    avSync = context.getString(R.string.player_nerd_av_sync),
    backend = context.getString(R.string.player_nerd_backend),
    bufferHealth = context.getString(R.string.player_nerd_buffer_health),
    networkThroughput = context.getString(R.string.player_nerd_network_throughput),
    cacheSpeed = context.getString(R.string.player_nerd_cache_speed),
    displayRefresh = context.getString(R.string.player_nerd_display_refresh),
    inputRead = context.getString(R.string.player_nerd_input_read),
    modePassthrough = context.getString(R.string.diag_mode_passthrough),
    modeDtsCore = context.getString(R.string.diag_mode_dts_core),
    modeLocalAc3 = context.getString(R.string.diag_mode_local_ac3),
    modePcm = context.getString(R.string.diag_mode_pcm),
    videoFilters = context.getString(R.string.player_nerd_video_filters),
    deinterlacer = context.getString(R.string.player_nerd_deinterlacer),
    upscaler = context.getString(R.string.player_nerd_upscaler),
    frameInterpolation = context.getString(R.string.player_nerd_frame_interpolation),
    cadence = context.getString(R.string.player_cadence),
    doubleRate = context.getString(R.string.player_cadence_double),
    pulldown = context.getString(R.string.player_cadence_pulldown),
    switching = context.getString(R.string.player_nerd_switching),
)

internal fun displayRefreshHz(context: Context): Double? =
    (context as? Activity)
        ?.let(ContextCompat::getDisplayOrDefault)
        ?.refreshRate
        ?.takeIf { it > 0f }
        ?.toDouble()


internal fun MutableList<NerdStatsOverlayRow>.addAppliedVideoRows(
    labels: NerdStatsOverlayLabels,
    applied: AppliedVideoProcessing,
) {
    add(statsNerdRow("videoFilters", labels.videoFilters, appliedStatValue(applied.videoFilters)))
    add(statsNerdRow("deinterlacer", labels.deinterlacer, appliedStatValue(applied.deinterlacer)))
    add(statsNerdRow("upscaler", labels.upscaler, appliedStatValue(applied.upscaler)))
    add(statsNerdRow("frameInterpolation", labels.frameInterpolation, appliedStatValue(applied.frameInterpolation)))
}

internal fun audioOutputModeLabel(labels: NerdStatsOverlayLabels, mode: AudioOutputMode?): String? = when (mode) {
    null -> null
    AudioOutputMode.PASSTHROUGH -> labels.modePassthrough
    AudioOutputMode.DTS_CORE -> labels.modeDtsCore
    AudioOutputMode.LOCAL_AC3 -> labels.modeLocalAc3
    AudioOutputMode.PCM -> labels.modePcm
}

/**
 * Pure builder for Media3 overlay rows. Kept free of Compose/resources so unit tests can
 * cover warn coloring and field selection without a player or Robolectric.
 */
internal fun buildMedia3NerdOverlayModel(
    stats: Media3NerdStats,
    labels: NerdStatsOverlayLabels = NerdStatsOverlayLabels(),
    videoSummary: String? = null,
    videoBitrateBitsPerSecond: Long? = null,
    audioSummary: String? = null,
    audioBitrateBitsPerSecond: Long? = null,
    audioOutputMode: AudioOutputMode? = null,
    displayRefreshHz: Double? = null,
    cadenceFps: Double? = null,
    applied: AppliedVideoProcessing = media3AppliedProcessing(
        effectsActive = false,
        scaler = null,
        stages = emptyList(),
    ),
): NerdStatsOverlayModel {
    val video = buildList {
        videoSummary?.takeIf { it.isNotBlank() }?.let {
            add(statsNerdRow("video", labels.video, it))
        }
        stats.videoDecoderName?.let {
            add(statsNerdRow("videoDecoder", labels.videoDecoder, it))
        }
        formatNerdBitrate(videoBitrateBitsPerSecond)?.let {
            add(statsNerdRow("videoBitrate", labels.videoBitrate, it, graphValue = (videoBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        stats.surfaceSize?.let {
            add(statsNerdRow("surface", labels.surface, it))
        }
        stats.renderedVideoFrames?.let {
            add(statsNerdRow("renderedFrames", labels.renderedFrames, it.toString()))
        }
        stats.droppedVideoFrames?.let { drops ->
            add(statsNerdRow("droppedFrames", labels.droppedFrames, drops.toString(), warn = drops > 0))
        }
        stats.skippedVideoFrames?.takeIf { it > 0 }?.let {
            add(statsNerdRow("skippedFrames", labels.skippedFrames, it.toString(), warn = true))
        }
        addAppliedVideoRows(labels, applied)
    }
    val audio = buildList {
        audioSummary?.takeIf { it.isNotBlank() }?.let {
            add(statsNerdRow("audio", labels.audio, it))
        }
        stats.audioDecoderName?.let {
            add(statsNerdRow("audioDecoder", labels.audioDecoder, it))
        }
        formatNerdBitrate(audioBitrateBitsPerSecond)?.let {
            add(statsNerdRow("audioBitrate", labels.audioBitrate, it, graphValue = (audioBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        audioOutputModeLabel(labels, audioOutputMode)?.let {
            add(statsNerdRow("audioOutput", labels.audioOutput, it))
        }
        if (audioOutputMode != null && audioOutputMode != AudioOutputMode.PCM) {
            add(statsNerdRow("bitstream", labels.bitstream, labels.active))
        }
        stats.audioUnderruns.takeIf { it > 0 }?.let {
            add(statsNerdRow("audioUnderruns", labels.audioUnderruns, it.toString(), warn = true))
        }
    }
    val system = buildList {
        // Until the new player reported a format the renderer is only expected, not running yet.
        add(statsNerdRow("backend", labels.backend, rendererTransitionValue("Media3",
            confirmed = videoSummary != null || audioSummary != null, labels.switching)))
        formatNerdDurationMs(stats.bufferDurationMs)?.let {
            add(statsNerdRow("bufferHealth", labels.bufferHealth, it, graphValue = (stats.bufferDurationMs)?.toDouble()?.div(1000.0)))
        }
        formatNerdBitrate(stats.bandwidthEstimateBitsPerSecond)?.let {
            add(statsNerdRow("networkThroughput", labels.networkThroughput, it, graphValue = (stats.bandwidthEstimateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        playbackCadenceLabel(cadenceFps, displayRefreshHz, labels.doubleRate, labels.pulldown)?.let {
            add(statsNerdRow("cadence", labels.cadence, it))
        }
        formatNerdHz(displayRefreshHz)?.let {
            add(statsNerdRow("displayRefresh", labels.displayRefresh, it))
        }
    }
    return NerdStatsOverlayModel(video = video, audio = audio, system = system)
}

/** mpv reported the opened stream (a codec), so its rows are values of the running renderer. */
internal fun mpvNerdStatsConfirmed(snapshot: MpvPlaybackSnapshot): Boolean =
    snapshot.videoCodec?.isNotBlank() == true || snapshot.audioCodec?.isNotBlank() == true

internal fun buildMpvNerdOverlayModel(
    snapshot: MpvPlaybackSnapshot,
    labels: NerdStatsOverlayLabels = NerdStatsOverlayLabels(),
    audioOutputMode: AudioOutputMode? = null,
    backendLabel: String = "MPV",
    displayRefreshHz: Double? = snapshot.displayFps,
): NerdStatsOverlayModel {
    val video = buildList {
        // The video line carries the source rate; the FPS row what leaves the filters (SVP).
        listOfNotNull(
            snapshot.videoSize,
            formatNerdFps(snapshot.containerFps ?: snapshot.fps.takeIf { it > 0.0 }),
            snapshot.videoCodec?.uppercase(),
        ).joinToString(" · ").takeIf { it.isNotBlank() }?.let {
            add(statsNerdRow("video", labels.video, it))
        }
        snapshot.decoder?.let {
            add(statsNerdRow("hardwareDecode", labels.hardwareDecode, it))
        }
        formatNerdBitrate(snapshot.videoBitrateBitsPerSecond)?.let {
            add(statsNerdRow("videoBitrate", labels.videoBitrate, it, graphValue = (snapshot.videoBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        formatNerdFpsChange(snapshot.containerFps, snapshot.fps.takeIf { it > 0.0 })?.let {
            add(statsNerdRow("fps", labels.fps, it))
        }
        snapshot.frameDropCount?.let { drops ->
            add(statsNerdRow("droppedFrames", labels.droppedFrames, drops.toString(), warn = drops > 0L))
        }
        snapshot.decoderFrameDropCount?.takeIf { it > 0L }?.let {
            add(statsNerdRow("decoderDrops", labels.decoderDrops, it.toString(), warn = true))
        }
        addAppliedVideoRows(labels, mpvAppliedProcessing(snapshot))
    }
    val audio = buildList {
        snapshot.audioCodec?.takeIf { it.isNotBlank() }?.let {
            add(statsNerdRow("audio", labels.audio, it.uppercase()))
        }
        formatNerdBitrate(snapshot.audioBitrateBitsPerSecond)?.let {
            add(statsNerdRow("audioBitrate", labels.audioBitrate, it, graphValue = (snapshot.audioBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        val outputFormat = snapshot.audioOutputFormat?.takeIf { it.isNotBlank() }
        outputFormat?.let { add(statsNerdRow("ao", labels.ao, it)) }
        audioOutputModeLabel(labels, audioOutputMode)?.let {
            add(statsNerdRow("audioOutput", labels.audioOutput, it))
        }
        // MPV's AO format is renderer evidence, not proof of receiver decoding.
        val encoded = outputFormat?.startsWith("spdif", ignoreCase = true)
        val plannedEncoded = audioOutputMode?.let { it != AudioOutputMode.PCM }
        if (encoded == true || plannedEncoded == true) {
            val value = when (encoded) {
                true -> requireNotNull(outputFormat).substringBefore(" · ")
                false -> labels.modePcm
                null -> labels.active
            }
            add(statsNerdRow("bitstream", labels.bitstream, value,
                warn = encoded != null && plannedEncoded != null && encoded != plannedEncoded))
        }
        formatNerdSeconds(snapshot.avSyncSeconds)?.let { sync ->
            val warn = snapshot.avSyncSeconds?.let { kotlin.math.abs(it) > 0.125 } == true
            add(statsNerdRow("avSync", labels.avSync, sync, warn = warn, graphValue = snapshot.avSyncSeconds?.let { kotlin.math.abs(it) * 1000.0 }))
        }
    }
    val system = buildList {
        add(statsNerdRow("backend", labels.backend, rendererTransitionValue(backendLabel,
            confirmed = mpvNerdStatsConfirmed(snapshot), labels.switching)))
        snapshot.videoOutput?.let {
            add(statsNerdRow("vo", labels.vo, it))
        }
        snapshot.accelerationFallback?.let { add(statsNerdRow("fallback", "Fallback", it, warn = true)) }
        snapshot.shieldSoftwareStatus?.let { add(statsNerdRow("decoderStatus", "Decoder", it, warn = true)) }
        formatNerdSeconds(snapshot.cacheDurationSeconds)?.let {
            add(statsNerdRow("bufferHealth", labels.bufferHealth, it, graphValue = snapshot.cacheDurationSeconds))
        }
        formatNerdByteRate(snapshot.cacheSpeedBytesPerSecond)?.let {
            add(statsNerdRow("cacheSpeed", labels.cacheSpeed, it, graphValue = (snapshot.cacheSpeedBytesPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        playbackCadenceLabel(playbackOverlayFps(snapshot.fps, snapshot.containerFps).takeIf { snapshot.svpStatus == null }, displayRefreshHz, labels.doubleRate, labels.pulldown)?.let {
            add(statsNerdRow("cadence", labels.cadence, it))
        }
        formatNerdHz(displayRefreshHz)?.let {
            add(statsNerdRow("displayRefresh", labels.displayRefresh, it))
        }
    }
    return NerdStatsOverlayModel(video = video, audio = audio, system = system)
}

internal fun buildVlcNerdOverlayModel(
    snapshot: VlcPlaybackSnapshot,
    labels: NerdStatsOverlayLabels = NerdStatsOverlayLabels(),
    audioCodec: String? = null,
    audioOutputMode: AudioOutputMode? = null,
    displayRefreshHz: Double? = null,
): NerdStatsOverlayModel {
    val stats: VlcRuntimeStats? = snapshot.runtimeStats
    val video = buildList {
        if (snapshot.hasVideo) {
            listOfNotNull(
                stats?.let { s ->
                    if (s.videoWidth != null && s.videoHeight != null) "${s.videoWidth}×${s.videoHeight}" else null
                },
                formatNerdFps(stats?.videoFps),
                stats?.videoCodec?.takeIf { it.isNotBlank() }?.uppercase(),
            ).joinToString(" · ").takeIf { it.isNotBlank() }?.let {
                add(statsNerdRow("video", labels.video, it))
            }
            formatNerdBitrate(stats?.videoBitrateBitsPerSecond)?.let {
                add(statsNerdRow("videoBitrate", labels.videoBitrate, it, graphValue = (stats?.videoBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
            }
            formatNerdFps(stats?.videoFps)?.let {
                add(statsNerdRow("fps", labels.fps, it))
            }
            stats?.displayedPictures?.let {
                add(statsNerdRow("displayedFrames", labels.displayedFrames, it.toString()))
            }
            stats?.lostPictures?.let { lost ->
                add(statsNerdRow("lostFrames", labels.lostFrames, lost.toString(), warn = lost > 0))
            }
        }
        addAppliedVideoRows(labels, vlcAppliedProcessing(snapshot))
    }
    val audio = buildList {
        (stats?.audioCodec ?: audioCodec)?.takeIf { it.isNotBlank() }?.let {
            add(statsNerdRow("audio", labels.audio, it.uppercase()))
        }
        formatNerdBitrate(stats?.audioBitrateBitsPerSecond)?.let {
            add(statsNerdRow("audioBitrate", labels.audioBitrate, it, graphValue = (stats?.audioBitrateBitsPerSecond)?.toDouble()?.div(1_000_000.0)))
        }
        audioOutputModeLabel(labels, audioOutputMode)?.let {
            add(statsNerdRow("audioOutput", labels.audioOutput, it))
        }
        if (audioOutputMode != null && audioOutputMode != AudioOutputMode.PCM) {
            add(statsNerdRow("bitstream", labels.bitstream, labels.active))
        }
        stats?.lostAudioBuffers?.takeIf { it > 0 }?.let {
            add(statsNerdRow("lostAudioBuffers", labels.lostAudioBuffers, it.toString(), warn = true))
        }
        stats?.playedAudioBuffers?.let {
            add(statsNerdRow("playedAudioBuffers", labels.playedAudioBuffers, it.toString()))
        }
    }
    val system = buildList {
        add(statsNerdRow("backend", labels.backend, rendererTransitionValue("VLC",
            confirmed = stats != null, labels.switching)))
        snapshot.videoOutput?.let { add(statsNerdRow("vo", labels.vo, it)) }
        snapshot.accelerationFallback?.let { add(statsNerdRow("fallback", "Fallback", it, warn = true)) }
        playbackCadenceLabel(stats?.videoFps.takeIf { snapshot.hasVideo && snapshot.svpStatus == null }, displayRefreshHz, labels.doubleRate, labels.pulldown)?.let {
            add(statsNerdRow("cadence", labels.cadence, it))
        }
        formatNerdBytes(stats?.readBytes)?.let {
            add(statsNerdRow("inputRead", labels.inputRead, it, graphValue = (stats?.readBytes)?.toDouble()?.div(1_000_000.0)))
        }
        formatNerdHz(displayRefreshHz)?.let {
            add(statsNerdRow("displayRefresh", labels.displayRefresh, it))
        }
    }
    return NerdStatsOverlayModel(video = video, audio = audio, system = system)
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun rememberMedia3NerdOverlayModel(
    player: ExoPlayer,
    stats: Media3NerdStats,
    enabled: Boolean,
    audioOutputMode: AudioOutputMode? = null,
): NerdStatsOverlayModel? {
    if (!enabled) return null
    val context = LocalContext.current
    val labels = rememberNerdStatsOverlayLabels()
    val videoFormat = player.videoFormat
    val audioFormat = player.audioFormat
    val videoSummary = videoFormat?.let { format ->
        listOfNotNull(
            if (format.width > 0 && format.height > 0) "${format.width}×${format.height}" else null,
            format.frameRate.takeIf { it > 0f }?.let { formatNerdFps(it.toDouble()) },
            format.sampleMimeType?.substringAfter('/')?.uppercase(),
        ).joinToString(" · ").takeIf { it.isNotBlank() }
    }
    val audioSummary = audioFormat?.let { format ->
        listOfNotNull(
            format.sampleMimeType?.substringAfter('/')?.uppercase(),
            format.channelCount.takeIf { it > 0 }?.let { "${it}ch" },
            format.sampleRate.takeIf { it > 0 }?.let { "%.1f kHz".format(java.util.Locale.US, it / 1000.0) },
        ).joinToString(" · ").takeIf { it.isNotBlank() }
    }
    val refresh = rememberDisplayRefreshHz()
    val applied = Media3ImageProcessing.peekApplied(player)
    return remember(
        stats,
        videoSummary,
        audioSummary,
        videoFormat?.bitrate,
        audioFormat?.bitrate,
        audioOutputMode,
        refresh,
        labels,
        applied,
    ) {
        buildMedia3NerdOverlayModel(
            stats = stats,
            labels = labels,
            videoSummary = videoSummary,
            videoBitrateBitsPerSecond = videoFormat?.bitrate?.takeIf { it > 0 }?.toLong(),
            audioSummary = audioSummary,
            audioBitrateBitsPerSecond = audioFormat?.bitrate?.takeIf { it > 0 }?.toLong(),
            audioOutputMode = audioOutputMode,
            displayRefreshHz = refresh,
            cadenceFps = videoFormat?.frameRate?.toDouble(),
            applied = applied,
        )
    }
}

@Composable
fun rememberMpvNerdOverlayModel(
    snapshot: MpvPlaybackSnapshot,
    enabled: Boolean,
    audioOutputMode: AudioOutputMode? = null,
    backendLabel: String = "MPV",
): NerdStatsOverlayModel? {
    if (!enabled) return null
    val labels = rememberNerdStatsOverlayLabels()
    val refresh = rememberDisplayRefreshHz() ?: snapshot.displayFps
    return remember(snapshot, audioOutputMode, backendLabel, labels, refresh) {
        buildMpvNerdOverlayModel(snapshot, labels, audioOutputMode, backendLabel, refresh)
    }
}

@Composable
fun rememberVlcNerdOverlayModel(
    snapshot: VlcPlaybackSnapshot,
    enabled: Boolean,
    audioCodec: String? = null,
    audioOutputMode: AudioOutputMode? = null,
): NerdStatsOverlayModel? {
    if (!enabled) return null
    val context = LocalContext.current
    val labels = rememberNerdStatsOverlayLabels()
    val refresh = rememberDisplayRefreshHz()
    return remember(snapshot, audioCodec, audioOutputMode, refresh, labels) {
        buildVlcNerdOverlayModel(snapshot, labels, audioCodec, audioOutputMode, refresh)
    }
}

/**
 * Kodi-like live Stats-for-Nerds overlay. Non-focusable and non-interactive so OSD / panels
 * keep D-pad and pointer ownership. Stays visible while [enabled] even if settings panels are open
 *. [NERD_STATS_OVERLAY_Z_INDEX] keeps it above the OSD scrim; the settings panel uses a
 * higher z-index so the panel is not covered by these stats.
 */
/** Above the video and OSD scrim, below [PLAYER_SETTINGS_PANEL_Z_INDEX]. */
internal const val NERD_STATS_OVERLAY_Z_INDEX = 20f

/** Settings / side panel, above [NERD_STATS_OVERLAY_Z_INDEX]. */
internal const val PLAYER_SETTINGS_PANEL_Z_INDEX = 30f

@Composable
fun BoxScope.PlaybackNerdStatsOverlay(
    enabled: Boolean,
    model: NerdStatsOverlayModel?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.TopStart,
    audioConversion: String? = null,
    audioRoute: String? = null,
    /** What the user set for picture and sound ([rememberNerdSettingRows]), after the engine's values. */
    settingRows: Pair<List<NerdStatsOverlayRow>, List<NerdStatsOverlayRow>> = emptyList<NerdStatsOverlayRow>() to emptyList(),
) {
    // The details dialog over the picture hides the stats until it is closed.
    if (!enabled || model == null || model.isEmpty || playerDetailsOpen()) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val selection = statisticsCardSelection(prefs, StatisticsCardKind.NERDS)
    fun visible(rows: List<NerdStatsOverlayRow>) = rows.filter { selection.shows(it.metricId) || (it.warn && selection.level != 4) }
    val videoRows = visible(model.video + settingRows.first)
    val audioRows = visible(model.audio + listOfNotNull(
        audioRoute?.let { statsNerdRow("audioRoute", stringResource(R.string.audio_route_output), it) },
        audioConversion?.let { statsNerdRow("audioConversion", stringResource(R.string.audio_conversion_location), it) },
    ) + settingRows.second)
    val systemRows = visible(model.system)
    val series = rememberStatisticsGraphSeries(prefs, StatisticsCardKind.NERDS, BackgroundPlaybackSession.activeHandle()) {
        (model.video + model.audio + model.system).mapNotNull { row ->
            val unit = when (row.metricId) {
                "videoBitrate", "audioBitrate", "networkThroughput" -> "Mbit/s"
                "cacheSpeed" -> "MB/s"
                "inputRead" -> "MB"
                "bufferHealth" -> "s"
                "avSync" -> "ms"
                else -> return@mapNotNull null
            }
            val title = when (row.metricId) {
                "avSync" -> stringResource(R.string.statistics_graph_av_offset)
                "inputRead" -> stringResource(R.string.statistics_graph_input_total)
                else -> row.label
            }
            StatisticsGraphValue(row.metricId, title = title, unit = unit, value = row.graphValue,
                issue = row.warn || (row.metricId == "bufferHealth" && row.graphValue?.let { it < 0.5 } == true),
                estimated = row.metricId == "networkThroughput")
        }
    }
    if (videoRows.isEmpty() && audioRows.isEmpty() && systemRows.isEmpty() && series.isEmpty()) return
    val placement = rememberStatisticsCardPlacement(StatisticsCardKind.NERDS, prefs.statisticsCardPosition("nerds"))
    val allRows = videoRows.map { R.string.player_nerd_section_video to it } +
        audioRows.map { R.string.player_nerd_section_audio to it } +
        systemRows.map { R.string.player_nerd_section_system to it }
    StatisticsPagedColumn(
        maxHeight = placement.maxHeight, visible = placement.position != null,
        modifier = modifier
            .align(androidx.compose.ui.AbsoluteAlignment.TopLeft)
            .zIndex(NERD_STATS_OVERLAY_Z_INDEX)
            .then(placement.modifier())
            .widthIn(max = 340.dp)
            .focusProperties { canFocus = false }
            .focusable(false)
            .clearAndSetSemantics { }
            .statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined),
    ) {
        StatisticsCardTitle(StatisticsCardKind.NERDS)
        allRows.forEach { (section, row) ->
            NerdOverlaySection(stringResource(section), listOf(row))
        }
        StatisticsAdditionalGraphs(series, StatisticsCardKind.NERDS, placement)
    }
}

@Composable
private fun NerdOverlaySection(title: String, rows: List<NerdStatsOverlayRow>) {
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title.uppercase(),
            color = Color(0xFF7EC8FF),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 2.dp),
        )
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = row.label,
                    color = Color.White.copy(alpha = 0.70f),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 130.dp),
                )
                Text(
                    text = row.value,
                    color = if (row.warn) com.ambient.tv.ui.common.AppStatusColors.warning else Color.White.copy(alpha = 0.95f),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (row.warn) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
