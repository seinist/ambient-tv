@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.performance.rememberPlaybackDiagnosticsScope
import com.ambient.tv.ui.performance.isCurrentRenderer
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** What the running engine actually decodes: sources without server metadata (Telegram). */
internal data class SessionFormat(
    val renderer: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val dimensions: String? = null,
    val hdrLabel: String? = null,
    val fps: Double? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioSession: AudioSession? = null,
    val svp: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** MPV smoothing running: (source, presented rates). */
    val smoothing: Pair<Double, Double>? = null,
) {
    val hasVideo: Boolean get() = width != null || dimensions != null || videoCodec != null
}

private fun Media3PlaybackHandle.format(): SessionFormat {
    val video = player.videoFormat
    val audio = player.audioFormat
    return SessionFormat(
        renderer = "Media3",
        width = video?.width?.takeIf { it > 0 },
        height = video?.height?.takeIf { it > 0 },
        hdrLabel = HdrSupport.sourceStandard(video)?.label,
        fps = video?.frameRate?.takeIf { it > 0f }?.toDouble(),
        videoCodec = video?.let { it.codecs ?: it.sampleMimeType },
        audioCodec = audio?.let { it.codecs ?: it.sampleMimeType },
        audioChannels = audio?.channelCount?.takeIf { it > 0 },
        audioSession = Media3AudioProcessing.session(player),
    )
}

/** Read off the main thread for MPV (its accessors may block briefly). */
private fun MpvPlaybackController.format() = SessionFormat(
    renderer = "MPV",
    dimensions = videoSize(),
    fps = containerFps(),
    videoCodec = videoCodec(),
    audioCodec = audioCodec(),
    audioSession = audioSession,
    svp = svpState(),
    smoothing = smoothingChipRates(),
)

/** LibVLC's current tracks; counters are skipped, only the format is needed. */
private fun VlcPlaybackController.format(): SessionFormat {
    val stats = runtimeStats(includeCounters = false)
    return SessionFormat(
        renderer = "VLC",
        width = stats?.videoWidth?.takeIf { it > 0 },
        height = stats?.videoHeight?.takeIf { it > 0 },
        fps = stats?.videoFps?.takeIf { it > 0.0 },
        videoCodec = stats?.videoCodec,
        audioCodec = stats?.audioCodec,
        audioChannels = stats?.audioChannels?.takeIf { it > 0 },
        audioSession = audioSession,
        svp = svpState(),
    )
}

/** Polls the active engine while shown; empty until it knows its tracks. */
@Composable
internal fun rememberSessionFormat(sourceIdentity: String): SessionFormat {
    val session = rememberPlaybackDiagnosticsScope()
    val handle = BackgroundPlaybackSession.activeHandle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var format by remember(sourceIdentity, session, handle) { mutableStateOf(SessionFormat()) }
    LaunchedEffect(sourceIdentity, session, handle, lifecycle) {
        if (handle == null || !session.canSample) return@LaunchedEffect
        fun current(): Boolean {
            val metadata = BackgroundPlaybackSession.snapshot.value.metadata
            return metadata?.source == "telegram" && metadata.mediaId == sourceIdentity &&
                session.isCurrentRenderer(handle)
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            format = SessionFormat()
            try {
                while (isActive && current()) {
                    val generation = handle.reopenGeneration()
                    val reading = when (handle) {
                        is Media3PlaybackHandle -> handle.format()
                        is MpvPlaybackController -> withContext(Dispatchers.IO) { handle.format() }
                        is VlcPlaybackController -> withContext(Dispatchers.IO) { handle.format() }
                        else -> SessionFormat()
                    }
                    if (!current()) break
                    format = if (generation == handle.reopenGeneration()) reading else SessionFormat()
                    delay(1_000)
                }
            } finally {
                format = SessionFormat()
            }
        }
    }
    return format
}

/** Renderer, resolution, HDR, frame rate and codecs, like the Plex/Jellyfin player. */
@Composable
internal fun SessionFormatBadges(format: SessionFormat) {
    // An empty format is also the ownership-retirement state, not an audio-only renderer.
    val renderer = format.renderer ?: return
    MetaBadge(renderer)
    PlayerVideoBadges(
        dimensions = format.dimensions,
        width = format.width,
        height = format.height,
        hdrLabel = format.hdrLabel,
        hasVideo = format.hasVideo,
    )
    PlaybackRateBadge(hasVideo = format.hasVideo, nominalFps = format.fps, svp = format.svp, smoothing = format.smoothing)
    format.videoCodec?.takeIf(String::isNotBlank)?.let { MetaBadge(playerCodecLabel(it)) }
    format.audioCodec?.takeIf(String::isNotBlank)?.let { codec ->
        MetaBadge(listOfNotNull(playerCodecLabel(codec), format.audioChannels?.let(::audioChannelLabel))
            .joinToString(" "))
    }
    audioOutputBadge(format.audioSession)?.let { MetaBadge(it) }
}
