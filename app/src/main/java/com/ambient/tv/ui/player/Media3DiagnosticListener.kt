package com.ambient.tv.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import com.ambient.tv.diagnostics.DiagnosticLevel
import com.ambient.tv.diagnostics.DiagnosticLog

/**
 * Media3 decoder, format, drop and underrun events for the detailed log. Attached only when the
 * detailed log is on at player creation; it only writes log lines.
 */
@OptIn(UnstableApi::class)
internal class Media3DiagnosticListener : AnalyticsListener {
    private fun log(priority: Int, message: String) = DiagnosticLog.log(priority, "media3", message)

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) =
        log(DiagnosticLevel.INFO, "state=${when (state) { 1 -> "idle"; 2 -> "buffering"; 3 -> "ready"; 4 -> "ended"; else -> "$state" }} position_ms=${eventTime.currentPlaybackPositionMs}")

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        log(DiagnosticLevel.INFO, "video decoder=$decoderName init_ms=$initializationDurationMs")

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        log(DiagnosticLevel.INFO, "audio decoder=$decoderName init_ms=$initializationDurationMs")

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) =
        log(DiagnosticLevel.INFO, "video format ${media3FormatSummary(format)} reuse=${decoderReuseEvaluation?.result ?: "-"}")

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) =
        log(DiagnosticLevel.INFO, "audio format ${media3FormatSummary(format)} channels=${format.channelCount} rate=${format.sampleRate}")

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
        log(DiagnosticLevel.WARN, "dropped_frames=$droppedFrames in_ms=$elapsedMs")

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        log(DiagnosticLevel.WARN, "audio underrun buffer_ms=$bufferSizeMs since_feed_ms=$elapsedSinceLastFeedMs")

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
        log(DiagnosticLevel.INFO, "audio track encoding=${audioTrackConfig.encoding} rate=${audioTrackConfig.sampleRate} " +
            "channel_mask=${audioTrackConfig.channelConfig} offload=${audioTrackConfig.offload} tunneling=${audioTrackConfig.tunneling} buffer=${audioTrackConfig.bufferSize}")

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) =
        log(DiagnosticLevel.WARN, "audio sink error ${audioSinkError.javaClass.simpleName}: ${audioSinkError.message}")

    override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) =
        log(DiagnosticLevel.WARN, "audio codec error ${audioCodecError.javaClass.simpleName}: ${audioCodecError.message}")

    override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) =
        log(DiagnosticLevel.WARN, "video codec error ${videoCodecError.javaClass.simpleName}: ${videoCodecError.message}")

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) =
        log(DiagnosticLevel.INFO, "first frame output=${output.javaClass.simpleName}")

    override fun onSurfaceSizeChanged(eventTime: AnalyticsListener.EventTime, width: Int, height: Int) =
        log(DiagnosticLevel.INFO, "surface ${width}x$height")

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) =
        log(DiagnosticLevel.ERROR, "player error ${error.errorCodeName}: ${error.message}")
}

/** Codec, size, rate and bitrate without track ids or URLs. */
internal fun media3FormatSummary(format: Format): String = buildString {
    append("mime=").append(format.sampleMimeType ?: "-")
    format.codecs?.let { append(" codecs=").append(it) }
    if (format.width > 0 && format.height > 0) append(" size=").append(format.width).append('x').append(format.height)
    if (format.frameRate > 0f) append(" fps=").append(String.format(java.util.Locale.ROOT, "%.3f", format.frameRate))
    if (format.bitrate > 0) append(" bitrate=").append(format.bitrate)
}
