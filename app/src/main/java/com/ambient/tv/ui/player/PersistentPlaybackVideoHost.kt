@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import android.view.ViewGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ambient.tv.R
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.MpvVideoSurface
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import com.ambient.tv.ui.player.backend.VlcVideoSurface
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** True while the root-level surface owns the active playback engine. */
val LocalPersistentPlaybackVideoHost = staticCompositionLocalOf { false }

/** True on browse screens that should reveal the playing video behind their chrome. */
val LocalVisibleBackgroundVideo = staticCompositionLocalOf { false }

@Composable
fun PersistentPlaybackVideoHost(modifier: Modifier = Modifier, systemPip: Boolean = false) {
    // The handle is Compose state and changes synchronously during acquisition. The snapshot
    // flow reaches this composition separately: keying by its generation can attach the NEW
    // handle under the OLD generation, then destroy its Surface again one frame later.
    // Keep the output keyed to its actual owner. The geometry collector below shares that key
    // so the first composition of a new engine reads the new snapshot, not the previous DAR.
    val handle = BackgroundPlaybackSession.activeHandle()
    // Ambient letterbox on a phone with a real picture. In landscape only portrait/square videos
    // (side bars) get it; widescreen keeps black bars ([AmbientVideoBackdrop.active]).
    val phone = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val ambient = !systemPip && phone && when (handle) {
        is Media3PlaybackHandle -> true
        is VlcPlaybackController -> !handle.audioSession.audioOnly
        is MpvPlaybackController -> !handle.audioSession.audioOnly
        else -> false
    }
    DisposableEffect(ambient, landscape) {
        AmbientVideoBackdrop.landscape = landscape
        AmbientVideoBackdrop.enabled = ambient
        onDispose { AmbientVideoBackdrop.enabled = false }
    }
    if (ambient) AmbientVideoBackdropLayer(modifier)
    key(handle) {
        val sourceAspectRatioHint by remember {
            BackgroundPlaybackSession.snapshot
                .map { it.metadata?.sourceAspectRatioHint }
                .distinctUntilChanged()
        }.collectAsState(initial = remember { BackgroundPlaybackSession.snapshot.value.metadata?.sourceAspectRatioHint })
        when (handle) {
            is Media3PlaybackHandle -> PersistentMedia3Video(handle, sourceAspectRatioHint, modifier)
            is VlcPlaybackController -> if (!handle.audioSession.audioOnly || handle.audioVisualizationEnabled) VlcVideoSurface(handle, modifier, sourceAspectRatioHint)
            is MpvPlaybackController -> if (!handle.audioSession.audioOnly) MpvVideoSurface(handle, modifier, sourceAspectRatioHint)
            else -> Box(modifier.background(Color.Black))
        }
    }
    // Same-title renderer rebuilds show the last picture (dimmed) instead of black.
    if (!systemPip) VideoFrameHoldLayer(handle, modifier)
}

@Composable
private fun PersistentMedia3Video(handle: Media3PlaybackHandle, sourceAspectRatioHint: Float?, modifier: Modifier) {
    val presentation by BackgroundPlaybackSession.videoPresentation.collectAsState()
    Box(if (AmbientVideoBackdrop.active) modifier else modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        Media3VideoSurface(
            player = handle.player,
            resizeMode = presentation.resizeMode,
            aspectRatio = presentation.aspectRatio,
            zoom = presentation.zoom,
            panX = presentation.panX, panY = presentation.panY,
            modifier = Modifier.fillMaxSize(),
            sourceAspectRatioHint = sourceAspectRatioHint,
        )
    }
}

/** Media3 HDR-capable output backed by Media3's own SurfaceView lifecycle. */
@Composable
fun Media3VideoSurface(
    player: ExoPlayer,
    resizeMode: Int,
    aspectRatio: Float? = null,
    zoom: Float = 1f,
    modifier: Modifier = Modifier,
    sourceAspectRatioHint: Float? = null,
    panX: Float = 0f,
    panY: Float = 0f,
) {
    val hdrHeadroom = videoSurfaceHdrHeadroom()
    val context = androidx.compose.ui.platform.LocalContext.current
    val processing = remember(player) { Media3ImageProcessing.get(context, player) }
    val performance = com.ambient.tv.ui.performance.LocalPerformanceProfile.current
    LaunchedEffect(player, performance.gateExpensiveVideoVisuals) {
        processing.updatePerformancePolicy(performance.gateExpensiveVideoVisuals)
    }
    // The selectable upscalers use the intended viewport even before processing is enabled.
    // An initialized sink keeps owning its output size even after the last effect is removed.
    val resolutionPolicy = media3SurfaceResolutionPolicy(
        resolutionKey = videoImagePreferences(context).gpuRenderResolutionKey,
        lowEndDevice = performance.lowEndDevice,
        gpuEffectsSupported = processing.gpuEffectsSupported,
        sdrEffectsAllowed = processing.sdrEffectsAllowed,
        processingEnabled = processing.rendererScalingRequested,
        reducedEffects = performance.gateExpensiveVideoVisuals,
        effectsFailed = processing.effectsFailed,
        gpuPipelineInitialized = processing.gpuPipelineInitialized,
        explicitUpscaler = processing.explicitUpscalerRequested,
        sourceSize = processing.sourceRenderSize,
    )
    AndroidView(
        factory = { context ->
            FormatPlayerView(context).apply {
                useController = false
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                // Shell owns keep-screen-on; see MainActivity keepScreenOn policy.
                keepScreenOn = false
                setBackgroundColor(android.graphics.Color.BLACK)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                subtitleAppearance = videoImagePreferences(context).subtitleAppearance
                subtitleView?.applyAmbientSubtitleStyle(subtitleAppearance)
            }
        },
        update = { view ->
            val effective = VideoPresentation(resizeMode, aspectRatio, zoom, panX, panY).normalized()
            // Install the expected geometry before attaching the player. Decoder format events
            // arrive while buffering and must not repeatedly resize the portrait letterbox.
            view.updatePresentationAspectRatio(effective.aspectRatio, sourceAspectRatioHint)
            if (view.player !== player) view.player = player
            view.setBackgroundColor(if (AmbientVideoBackdrop.active) android.graphics.Color.TRANSPARENT else android.graphics.Color.BLACK)
            (view.videoSurfaceView as? android.view.SurfaceView)?.let {
                AmbientVideoBackdrop.attach(it)
                Media3PlaybackHandle.forPlayer(player)?.attachVideoView(it)
                it.applyUiHdrHeadroom(hdrHeadroom)
                it.bindMedia3RenderResolution(processing, resolutionPolicy)
            }
            view.resizeMode = effective.resizeMode
            view.updatePictureTransform(effective)
        },
        onRelease = {
            (it.videoSurfaceView as? android.view.SurfaceView)?.releaseMedia3RenderResolution()
            AmbientVideoBackdrop.detach(it.videoSurfaceView as? android.view.SurfaceView)
            Media3PlaybackHandle.forPlayer(player)?.detachVideoView(it.videoSurfaceView as? android.view.SurfaceView)
            it.player = null
        },
        modifier = modifier.ignoreVideoSurfaceFocus(),
    )
}

private fun android.view.SurfaceView.bindMedia3RenderResolution(
    processing: Media3ImageProcessing,
    policy: Media3SurfaceResolutionPolicy,
) {
    val existing = getTag(R.id.media3_panel_render_listener) as? Media3SurfaceResolutionController
    val controller = if (existing != null && existing.owner === processing) existing else {
        releaseMedia3RenderResolution()
        Media3SurfaceResolutionController(
            view = this,
            owner = processing,
            onTargetChanged = { target -> processing.updateRenderTarget(this, target) },
            onAttached = { processing.attachRenderTarget(this) },
            onDetached = { processing.detachRenderTarget(this) },
        ).also { setTag(R.id.media3_panel_render_listener, it) }
    }
    controller.update(policy)
}

private fun android.view.SurfaceView.releaseMedia3RenderResolution() {
    val controller = getTag(R.id.media3_panel_render_listener) as? Media3SurfaceResolutionController ?: return
    controller.release()
    setTag(R.id.media3_panel_render_listener, null)
}

/** Native video planes must not become Compose/Android focus targets over the OSD. */
internal fun Modifier.ignoreVideoSurfaceFocus(): Modifier =
    focusProperties { canFocus = false }

@Composable
fun Media3VideoTexture(
    player: ExoPlayer,
    resizeMode: Int,
    aspectRatio: Float? = null,
    zoom: Float = 1f,
    modifier: Modifier = Modifier,
    sourceAspectRatioHint: Float? = null,
    panX: Float = 0f,
    panY: Float = 0f,
) = Media3VideoSurface(player, resizeMode, aspectRatio, zoom, modifier, sourceAspectRatioHint, panX, panY)

/**
 * The default follows the system caption style, which on most TVs means large white text on
 * black boxes. The app's own [com.ambient.tv.data.local.SubtitleAppearance] (Settings ›
 * Subtitles › Look) replaces it. Cue styling (ASS/SSA colors, positions, italics) stays; only
 * embedded font sizes are ignored since they routinely blow subtitles up.
 */
internal fun androidx.media3.ui.SubtitleView.applyAmbientSubtitleStyle(
    appearance: com.ambient.tv.data.local.SubtitleAppearance = com.ambient.tv.data.local.SubtitleAppearance(),
    /** ASS/SSA: the file's sizes, colors and boxes; only a thin outline as their default edge. */
    styledTrack: Boolean = false,
) {
    if (styledTrack) {
        setApplyEmbeddedStyles(true)
        setApplyEmbeddedFontSizes(true)
        setStyle(androidx.media3.ui.CaptionStyleCompat(
            android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
            androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null,
        ))
        setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION)
        setBottomPaddingFraction(androidx.media3.ui.SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        return
    }
    val look = appearance.normalized()
    val box = look.background != com.ambient.tv.data.local.SubtitleAppearance.BACKGROUND_NONE
    setApplyEmbeddedFontSizes(false)
    setStyle(
        androidx.media3.ui.CaptionStyleCompat(
            look.textArgb,
            look.backgroundArgb,
            android.graphics.Color.TRANSPARENT,
            when {
                box -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE
                look.edge == com.ambient.tv.data.local.SubtitleAppearance.EDGE_SHADOW -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                look.edge == com.ambient.tv.data.local.SubtitleAppearance.EDGE_NONE -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE
                else -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE
            },
            android.graphics.Color.BLACK,
            android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, if (look.bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL),
        ),
    )
    setFractionalTextSize(look.textFraction)
    setBottomPaddingFraction(look.positionPercent / 100f)
}

/** PlayerView receives decoder format events independently of Compose updates. */
internal class FormatPlayerView(context: android.content.Context) : PlayerView(context) {
    private var picturePresentation = VideoPresentation()

    fun updatePictureTransform(value: VideoPresentation) {
        picturePresentation = value
        applyPictureTransform()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applyPictureTransform()
    }

    private fun applyPictureTransform() {
        val effective = picturePresentation
        videoSurfaceView?.apply {
            isFocusable = false
            isFocusableInTouchMode = false
            pivotX = width / 2f
            pivotY = height / 2f
            scaleX = effective.zoom
            scaleY = effective.zoom
            translationX = videoPanPixels(this@FormatPlayerView.width, width * effective.zoom, effective.panX)
            translationY = videoPanPixels(this@FormatPlayerView.height, height * effective.zoom, effective.panY)
        }
    }

    // Public for the existing native-view tests; production updates this together with the
    // provider hint through updatePresentationAspectRatio().
    var forcedAspectRatio: Float? = null
    private var presentationSourceHint: Float? = null
    private val videoAspectGate = Media3VideoAspectGate()
    private var appliedAspectRatio = Float.NaN
    private val applySettledAspect = Runnable { applyStableAspectRatio() }

    fun updatePresentationAspectRatio(forced: Float?, sourceHint: Float?) {
        // AndroidView.update also runs for unrelated OSD/ambient state. It must not cancel a
        // pending decoder-aspect settle or apply a transient size on every recomposition.
        if (forcedAspectRatio == forced && presentationSourceHint == sourceHint) return
        forcedAspectRatio = forced
        presentationSourceHint = sourceHint
        videoAspectGate.configure(forced, sourceHint)
        // Explicit aspect changes respond immediately. The decoder's own updates are gated.
        if (player != null) {
            removeCallbacks(applySettledAspect)
            applyStableAspectRatio()
        }
    }

    override fun onContentAspectRatioChanged(contentFrame: AspectRatioFrameLayout?, aspectRatio: Float) {
        if (player == null) {
            // Keep unattached PlayerView behaviour for previews and native-view tests.
            super.onContentAspectRatioChanged(contentFrame, forcedAspectRatio ?: aspectRatio)
            return
        }
        videoAspectGate.onDecoderAspectRatio(aspectRatio)
        if (videoAspectGate.hasRenderedFirstFrame && !videoAspectGate.hasForcedAspect) {
            // A new video track may emit several transient dimensions during a format switch.
            // Debounce them without holding up the very first rendered frame.
            removeCallbacks(applySettledAspect)
            postDelayed(applySettledAspect, 180L)
        } else {
            applyStableAspectRatio()
        }
    }

    private fun applyStableAspectRatio() {
        val target = videoAspectGate.displayedAspectRatio()
        if (!appliedAspectRatio.isNaN() && kotlin.math.abs(target - appliedAspectRatio) < 0.005f) return
        val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        appliedAspectRatio = target
        super.onContentAspectRatioChanged(contentFrame, target)
    }

    /** Look of plain text subtitles; ASS/SSA tracks keep the file's own style instead. */
    var subtitleAppearance = com.ambient.tv.data.local.SubtitleAppearance()
    /** The selected text track carries its own styles (ASS/SSA), as MPV and VLC render them. */
    private var styledTrack = false

    // Registered after PlayerView's own listener, so these box-free cues replace the ones it set.
    private val boxlessCues = object : androidx.media3.common.Player.Listener {
        override fun onRenderedFirstFrame() {
            // This is the first moment decoder geometry is authoritative for a visible picture.
            removeCallbacks(applySettledAspect)
            val size = player?.videoSize
            val actual = size?.takeIf { it.width > 0 && it.height > 0 }?.let {
                it.width * it.pixelWidthHeightRatio / it.height
            }
            videoAspectGate.onFirstFrameRendered(actual)
            applyStableAspectRatio()
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            subtitleView?.setCues(cueGroup.cues.map { it.styledFor(styledTrack) })
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val styled = selectedTextTrackIsStyled(tracks)
            if (styled == styledTrack) return
            styledTrack = styled
            subtitleView?.applyAmbientSubtitleStyle(subtitleAppearance, styledTrack = styled)
        }
    }

    override fun setPlayer(player: androidx.media3.common.Player?) {
        this.player?.removeListener(boxlessCues)
        removeCallbacks(applySettledAspect)
        videoAspectGate.resetDecoder()
        appliedAspectRatio = Float.NaN
        super.setPlayer(player)
        player?.addListener(boxlessCues)
        player?.let {
            // Existing/retained players can already know the video geometry when reattached.
            val size = it.videoSize
            if (size.width > 0 && size.height > 0) {
                videoAspectGate.onDecoderAspectRatio(size.width * size.pixelWidthHeightRatio / size.height)
            }
            boxlessCues.onTracksChanged(it.currentTracks)
            subtitleView?.setCues(it.currentCues.cues.map { cue -> cue.styledFor(styledTrack) })
        }
        if (player != null) applyStableAspectRatio()
    }
}

private fun selectedTextTrackIsStyled(tracks: androidx.media3.common.Tracks): Boolean =
    tracks.groups.any { group ->
        group.type == androidx.media3.common.C.TRACK_TYPE_TEXT &&
            (0 until group.length).any { group.isTrackSelected(it) && subtitleMimeIsStyled(group.getTrackFormat(it)) }
    }

/**
 * Media3 decodes both ASS and SSA (also Matroska's S_TEXT/ASS) as text/x-ssa. Parsed during
 * extraction, the track becomes application/x-media3-cues and keeps that type in [codecs].
 */
private fun subtitleMimeIsStyled(format: androidx.media3.common.Format): Boolean =
    format.sampleMimeType == androidx.media3.common.MimeTypes.TEXT_SSA || format.codecs == androidx.media3.common.MimeTypes.TEXT_SSA

/** Styled (ASS/SSA) cues stay as the file draws them, boxes included; plain cues lose boxes. */
private fun androidx.media3.common.text.Cue.styledFor(styledTrack: Boolean) = if (styledTrack) this else withoutBackground()

/** Keeps ASS/SSA styling but drops opaque boxes (BorderStyle=3, BackColour) behind the text. */
private fun androidx.media3.common.text.Cue.withoutBackground(): androidx.media3.common.text.Cue {
    val text = text
    val builder = buildUpon().clearWindowColor()
    if (text is android.text.Spanned) {
        val spans = text.getSpans(0, text.length, android.text.style.BackgroundColorSpan::class.java)
        if (spans.isNotEmpty()) {
            val copy = android.text.SpannableString(text)
            spans.forEach(copy::removeSpan)
            builder.setText(copy)
        }
    }
    return builder.build()
}
