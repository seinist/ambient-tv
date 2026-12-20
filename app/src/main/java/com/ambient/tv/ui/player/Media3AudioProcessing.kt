@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.ambient.tv.ui.player

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer
import java.util.WeakHashMap
import java.lang.ref.WeakReference

object Media3AudioProcessing {
    private val sessions = WeakHashMap<ExoPlayer, AudioSession>()
    private val listeners = WeakHashMap<ExoPlayer, Player.Listener>()
    private val restartCancels = WeakHashMap<ExoPlayer, () -> Unit>()
    private const val AUDIO_RECONFIGURE_COALESCE_MS = 100L
    fun session(player: ExoPlayer): AudioSession? = sessions[player]

    fun attach(player: ExoPlayer, session: AudioSession, context: Context) {
        sessions[player] = session
        val playerRef = WeakReference(player)
        val restartHandler = Handler(player.applicationLooper)
        var restartTask: Runnable? = null
        fun cancelRestart() {
            restartTask?.let(restartHandler::removeCallbacks)
            restartTask = null
        }
        restartCancels.remove(player)?.invoke()
        restartCancels[player] = ::cancelRestart
        fun reconfigureNow(reason: String) {
            val target = playerRef.get() ?: return
            if (sessions[target] !== session || target.mediaItemCount == 0) return
            // Still waiting for the previous MPV/VLC player to close: nothing is open yet, and
            // previousReleaseSettled() prepares with the new route/options. Opening here would
            // start the stream while the old player still holds the audio output.
            if (!media3AudioRestartNow(Media3PlaybackHandle.forPlayer(target)?.waitingForPreviousRelease == true)) {
                com.ambient.tv.diagnostics.CrashBreadcrumbs.add("media3", "audio $reason restart deferred until previous player released")
                return
            }
            // An unprepared or completed item does not own active audio output. The next
            // prepare will configure the sink with the latest settings without reopening now.
            if (target.playbackState == Player.STATE_IDLE || target.playbackState == Player.STATE_ENDED) return
            val playing = target.playWhenReady
            val index = target.currentMediaItemIndex
            val position = target.currentPosition
            val live = target.isCurrentMediaItemLive
            target.stop()
            // Timeshift: continue where the viewer is instead of jumping to the thin live edge.
            if (!target.reopenTimeshiftKeepingPosition("media3-audio-$reason")) {
                if (live) target.seekToDefaultPosition(index) else target.seekTo(index, position)
            }
            target.prepare()
            target.playWhenReady = playing
        }
        fun reconfigure(reason: String) {
            // HDMI/AudioTrack and profile callbacks can arrive as a burst; perform a single
            // reopen with the latest options and capture the user's current transport intent.
            cancelRestart()
            val task = Runnable {
                restartTask = null
                reconfigureNow(reason)
            }
            restartTask = task
            restartHandler.postDelayed(task, AUDIO_RECONFIGURE_COALESCE_MS)
        }
        session.apply = update@ { old, next ->
            val target = playerRef.get() ?: return@update
            if (session.bitstreamPermitted) target.setPlaybackSpeed(1f)
            if (requiresAudioReconfiguration(old, next, session.sourcePassthrough)) reconfigure("options")
        }
        session.routeChanged = { _, _ -> reconfigure("route") }
        val listener = object : Player.Listener {
            private var lastItem = player.currentMediaItem
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                val previous = lastItem
                lastItem = mediaItem
                if (previous != null && previous != mediaItem) session.resetAudioSource()
            }

            override fun onTracksChanged(tracks: Tracks) {
                val format = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.firstNotNullOfOrNull { group ->
                    (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
                } ?: playerRef.get()?.audioFormat ?: tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }?.getTrackFormat(0)
                // Unsupported tracks are never selected. Keep their source codec/channels so
                // local recovery and diagnostics can distinguish E-AC-3 from a silent file.
                if (format != null) session.selectAudioStream(com.ambient.tv.ui.player.audio.media3AudioStreamKey(format))
                session.sourceCodec = format?.let { codecKey(it.sampleMimeType) ?: normalizeSourceCodec(it.codecs) ?: it.sampleMimeType }
                session.sourceChannels = format?.channelCount?.takeIf { it > 0 }
                if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                    session.updateAudioOnly(tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO })
                }
                session.logPlanIfChanged()
            }
        }
        listeners[player] = listener
        player.addListener(listener)
        listener.onTracksChanged(player.currentTracks)
        session.startRouteMonitoring(context)
    }

    fun release(player: ExoPlayer) {
        restartCancels.remove(player)?.invoke()
        listeners.remove(player)?.let(player::removeListener)
        sessions.remove(player)?.release()
    }

    /** An audio route/option restart may stop and prepare the player only once it may open its stream. */
    internal fun media3AudioRestartNow(waitingForPreviousRelease: Boolean): Boolean = !waitingForPreviousRelease

    internal fun requiresAudioReconfiguration(old: com.ambient.tv.data.local.AudioOptions, next: com.ambient.tv.data.local.AudioOptions, sourceDefault: Boolean): Boolean =
        old.permitsBitstream(sourceDefault) != next.permitsBitstream(sourceDefault) ||
            old.output != next.output || old.allowedCodecs != next.allowedCodecs || old.channels != next.channels ||
            old.upmix != next.upmix || old.localAc3 != next.localAc3 || old.localFallback != next.localFallback ||
            old.pcmChannelLimit != next.pcmChannelLimit || old.forceChannels != next.forceChannels

    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /**
     * The native bitstream [session] passed through when the audio sink failed, or null when the
     * failure was not a refused passthrough (decoder, local renderer, PCM, already rejected).
     */
    internal fun failedPassthroughCodec(session: AudioSession, error: androidx.media3.common.PlaybackException): String? {
        val exo = error as? androidx.media3.exoplayer.ExoPlaybackException ?: return null
        if (exo.type != androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER ||
            exo.rendererName == "LocalAudioRenderer") return null
        val sinkFailed = generateSequence<Throwable>(error) { it.cause }
            .any { it is AudioSink.InitializationException || it is AudioSink.WriteException }
        if (!sinkFailed) return null
        val format = exo.rendererFormat ?: return null
        val key = codecKey(format.sampleMimeType) ?: return null
        val streamKey = com.ambient.tv.ui.player.audio.media3AudioStreamKey(format)
        if (key in session.codecRejects.current(streamKey).rejected) return null
        val plan = session.outputPlanFor(key, format.channelCount.takeIf { it > 0 }, streamKey = streamKey)
        return key.takeIf { plan.mode == AudioOutputMode.PASSTHROUGH && it in plan.spdifCodecs }
    }

    /**
     * Handles a refused native passthrough like mpv's AO-init recovery: rejects the codec for this
     * stream, remembers it for this output and lets the caller restart Media3 with the fallback
     * plan (local AC3 or PCM) instead of handing the title to another renderer.
     */
    internal fun recoverRefusedPassthrough(context: Context, session: AudioSession, error: androidx.media3.common.PlaybackException,
                                           scope: String?): Boolean {
        val codec = failedPassthroughCodec(session, error) ?: return false
        session.codecRejects.reject(codec)
        // A sink that failed while the output was switching (HDMI replug, mode change) says
        // nothing about the output: avoid the bitstream for this playback only.
        if (!PlaybackOutputTransition.active())
            AudioOutputFailureMemory.record(context, session.effectiveRoute, codec, AudioBitstreamTransport.NATIVE)
        logAudioRouteLine("Media3 audio sink refused $codec passthrough; re-planning without it")
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, scope)
        return true
    }

    fun factory(context: Context, session: AudioSession, analyzer: AudioSpectrumAnalyzer): DefaultRenderersFactory =
        object : DefaultRenderersFactory(context) {
            init { AudioOutputFailureMemory.preload(context) }
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
                // Deprecated without replacement; false keeps speed changes in the Sonic processor,
                // which bitstream passthrough and the profile DSP rely on.
                // 16-bit PCM on purpose: Media3's float output skips the audio processors
                // (profile DSP/downmix, spectrum tee, Sonic speed), and LocalAudioBridge decodes
                // to 16 bit. Hi-res PCM is left to MPV (its AudioTrack output defaults to float).
                val processor = ProfileAudioProcessor(session)
                @Suppress("DEPRECATION")
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(false)
                    .setAudioProcessors(arrayOf(processor, TeeAudioProcessor(analyzer)))
                    .build()
                return object : ProfileAudioSink(sink, processor) {
                    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
                    override fun getFormatSupport(format: Format): Int {
                        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) {
                            if (session.audioOnly) return AudioSink.SINK_FORMAT_UNSUPPORTED
                            val key = codecKey(format.sampleMimeType)
                            // Format support is queried on ExoPlayer's playback thread. Do not
                            // overwrite the monitored route here: that would hide the transition
                            // from the main-thread callback responsible for reconfiguring the sink.
                            val route = AudioPassthroughPolicy.probeCached(context).copy(mpvAvailable = session.route.mpvAvailable)
                            val streamKey = com.ambient.tv.ui.player.audio.media3AudioStreamKey(format)
                            var plan = session.outputPlanFor(key, format.channelCount.takeIf { it > 0 },
                                routeOverride = route, streamKey = streamKey)
                            if (plan.mode == AudioOutputMode.PASSTHROUGH && key != null &&
                                AudioOutputFailureMemory.failed(context, route, key, AudioBitstreamTransport.NATIVE)) {
                                // This output refused the same native bitstream before: plan the
                                // fallback now instead of waiting for the sink to fail again.
                                session.codecRejects.reject(key)
                                logAudioRouteLine("Media3: $key bitstream failed on this output recently; re-planning without it")
                                mainHandler.post {
                                    com.ambient.tv.notifications.PlaybackFallbackNotices.post(
                                        com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM,
                                        com.ambient.tv.notifications.PlaybackFallbackNotices.DEVICE)
                                }
                                plan = session.outputPlanFor(key, format.channelCount.takeIf { it > 0 },
                                    routeOverride = route, streamKey = streamKey)
                            }
                            if (plan.mode != AudioOutputMode.PASSTHROUGH || key == null || key !in plan.spdifCodecs) {
                                return AudioSink.SINK_FORMAT_UNSUPPORTED
                            }
                        }
                        return super.getFormatSupport(format)
                    }
                }
            }

            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
                eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                // Separate sink: the ordinary sink deliberately rejects unsupported original
                // bitstreams. This renderer supplies locally decoded PCM, encoded AC3 and the
                // DTS core of DTS-HD. Without libambientaudio only the DTS core path is active.
                val localProcessor = ProfileAudioProcessor(session)
                val localSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setAudioProcessors(arrayOf(localProcessor, TeeAudioProcessor(analyzer)))
                    .build()
                out.add(com.ambient.tv.ui.player.audio.LocalAudioRenderer(eventHandler, eventListener, ProfileAudioSink(localSink, localProcessor), session))
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
                    enableDecoderFallback, audioSink, eventHandler, eventListener, out)
            }

            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) {
                out.add(object : MediaCodecVideoRenderer(
                    MediaCodecVideoRenderer.Builder(context)
                        .setCodecAdapterFactory(codecAdapterFactory)
                        .setMediaCodecSelector(mediaCodecSelector)
                        .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                        .setEnableDecoderFallback(enableDecoderFallback)
                        .setEventHandler(eventHandler)
                        .setEventListener(eventListener)
                        .setMaxDroppedFramesToNotify(50),
                ) {
                    private val frameTimeline = session.media3Frames
                    private var previousCodec: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter? = null
                    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
                        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
                        frameTimeline.rendererReset(retainHistory = true)
                    }

                    override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long,
                        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId) {
                        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
                        frameTimeline.rendererReset()
                    }

                    override fun onOutputFormatChanged(format: Format, mediaFormat: android.media.MediaFormat?) {
                        super.onOutputFormatChanged(format, mediaFormat)
                        // Compare platform output with the source metadata, without modifying
                        // either value or exposing a URL/track id in diagnostics.
                        if (mediaFormat != null && com.ambient.tv.diagnostics.DiagnosticLog.verbose) {
                            com.ambient.tv.diagnostics.DiagnosticLog.log(
                                com.ambient.tv.diagnostics.DiagnosticLevel.INFO, "media3",
                                "decoder output ${media3CodecOutputSummary(mediaFormat)}",
                            )
                        }
                    }

                    override fun onDisabled() {
                        try { super.onDisabled() } finally { previousCodec = null; frameTimeline.rendererReset() }
                    }

                    override fun processOutputBuffer(
                        positionUs: Long, elapsedRealtimeUs: Long,
                        codec: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter?,
                        buffer: java.nio.ByteBuffer?, bufferIndex: Int, bufferFlags: Int, sampleCount: Int,
                        bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean,
                        format: Format,
                    ): Boolean {
                        if (previousCodec != null && previousCodec !== codec) frameTimeline.clear()
                        previousCodec = codec
                        val token = frameTimeline.beginOutput()
                        val ptsUs = bufferPresentationTimeUs - getOutputStreamOffsetUs()
                        return try {
                            val consumed = super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer,
                                bufferIndex, bufferFlags, sampleCount, bufferPresentationTimeUs,
                                isDecodeOnlyBuffer, isLastBuffer, format)
                            val picture = !isDecodeOnlyBuffer && bufferFlags and
                                (android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG or android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0
                            frameTimeline.outputResult(if (consumed && picture) ptsUs else -1L,
                                if (!consumed && picture) ptsUs else -1L, token)
                            consumed
                        } finally { frameTimeline.endOutput() }
                    }

                    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                        // Shift only video scheduling relative to the audio master clock. Adding
                        // PCM silence would be cancelled by the sink clock and break seeks.
                        // Positive means sound later: display the video timeline further ahead.
                        super.render(videoPositionUs(positionUs, session.renderOptions.delayMs), elapsedRealtimeUs)
                    }
                })
            }
        }.setMediaCodecSelector(HardwareFirstMediaCodecSelector).setEnableDecoderFallback(true)

    internal fun videoPositionUs(positionUs: Long, delayMs: Int): Long = positionUs + delayMs.coerceIn(-2000, 2000) * 1000L

    internal fun codecKey(mime: String?): String? = when (mime) {
        MimeTypes.AUDIO_AC3 -> "ac3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "eac3"
        MimeTypes.AUDIO_DTS -> "dts"
        MimeTypes.AUDIO_DTS_HD -> "dts-hd"
        MimeTypes.AUDIO_TRUEHD -> "truehd"
        // AUDIO_DTS_X is DTS:X Profile 2 (DTS-UHD), not DTS-HD: a DTS-HD passthrough route
        // cannot carry it, so it stays unmapped and is decoded instead of mis-sent as DTS-HD.
        else -> null
    }
}

/** Preserve the decoder channel mask across Media3's count-only audio-processor API. */
internal open class ProfileAudioSink(sink: AudioSink, private val processor: ProfileAudioProcessor) : ForwardingAudioSink(sink) {
    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        try {
            processor.setInputLayout(audioSinkConfig.format, audioSinkConfig.outputChannelMapping?.toArray())
        } catch (e: IllegalArgumentException) {
            throw AudioSink.ConfigurationException(e, audioSinkConfig.format)
        }
        super.configure(audioSinkConfig)
    }
}
