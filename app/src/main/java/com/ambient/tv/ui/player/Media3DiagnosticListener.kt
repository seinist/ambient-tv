package com.ambient.tv.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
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

/** Codec, size, rate, bitrate and signalled color metadata without track ids or URLs. */
internal fun media3FormatSummary(format: Format): String = buildString {
    append("mime=").append(format.sampleMimeType ?: "-")
    format.codecs?.let { append(" codecs=").append(it) }
    if (format.width > 0 && format.height > 0) append(" size=").append(format.width).append('x').append(format.height)
    if (format.frameRate > 0f) append(" fps=").append(String.format(java.util.Locale.ROOT, "%.3f", format.frameRate))
    if (format.bitrate > 0) append(" bitrate=").append(format.bitrate)
    format.colorInfo?.let { append(" ").append(media3ColorSummary(it)) }
}


/** Source metadata only. Never infer full-range SDR for an unspecified format. */
@OptIn(UnstableApi::class)
internal fun media3ColorSummary(color: ColorInfo): String = buildString {
    fun label(value: Int, vararg names: Pair<Int, String>): String =
        names.firstOrNull { it.first == value }?.second ?: if (value == Format.NO_VALUE) "unknown" else value.toString()
    append("color_space=").append(label(color.colorSpace, C.COLOR_SPACE_BT601 to "BT601",
        C.COLOR_SPACE_BT709 to "BT709", C.COLOR_SPACE_BT2020 to "BT2020"))
    append(" range=").append(label(color.colorRange, C.COLOR_RANGE_LIMITED to "limited",
        C.COLOR_RANGE_FULL to "full"))
    append(" transfer=").append(label(color.colorTransfer, C.COLOR_TRANSFER_SDR to "SDR",
        C.COLOR_TRANSFER_ST2084 to "PQ", C.COLOR_TRANSFER_HLG to "HLG",
        C.COLOR_TRANSFER_SRGB to "sRGB", C.COLOR_TRANSFER_GAMMA_2_2 to "gamma2.2"))
    if (color.lumaBitdepth > 0) append(" luma_bits=").append(color.lumaBitdepth)
    if (color.chromaBitdepth > 0) append(" chroma_bits=").append(color.chromaBitdepth)
}

/** The codec's reported output is not necessarily the same as the container's color metadata. */
internal fun media3CodecOutputSummary(format: android.media.MediaFormat): String = buildString {
    val keys = listOf(android.media.MediaFormat.KEY_WIDTH, android.media.MediaFormat.KEY_HEIGHT,
        android.media.MediaFormat.KEY_COLOR_STANDARD, android.media.MediaFormat.KEY_COLOR_RANGE,
        android.media.MediaFormat.KEY_COLOR_TRANSFER, "crop-left", "crop-top", "crop-right", "crop-bottom")
    val values = keys.mapNotNull { key ->
        runCatching { if (format.containsKey(key)) "$key=${format.getInteger(key)}" else null }.getOrNull()
    }
    append(values.joinToString(" "))
}
