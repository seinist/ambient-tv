@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.display.UI_HDR_HEADROOM_CAP
import com.ambient.tv.ui.display.observeUiRenderViewport
import android.widget.FrameLayout

/**
 * Shared native video plane for every renderer.
 *
 * The SurfaceView keeps HDR metadata and the device's hardware video path intact. Geometry is
 * applied by laying out the actual video surface instead of relying on a TextureView sampling
 * matrix, which vendor MediaCodec implementations are free to replace while rendering.
 */
/**
 * True while fullscreen playback has hidden its controls. Background playback and a visible
 * OSD keep this false so the video plane is capped to the same headroom as the UI.
 */
internal object PlayerVideoChrome {
    var immersive by mutableStateOf(false)
}

/** 0 leaves the surface on the platform default. A positive value is the UI cap. */
internal fun videoSurfaceHdrBudget(ui: Float, immersive: Boolean): Float =
    if (ui.isFinite() && ui > 1f && !immersive) UI_HDR_HEADROOM_CAP else 0f

@Composable
internal fun videoSurfaceHdrHeadroom(): Float {
    val state = com.ambient.tv.ui.display.LocalUiHdrState.current
    // Actual Canvas gain changes need not invalidate the video AndroidView unless
    // the video plane's existing cap/default policy changes.
    val budget by remember(state) {
        derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            videoSurfaceHdrBudget(state?.headroom ?: 1f, PlayerVideoChrome.immersive)
        }
    }
    return budget
}

internal fun SurfaceView.applyUiHdrHeadroom(headroom: Float) {
    if (Build.VERSION.SDK_INT < 35) return
    val desired = if (headroom.isFinite() && headroom > 1f) minOf(headroom, UI_HDR_HEADROOM_CAP) else 0f
    val key = com.ambient.tv.R.id.video_surface_applied_hdr_headroom
    // Android retains the desired value on the SurfaceView across native surface
    // recreation. Its setter calls updateSurface()/invalidate() even for equal values.
    // A view-local tag does not retain retired views or mix different renderer owners.
    if (getTag(key) == desired) return
    // A vendor setter may throw after changing part of the platform state.
    // Invalidate the previous successful value before attempting the new one.
    setTag(key, null)
    setDesiredHdrHeadroom(desired)
    setTag(key, desired)
}

internal open class VideoSurfaceLayout(context: Context) : FrameLayout(context) {
    /** Only GPU renderers own buffer sizing. Never constrain MediaCodec's native video plane. */
    var renderResolutionTarget: VideoRenderTargetMode = VideoRenderTargetMode.UI
        set(value) {
            if (field == value) return
            field = value
            updateRenderTarget()
            requestLayout()
        }
    /** Source resolution for [VideoRenderTargetMode.VIDEO]; null until the decoder reported it. */
    var renderVideoSize: Pair<Int, Int>? = null
        set(value) {
            if (field == value) return
            field = value
            if (renderResolutionTarget == VideoRenderTargetMode.VIDEO) updateRenderTarget()
        }
    /** Buffer size forced for GPU output, null while the native surface follows its layout. */
    val forcedRenderSize: Pair<Int, Int>? get() = fixedBufferSize
    private var fixedBufferSize: Pair<Int, Int>? = null
    private var viewportObservation: AutoCloseable? = null
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (display?.displayId == displayId) {
                // A refresh-only change need not generate surfaceChanged, and a physical
                // resolution change need not resize the logical Android TV desktop.
                updateRenderTarget()
                requestLayout()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        viewportObservation = videoSurface.observeUiRenderViewport { updateRenderTarget() }
        updateRenderTarget()
        AmbientVideoBackdrop.attach(videoSurface)
        // A replacement AndroidView can be laid out without another Compose draw. SurfaceView
        // creates its native surface in onPreDraw, so explicitly schedule the first window frame.
        post { if (isAttachedToWindow) rootView.postInvalidateOnAnimation() }
    }

    override fun onDetachedFromWindow() {
        displayManager.unregisterDisplayListener(displayListener)
        viewportObservation?.close()
        viewportObservation = null
        AmbientVideoBackdrop.detach(videoSurface)
        super.onDetachedFromWindow()
    }

    protected open fun onDisplayRefreshRateChanged(refreshRate: Float) = Unit

    private fun updateRenderTarget() {
        val output = display ?: return
        onDisplayRefreshRateChanged(output.refreshRate)
        // Direct codecs and the explicit UI choice must release a prior GPU buffer even
        // while a hosted UI is waiting for its new viewport layout.
        if (renderResolutionTarget == VideoRenderTargetMode.UI) {
            restoreLayoutSize()
            return
        }
        val target = videoSurface.videoRenderTargetSize(renderResolutionTarget, renderVideoSize) ?: return
        if (!renderResolutionTarget.fixesBuffer(videoSurface.hasScaledUiRenderViewport())) {
            restoreLayoutSize()
            return
        }
        if (target == fixedBufferSize) return
        fixedBufferSize = target
        videoSurface.holder.setFixedSize(target.first, target.second)
    }

    private fun restoreLayoutSize() {
        if (fixedBufferSize == null) return
        fixedBufferSize = null
        videoSurface.holder.setSizeFromLayout()
    }
    private val surfaceClip = Rect()
    val videoSurface = SurfaceView(context).apply {
        // The decoded buffer lives in SurfaceView's separate surface below the app window.
        // An opaque background on this view covers that hole, so leave it unobscured.
        background = null
        isFocusable = false
        isFocusableInTouchMode = false
        // Keep-screen-on is owned by the app shell (MainActivity) so phone browse/mini-player
        // can sleep while the player page and TV video playback keep the display awake.
        keepScreenOn = false
        setZOrderOnTop(false)
    }

    var presentation: VideoPresentation = VideoPresentation()
        set(value) {
            if (field == value) return
            val geometryChanged = field.resizeMode != value.resizeMode || field.aspectRatio != value.aspectRatio
            field = value
            if (geometryChanged) requestLayout() else applyPictureTransform()
        }

    /** Transparent letterbox so [AmbientVideoBackdropLayer] behind this view shows through. */
    var ambientBackdrop: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            setBackgroundColor(if (value) android.graphics.Color.TRANSPARENT else android.graphics.Color.BLACK)
        }

    var sourceAspectRatio: Float? = null
        set(value) {
            field = value
            requestLayout()
        }

    init {
        // Compose treats AndroidView as opaque, so a black Box behind this host never paints
        // the letterbox. Without a black fill the window background (#0A0C0F) shows through
        // as grey bars. SurfaceView still punches a hole in its own bounds for the picture.
        setBackgroundColor(android.graphics.Color.BLACK)
        clipChildren = true
        clipToPadding = true
        isFocusable = false
        isFocusableInTouchMode = false
        addView(videoSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        if (width <= 0 || height <= 0) {
            videoSurface.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
            return
        }

        // Keep the decoded/GPU surface at its unzoomed size. Reallocating the output buffer on
        // every pinch frame is expensive and can exceed a phone's maximum texture size. The
        // compositor applies the same centred view transform used by the Media3 video plane.
        val (childWidth, childHeight) = videoPresentationSize(
            width, height, presentation.normalized().copy(zoom = 1f), sourceAspectRatio,
        )
        videoSurface.measure(
            MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val childWidth = videoSurface.measuredWidth
        val childHeight = videoSurface.measuredHeight
        val childLeft = (width - childWidth) / 2
        val childTop = (height - childHeight) / 2
        videoSurface.layout(childLeft, childTop, childLeft + childWidth, childTop + childHeight)
        applyPictureTransform()
        updateRenderTarget()
        surfaceClip.set(0, 0, width, height)
        clipBounds = surfaceClip
    }

    private fun applyPictureTransform() {
        val effective = presentation.normalized()
        val w = videoSurface.width
        val h = videoSurface.height
        videoSurface.pivotX = w / 2f
        videoSurface.pivotY = h / 2f
        videoSurface.scaleX = effective.zoom
        videoSurface.scaleY = effective.zoom
        videoSurface.translationX = videoPanPixels(width, w * effective.zoom, effective.panX)
        videoSurface.translationY = videoPanPixels(height, h * effective.zoom, effective.panY)
    }

}
