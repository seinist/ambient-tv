@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer
import java.util.WeakHashMap
import com.ambient.tv.BuildConfig
import com.ambient.tv.domain.model.MediaTrack
import com.ambient.tv.domain.model.MediaTrackType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import timber.log.Timber
import com.ambient.tv.util.withoutUrlQueries
import java.util.concurrent.TimeUnit

/** Central player configuration shared by all playback surfaces. */
object PlaybackEngineFactory {
    private val spectrumAnalyzers = java.util.Collections.synchronizedMap(WeakHashMap<ExoPlayer, AudioSpectrumAnalyzer>())

    fun audioSpectrum(player: ExoPlayer): AudioSpectrumAnalyzer? = spectrumAnalyzers[player]

    private val CREDENTIAL_HEADERS = listOf(
        "Authorization", "Proxy-Authorization", "X-Emby-Authorization", "X-Emby-Token", "X-Plex-Token", "Cookie", "Set-Cookie",
    )

    // A dedicated client for media requests: the app's Retrofit OkHttpClient carries
    // DynamicServerUrlInterceptor, which rewrites requests onto Retrofit's fake base URL and
    // would break these already-absolute stream URLs. Logging redacts tokens in the URL and every
    // credential header (TVHeadend Basic auth, Jellyfin/Emby tokens) so a server-rejected request
    // (e.g. a 4xx from the transcode session endpoint) can still be diagnosed from logcat without
    // leaking user credentials.
    //
    // Level.HEADERS only - not BODY. A live TVHeadend/DVB stream is an unbounded response (no
    // Content-Length, "Connection: close") that only ends when playback stops. BODY-level
    // logging buffers the entire response body before handing it back to the caller, so on an
    // infinite live stream it blocks forever - the player never receives a single byte, and the
    // request eventually dies at the read timeout instead of ever starting playback.
    private val streamingHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (!response.isSuccessful) {
                    val safeUrl = chain.request().url.toString().withoutUrlQueries()
                    val detail = runCatching { response.peekBody(8_192).string() }
                        .getOrDefault("")
                        .replace(Regex("[\\r\\n]+"), " ")
                        .take(1_000)
                    // Error bodies can echo request URLs (tokens, signed googlevideo links).
                    Log.e("PlaybackHttp", "HTTP ${response.code} ${response.message}: $safeUrl; ${detail.withoutUrlQueries()}")
                }
                response
            }
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(
                        HttpLoggingInterceptor { message ->
                            Timber.tag("PlaybackHttp").d(message.withoutUrlQueries())
                        }.apply {
                            level = HttpLoggingInterceptor.Level.HEADERS
                            CREDENTIAL_HEADERS.forEach(::redactHeader)
                        },
                    )
                }
            }
            // Stream headers carry server tokens; they must not follow a redirect elsewhere.
            .let(com.ambient.tv.network.CredentialRedirectGuard::install)
            .build()
    }

    /** Initialize only the selected HTTP transport. No request, decoder or audio output is opened. */
    internal fun warmupYouTubeTransport(context: Context, engine: String) {
        media3HttpDataSourceFactory(context.applicationContext, engine) { streamingHttpClient }
    }

    fun create(
        context: Context,
        streamUrl: String,
        startPositionMs: Long,
        subtitleTracks: List<MediaTrack> = emptyList(),
        streamHeaders: Map<String, String> = emptyMap(),
        audioPassthroughEnabled: Boolean = false,
        metadata: PlaybackMetadata? = null,
        /** Saved image settings to prime before prepare; useful when session ownership is external. */
        profileMetadata: PlaybackMetadata? = metadata,
        mimeType: String? = null,
        maxVideoHeight: Int = 0,
        /** SmartTube-style target codec and frame rate for adaptive sources (YouTube MPD). */
        preferredVideoMimeType: String? = null,
        maxVideoFrameRate: Int = 0,
        streamUrlRenewer: ((String) -> String?)? = null,
        sourceHdrStandard: HdrStandard? = metadata?.handheldHdrStandard,
        preferOriginalAudio: Boolean = metadata?.source == "youtube",
        /** Optional source-specific language already resolved before prepare (SmartTube). */
        preferredAudioLanguage: String? = null,
        audioOnly: Boolean = metadata?.hasVideo == false,
        mpvAudioAllowed: Boolean = sourceHdrStandard != HdrStandard.DOLBY_VISION,
        /** YouTube only: center automatic captions that YouTube pins to the left edge. */
        centerYouTubeCaptions: Boolean = metadata?.source == "youtube",
        /** Built but not prepared: the caller prepares once the previous player closed. */
        deferPrepare: Boolean = false,
        /** Live TV: buffer thresholds from [media3LiveBufferThresholds]. */
        liveStream: Boolean = metadata?.isLive == true,
        /** SmartTube: network engine and buffer size from its settings; null keeps the defaults. */
        streamTuning: Media3StreamTuning? = null,
        /** Optional authenticated source (Telegram MTProto) without exposing file URLs. */
        dataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
        /** Optional source launch correlation, not part of playback identity. */
        startupTraceNs: Long = 0L,
        /** SmartTube: explicit quality profile applied in Media3's first track selection. */
        youtubeQualityProfile: com.ambient.tv.youtube.YouTubeVideoPreset? = null,
    ): ExoPlayer {
        if (metadata != null) {
            return BackgroundPlaybackSession.acquire(context, metadata, "media3",
                listOf(streamUrl, startPositionMs, streamHeaders.toMap(), audioPassthroughEnabled, mimeType,
                    subtitleTracks.toList(), maxVideoHeight, preferredVideoMimeType, maxVideoFrameRate,
                    sourceHdrStandard, preferOriginalAudio, preferredAudioLanguage, audioOnly, mpvAudioAllowed,
                    centerYouTubeCaptions, liveStream, streamTuning, streamUrlRenewer != null, dataSourceFactory != null,
                    youtubeQualityProfile)) {
                // Every Media3 player (Live TV, VOD, YouTube) takes part in the native release gate
                // like MPV and VLC: it neither opens its stream while the previous player still
                // holds one nor lets the next player open before its own stream is gone.
                gatedMedia3Handle(context) { deferPrepare ->
                    create(context.applicationContext, streamUrl, startPositionMs,
                        subtitleTracks, streamHeaders, audioPassthroughEnabled, mimeType = mimeType, maxVideoHeight = maxVideoHeight, preferredVideoMimeType = preferredVideoMimeType, maxVideoFrameRate = maxVideoFrameRate, streamUrlRenewer = streamUrlRenewer, sourceHdrStandard = sourceHdrStandard, preferOriginalAudio = preferOriginalAudio, preferredAudioLanguage = preferredAudioLanguage, audioOnly = audioOnly, mpvAudioAllowed = mpvAudioAllowed, centerYouTubeCaptions = centerYouTubeCaptions,
                        deferPrepare = deferPrepare, liveStream = liveStream, streamTuning = streamTuning,
                        dataSourceFactory = dataSourceFactory, profileMetadata = profileMetadata, startupTraceNs = startupTraceNs,
                        youtubeQualityProfile = youtubeQualityProfile)
                }
            }.player
        }
        val started = System.nanoTime()
        val spectrumAnalyzer = AudioSpectrumAnalyzer()
        val audioSession = AudioSession(videoImagePreferences(context), "media3", audioPassthroughEnabled, audioOnly = audioOnly)
        // Seed the stable route and the saved profile before attach() installs callbacks that
        // reopen a running player. Android may report the already-connected HDMI device shortly
        // after callback registration; without this seed that normal initial report looks like a
        // route change about 1.5 s into playback and causes stop()/prepare().
        audioSession.refreshRoute(context)
        profileMetadata?.let { primeMedia3AudioProfile(context, audioSession, it) }
        var createdPlayer: ExoPlayer? = null
        var audioReleased = false
        return initializePlaybackOrRelease(
            { createdPlayer?.let { Media3ResumePrimer.release(it) } },
            { createdPlayer?.let { Media3ImageProcessing.release(it) } },
            { createdPlayer?.let { player ->
                val registered = Media3AudioProcessing.session(player) === audioSession
                Media3AudioProcessing.release(player)
                audioReleased = registered
            } },
            // Also covers a failure before attach, or while its listener/session is being removed.
            { if (!audioReleased) audioSession.release() },
            { createdPlayer?.let { spectrumAnalyzers.remove(it) } },
            { createdPlayer?.let { player ->
                val gate = com.ambient.tv.ui.player.backend.nativeAudioReleases.beginRelease()
                val nativeFailure = releaseMedia3WithEvidence(
                    register = { onTimeout ->
                        player.addListener(object : androidx.media3.common.Player.Listener {
                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                                if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT) onTimeout(error)
                            }
                        })
                    },
                    release = { player.release() },
                )
                if (nativeFailure == null) gate.complete(Unit)
                else {
                    com.ambient.tv.ui.player.backend.MpvRetainedOwners.retain(player)
                    val uncertain = com.ambient.tv.ui.player.backend.NativeOutputReleaseUncertain(nativeFailure)
                    gate.completeExceptionally(uncertain)
                    throw uncertain
                }
            } },
        ) {
            audioSession.updateMpvAllowed(mpvAudioAllowed)
            val renderersFactory = Media3AudioProcessing.factory(context, audioSession, spectrumAnalyzer)

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(streamUrl)
                .setMimeType(mimeType)
                .setSubtitleConfigurations(
                    subtitleTracks
                        .filter { it.type == MediaTrackType.SUBTITLE && !it.externalUrl.isNullOrBlank() }
                        .mapNotNull(::externalSubtitleConfiguration),
                )
                .build()

            val networkEngine = streamTuning?.networkEngine
            val httpDataSourceFactory = media3HttpDataSourceFactory(context, networkEngine) { streamingHttpClient }
                .setDefaultRequestProperties(streamHeaders)
            // Apply one shared renewal policy to every HTTP engine, outside the
            // transport, so failed opens are closed before a bounded retry.
            val networkSource = streamUrlRenewer?.let { RenewingMedia3DataSourceFactory(httpDataSourceFactory, it) }
                ?: httpDataSourceFactory
            val sourceFactory = DefaultDataSource.Factory(context, networkSource)
            val mediaSourceFactory = DefaultMediaSourceFactory(context)
                .setDataSourceFactory(dataSourceFactory ?: sourceFactory)
                .apply { if (centerYouTubeCaptions) setSubtitleParserFactory(com.ambient.tv.youtube.YouTubeSubtitleParserFactory()) }

            val runtime = Runtime.getRuntime()
            val heapBytes = runtime.maxMemory()
            val usedHeapBytes = runtime.totalMemory() - runtime.freeMemory()
            val liveBuffer = media3LiveBufferThresholds(liveStream, com.ambient.tv.livetv.isLiveTimeshiftUrl(streamUrl))
            // SmartTube's own buffer setting, otherwise the global network buffer ("medium" = defaults).
            val bufferKey = streamTuning?.bufferKey ?: videoImagePreferences(context).networkBufferKey
            val tunedBuffer = bufferKey.takeIf { streamTuning != null || it != NETWORK_BUFFER_DEFAULT }?.let(::media3TunedBuffer)
            val targetBytes = media3TargetBufferBytes(
                heapBytes, usedHeapBytes, tunedBuffer?.heapShare ?: 4, audioOnly,
                androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE,
            )
            val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setTargetBufferBytes(targetBytes)
                .apply {
                    // A long time target on a high-bitrate remux must not override its byte
                    // budget (also for local files and timeshift).
                    if (heapBytes <= 256L * 1024 * 1024 || usedHeapBytes > heapBytes / 2)
                        setPrioritizeTimeOverSizeThresholds(false)
                    if (tunedBuffer != null) setBufferDurationsMs(tunedBuffer.minMs, tunedBuffer.maxMs,
                        liveBuffer?.startMs ?: androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                        liveBuffer?.rebufferMs ?: androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                    else if (liveBuffer != null) setBufferDurationsMs(
                        androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                        androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                        liveBuffer.startMs, liveBuffer.rebufferMs)
                }
                .build()
            logPlaybackStartup("media3", "configured", started,
                "start_buffer_ms=${liveBuffer?.startMs ?: androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS} " +
                    "rebuffer_ms=${liveBuffer?.rebufferMs ?: androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS} " +
                    "target_bytes=$targetBytes heap_used_bytes=$usedHeapBytes heap_max_bytes=$heapBytes max_height=$maxVideoHeight" +
                    (networkEngine?.let { " network=$it" } ?: "") + " buffer=$bufferKey")

            ExoPlayer.Builder(context, renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                // A SmartTube profile must shape the first selection; a later override
                // would discard the startup buffer (see YouTubeMedia3TrackSelector).
                .apply { if (youtubeQualityProfile != null)
                    setTrackSelector(com.ambient.tv.youtube.YouTubeMedia3TrackSelector(context, youtubeQualityProfile)) }
                .build()
                .also {
                    createdPlayer = it
                    spectrumAnalyzers[it] = spectrumAnalyzer
                    Media3AudioProcessing.attach(it, audioSession, context)
                    // Detailed log only: decoder/format/drop/underrun lines, no playback effect.
                    if (com.ambient.tv.diagnostics.DiagnosticLog.verbose) it.addAnalyticsListener(Media3DiagnosticListener())
                }
                .apply {
                    setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                    // The service applies the TV HDMI-transition policy; phones keep Media3's
                    // immediate headphone-unplug protection as well.
                    setHandleAudioBecomingNoisy(!com.ambient.tv.ui.mobile.isTelevision(context))
                    volume = 1f
                    val languages = preferredAudioLanguage?.let(::listOf)
                        ?: if (preferOriginalAudio) emptyList() else com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
                            videoImagePreferences(context).playbackAudioLanguage)
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setPreferredAudioLanguages(*languages.toTypedArray())
                        .setPreferredTextLanguages(*com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
                            videoImagePreferences(context).playbackSubtitleLanguage).toTypedArray())
                        // Android Auto and other audio-only playback must not decode TV video tracks.
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
                        .build()
                    // Apply the first selection before prepare() can start loading DASH tracks.
                    // maxVideoHeight is a quality step (short side): a square box also keeps portrait Shorts.
                    if (maxVideoHeight > 0) trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .youtubeMaxVideoSize(com.ambient.tv.youtube.youtubeMedia3MaxVideoSize(maxVideoHeight)).build()
                    // Only square/odd-aspect higher-step streams that fit the box need a
                    // group override. Ordinary over-cap tracks must not pin Auto to one group.
                    if (maxVideoHeight > 0) addListener(object : androidx.media3.common.Player.Listener {
                        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                            // The profile selection already measures the short side of square/odd-aspect streams.
                            if ((trackSelector as? com.ambient.tv.youtube.YouTubeMedia3TrackSelector)?.profileApplied == true) return
                            youtubeConstrainSquareVideo(this@apply, tracks, maxVideoHeight)
                        }
                    })
                    // Integer ceiling; the YouTube player additionally checks exact fractional cadences.
                    if (maxVideoFrameRate > 0) trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setMaxVideoFrameRate(maxVideoFrameRate).build()
                    if (preferredVideoMimeType != null) trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setPreferredVideoMimeType(preferredVideoMimeType).build()
                    addListener(object : androidx.media3.common.Player.Listener {
                        private var reportedReady = false
                        private var reportedFrame = false
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            if (isPlaybackHeapExhaustion(error)) {
                                (context.applicationContext as? com.ambient.tv.AmbientTvApplication)
                                    ?.reclaimPlaybackHeap(force = true)
                            }
                        }
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (!reportedReady && playbackState == androidx.media3.common.Player.STATE_READY) {
                                reportedReady = true
                                logPlaybackStartup("media3", "ready", started)
                            }
                        }
                        override fun onRenderedFirstFrame() {
                            if (!reportedFrame) {
                                reportedFrame = true
                                logPlaybackStartup("media3", "first_frame_callback", started)
                                logPlaybackStartup("youtube-media3", "first_frame_callback", startupTraceNs)
                            }
                        }
                    })
                    val initialSeek = media3InitialSeekPositionMs(startPositionMs, liveStream,
                        com.ambient.tv.livetv.isLiveTimeshiftUrl(streamUrl))
                    val primeResume = initialSeek != null && needsDolbyVisionResumePriming(
                        android.os.Build.MANUFACTURER, android.os.Build.VERSION.SDK_INT, sourceHdrStandard, initialSeek)
                    setMediaItem(mediaItem)
                    // A seek to 0 on a sliding HLS live window can land behind its oldest
                    // segment. Media3's unset start uses the manifest's default live position.
                    if (initialSeek != null) seekTo(if (primeResume) 0L else initialSeek)
                    playWhenReady = true
                    Media3ImageProcessing.get(context, this)
                    // Resolve title/resolution image settings before prepare. Input-format callbacks
                    // can then build the initial effect chain while the ordinary startup buffer is
                    // still in progress instead of restarting after a visible first frame.
                    profileMetadata?.let { primeMedia3PlaybackProfile(context, this, it) }
                    if (primeResume) Media3ResumePrimer.start(this, initialSeek)
                    if (!deferPrepare) prepare()
                }
        }
    }

    /**
     * A Media3 handle inside the native release gate. While the previous player (MPV, VLC or
     * Media3) still closes, [build] gets deferPrepare = true and the player prepares afterwards.
     * Call inside [BackgroundPlaybackSession.acquire]: the outgoing release has begun there.
     */
    internal fun gatedMedia3Handle(context: Context, build: (deferPrepare: Boolean) -> ExoPlayer): Media3PlaybackHandle {
        val wait = com.ambient.tv.ui.player.backend.nativeAudioReleases.snapshot().takeIf { !it.isDone || it.blocked }
        val player = build(wait != null)
        return Media3PlaybackHandle(player, joinsReleaseGate = true, waitingForPreviousRelease = wait != null).also { handle ->
            if (wait != null) prepareAfterPreviousRelease(context.applicationContext, handle, wait)
        }
    }

    private fun prepareAfterPreviousRelease(context: Context, handle: Media3PlaybackHandle, previous: com.ambient.tv.ui.player.backend.PreviousRelease) {
        val player = handle.player
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val started = android.os.SystemClock.elapsedRealtime()
        previous.whenSettled(delay = { ms, block -> main.postDelayed(block, ms) }) { outcome ->
            main.post {
                val waited = android.os.SystemClock.elapsedRealtime() - started
                com.ambient.tv.diagnostics.CrashBreadcrumbs.add("media3", "previous player $outcome after $waited ms")
                if (Media3PlaybackHandle.forPlayer(player) !== handle) return@post
                if (outcome == com.ambient.tv.ui.player.backend.PreviousReleaseOutcome.BLOCKED) {
                    handle.previousReleaseTimedOut(context.getString(com.ambient.tv.R.string.audio_output_release_failed))
                    Timber.e(previous.failure, "Media3 start blocked: native output ownership uncertain")
                } else if (outcome == com.ambient.tv.ui.player.backend.PreviousReleaseOutcome.TIMED_OUT) {
                    Timber.w("Media3 start: previous player still closing after %d ms; keeping prepare deferred", waited)
                    handle.previousReleaseTimedOut(context.getString(com.ambient.tv.R.string.audio_output_release_failed))
                    val target = java.lang.ref.WeakReference(handle)
                    previous.future.whenComplete { _, _ ->
                        main.post {
                            target.get()?.let { current ->
                                if (Media3PlaybackHandle.forPlayer(current.player) === current && !previous.blocked)
                                    current.previousReleaseSettled()
                            }
                        }
                    }
                } else {
                    if (outcome != com.ambient.tv.ui.player.backend.PreviousReleaseOutcome.READY)
                        Timber.w(previous.failure, "Media3 start: previous player %s after %d ms", outcome, waited)
                    handle.previousReleaseSettled()
                }
            }
        }
    }

    internal fun externalSubtitleConfiguration(track: MediaTrack): MediaItem.SubtitleConfiguration? {
        val url = track.externalUrl ?: return null
        val mimeType = when (track.codec?.lowercase()) {
            "srt", "subrip" -> "application/x-subrip"
            "ass", "ssa" -> "text/x-ssa"
            "webvtt", "vtt" -> "text/vtt"
            "mov_text", "tx3g" -> "application/x-quicktime-tx3g"
            "pgs" -> "application/pgs"
            "vobsub" -> "application/vobsub"
            else -> null
        }
        return MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setMimeType(mimeType)
            .setLanguage(track.languageCode ?: track.language)
            .setLabel(track.title ?: track.language)
            .setSelectionFlags((if (track.selected) C.SELECTION_FLAG_DEFAULT else 0) or (if (track.forced) C.SELECTION_FLAG_FORCED else 0))
            .build()
    }
}

/** SmartTube's player options "Network engine" and "Buffer size", for one Media3 player. */
data class Media3StreamTuning(val networkEngine: String, val bufferKey: String)

const val MEDIA3_NETWORK_OKHTTP = "okhttp"
const val MEDIA3_NETWORK_CRONET = "cronet"
const val MEDIA3_NETWORK_DEFAULT = "default"
val MEDIA3_NETWORK_ENGINES = listOf(MEDIA3_NETWORK_OKHTTP, MEDIA3_NETWORK_CRONET, MEDIA3_NETWORK_DEFAULT)
val MEDIA3_BUFFER_KEYS = listOf("low", "medium", "high")

/** Buffer durations per level; the byte target stays a share of the heap so High cannot run 1 GB sticks out of memory. */
internal data class Media3TunedBuffer(val minMs: Int, val maxMs: Int, val heapShare: Int)

internal fun media3TunedBuffer(key: String): Media3TunedBuffer = when (key) {
    "low" -> Media3TunedBuffer(minMs = 15_000, maxMs = 30_000, heapShare = 6)
    "high" -> Media3TunedBuffer(minMs = 60_000, maxMs = 180_000, heapShare = 3)
    else -> Media3TunedBuffer(
        androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
        androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, heapShare = 4)
}

/**
 * OkHttp unless SmartTube's setting picks another engine. Cronet comes from Play Services; without
 * it playback stays on OkHttp. Signed URL renewal is enabled for every selected engine.
 */
private fun media3HttpDataSourceFactory(
    context: Context,
    engine: String?,
    okHttpClient: () -> okhttp3.OkHttpClient,
): androidx.media3.datasource.HttpDataSource.Factory {
    val okHttp = { OkHttpDataSource.Factory(okHttpClient()) }
    return when (engine) {
        MEDIA3_NETWORK_CRONET -> cronetEngine(context)
            ?.let { androidx.media3.datasource.cronet.CronetDataSource.Factory(it, cronetExecutor) }
            ?: okHttp().also { Timber.i("Cronet unavailable, using OkHttp") }
        MEDIA3_NETWORK_DEFAULT -> androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
        else -> okHttp()
    }
}

private val cronetExecutor: java.util.concurrent.ExecutorService by lazy { java.util.concurrent.Executors.newFixedThreadPool(4) }

@Volatile private var cronetEngineCache: Any? = null

private fun cronetEngine(context: Context): org.chromium.net.CronetEngine? {
    (cronetEngineCache as? org.chromium.net.CronetEngine)?.let { return it }
    if (cronetEngineCache == false) return null
    return synchronized(cronetExecutor) {
        (cronetEngineCache as? org.chromium.net.CronetEngine)?.let { return@synchronized it }
        if (cronetEngineCache == false) return@synchronized null
        val engine = runCatching { androidx.media3.datasource.cronet.CronetUtil.buildCronetEngine(context.applicationContext) }
            .onFailure { Timber.w(it, "Cronet engine failed") }.getOrNull()
        cronetEngineCache = engine ?: false
        engine
    }
}

private fun androidx.media3.common.TrackSelectionParameters.Builder.youtubeMaxVideoSize(box: Int) = setMaxVideoSize(box, box)

/**
 * Limits adaptive selection in the playing video group to tracks of the quality step
 * ([com.ambient.tv.youtube.youtubeMedia3AllowedVideoTracks]). An existing video override (an explicit
 * pick in the panel, or this cap) is left alone; "Auto" clears it and the cap applies again.
 */
private fun youtubeConstrainSquareVideo(player: androidx.media3.common.Player, tracks: androidx.media3.common.Tracks, maxQualityHeight: Int) {
    val parameters = player.trackSelectionParameters
    if (parameters.overrides.values.any { it.type == C.TRACK_TYPE_VIDEO }) return
    val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected } ?: return
    val sizes = (0 until group.length).map { group.getTrackFormat(it).let { f -> f.width to f.height } }
    val allowed = com.ambient.tv.youtube.youtubeMedia3AllowedVideoTracks(sizes, maxQualityHeight)
        ?.filter(group::isTrackSupported)?.takeIf { it.isNotEmpty() } ?: return
    player.trackSelectionParameters = parameters.buildUpon()
        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, allowed)).build()
}

/**
 * Whether a Media3 call may prepare() now: never while the player still waits for the previous
 * one to close (the renderer hand-off's restore, Play or a found subtitle would open it early).
 */
internal fun media3PrepareNow(idle: Boolean, waitingForPreviousRelease: Boolean): Boolean =
    idle && !waitingForPreviousRelease
