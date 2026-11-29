@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.media3.ui.AspectRatioFrameLayout
import org.junit.Assert.*
import org.junit.Test

class PlayerPinchZoomGestureTest {
    @Test fun landscapeVideoSnapsExactlyToBothPhoneEdges() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        assertEquals(1.25f, edges.width, 0.0001f)
        assertEquals(1f, edges.height, 0.0001f)
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation())
        val width = pinch.scaleBy(1.23f)
        assertEquals(2400 to 1350, videoPresentationSize(2400, 1080, width, 16f / 9f))
        val height = pinch.scaleBy(1f / 1.23f)
        assertEquals(1920 to 1080, videoPresentationSize(2400, 1080, height, 16f / 9f))
    }

    @Test fun portraitFillHeightExceedsTheOldTwoTimesLimit() {
        val edges = requireNotNull(playerZoomEdges(1080, 2400, 21f / 9f))
        assertEquals(1f, edges.width, 0.0001f)
        assertEquals(140f / 27f, edges.height, 0.0001f)
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation())
        val height = pinch.scaleBy(edges.height * 0.99f)
        assertEquals(5600 to 2400, videoPresentationSize(1080, 2400, height, 21f / 9f))
    }

    @Test fun smallRepeatedMovementsCanLeaveASnapInEitherDirection() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        val outward = PlayerPinchZoomGesture(edges, VideoPresentation())
        repeat(5) { assertEquals(1f, outward.scaleBy(1.01f).zoom, 0f) }
        repeat(4) { outward.scaleBy(1.01f) }
        assertTrue(outward.zoom > 1.06f)
        val inward = PlayerPinchZoomGesture(edges, VideoPresentation())
        repeat(4) { assertEquals(1f, inward.scaleBy(0.99f).zoom, 0f) }
        repeat(5) { inward.scaleBy(0.99f) }
        assertTrue(inward.zoom < 0.94f)
    }

    @Test fun crossingAnEdgeDoesNotSkipItsSnapOnAFastPinch() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation(zoom = 1.1f))
        assertEquals(1.25f, pinch.scaleBy(1.3f).zoom, 0f)
        assertEquals(1.25f, pinch.scaleBy(1f).zoom, 0f)
        assertEquals(1.25f, pinch.scaleBy(1.02f).zoom, 0f)
        assertTrue(pinch.scaleBy(1.1f).zoom > 1.25f)
    }

    @Test fun closeEdgesCannotMaskOneAnother() {
        val edges = PlayerZoomEdges(1f, 1.04f)
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation())
        assertEquals(1.04f, pinch.scaleBy(1.035f).zoom, 0f)
        assertEquals(1f, pinch.scaleBy(1f / 1.035f).zoom, 0f)
    }

    @Test fun snapHysteresisHoldsMinorJitterAndReleasesOnDeliberateMovement() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation(zoom = 1.2f))
        assertEquals(1.25f, pinch.scaleBy(1.03f).zoom, 0f)
        assertEquals(1.25f, pinch.scaleBy(1.03f).zoom, 0f)
        assertEquals(1.25f, pinch.scaleBy(0.99f).zoom, 0f)
        assertTrue(pinch.scaleBy(1.1f).zoom > 1.25f)
    }

    @Test fun startingFromFillPreservesTheDisplayedPictureSize() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        val fill = VideoPresentation(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, zoom = 1.5f)
        val pinch = PlayerPinchZoomGesture(edges, fill)
        val result = pinch.scaleBy(1f)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, result.resizeMode)
        assertEquals(videoPresentationSize(2400, 1080, fill, 16f / 9f),
            videoPresentationSize(2400, 1080, result, 16f / 9f))
    }

    @Test fun deliberatePinchLeavesFixedAspectPresetButKeepsSourceAspect() {
        val edges = requireNotNull(playerZoomEdges(2400, 1080, 16f / 9f))
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation(aspectRatio = 4f / 3f))
        val result = pinch.scaleBy(1.1f)
        assertNull(result.aspectRatio)
        assertEquals(1.1f, result.zoom, 0.0001f)
        val size = videoPresentationSize(2400, 1080, result, 16f / 9f)
        assertEquals(16f / 9f, size.first.toFloat() / size.second, 0.001f)
    }

    @Test fun reachingALimitDoesNotAccumulateInvisibleExtraZoom() {
        val edges = requireNotNull(playerZoomEdges(1920, 1080, 16f / 9f))
        val pinch = PlayerPinchZoomGesture(edges, VideoPresentation(zoom = 2f))
        assertEquals(VIDEO_MAX_ZOOM, pinch.scaleBy(100f).zoom, 0f)
        assertEquals(VIDEO_MAX_ZOOM * 0.9f, pinch.scaleBy(0.9f).zoom, 0.001f)
        // The first fast contraction crosses the 100% edge; continuing releases it.
        assertEquals(1f, pinch.scaleBy(0.001f).zoom, 0f)
        assertEquals(VIDEO_MIN_ZOOM, pinch.scaleBy(0.5f).zoom, 0f)
        assertEquals(VIDEO_MIN_ZOOM * 1.1f, pinch.scaleBy(1.1f).zoom, 0.001f)
    }

    @Test fun invalidGeometryAndPinchFactorsCannotCorruptThePicture() {
        assertNull(playerZoomEdges(0, 1080, 1f))
        assertNull(playerZoomEdges(1920, -1, 1f))
        for (ratio in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(playerZoomEdges(1920, 1080, ratio))
        }
        val pinch = PlayerPinchZoomGesture(PlayerZoomEdges(1f, 1f), VideoPresentation(zoom = 1.5f))
        for (factor in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(1.5f, pinch.scaleBy(factor).zoom, 0f)
        }
    }

    @Test fun zoomKeepsTheFingerAnchorAndPanCannotExposeBlankSpace() {
        val pinch = PlayerPinchZoomGesture(PlayerZoomEdges(1f, 1f), VideoPresentation(zoom = 2f))
        val zoom = pinch.transform(2f, .25f, -.25f, 0f, 0f)
        assertEquals(4f, zoom.zoom, .0001f)
        assertEquals(-.25f, zoom.panX, .0001f)
        assertEquals(.25f, zoom.panY, .0001f)
        val moved = pinch.transform(1f, 0f, 0f, 100f, -100f)
        assertEquals(1.5f, moved.panX, .0001f)
        assertEquals(-1.5f, moved.panY, .0001f)
        val reset = pinch.transform(.25f, 0f, 0f, 0f, 0f)
        assertEquals(VideoPresentation(), reset)
    }

    @Test fun panningDoesNotSnapOrChangeZoomAndUnfilledAxisStaysCentred() {
        val pinch = PlayerPinchZoomGesture(PlayerZoomEdges(1f, 2f), VideoPresentation(zoom = 1.99f))
        val moved = pinch.transform(1f, 0f, 0f, .2f, .2f)
        assertEquals(1.99f, moved.zoom, .0001f)
        assertEquals(.2f, moved.panX, .0001f)
        assertEquals(0f, moved.panY, .0001f)
    }

    @Test fun geometryClampsTranslationIndependentlyAndRejectsNonFiniteValues() {
        val input = VideoPresentation(zoom = 2f, panX = 4f, panY = Float.NaN)
        val output = input.clampPan(200, 200, 2f)
        assertEquals(.5f, output.panX, .0001f)
        assertEquals(0f, output.panY, 0f)
        assertEquals(100f, videoPanPixels(200, 400f, 4f), .0001f)
        assertEquals(0f, videoPanPixels(200, 100f, .5f), 0f)
        assertFalse(VideoPresentation().canPan(200, 200, 2f))
        assertTrue(input.canPan(200, 200, 2f))
    }

    @Test fun snapCanBeDisabledAndInitialPictureFollowsHandheldPolicy() {
        val pinch = PlayerPinchZoomGesture(PlayerZoomEdges(1f, 1.25f), VideoPresentation(), snapEnabled = false)
        assertEquals(1.23f, pinch.scaleBy(1.23f).zoom, .0001f)
        val previous = VideoPresentation(zoom = 2f, panX = .2f)
        assertEquals(previous, handheldInitialVideoPresentation(previous, true, true, true))
        assertEquals(VideoPresentation(), handheldInitialVideoPresentation(previous, true, false, false))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            handheldInitialVideoPresentation(previous, false, true, true).resizeMode)
    }

    @Test fun sameAspectHasOneStableSnapAndEdgesFollowNewViewport() {
        val landscape = requireNotNull(playerZoomEdges(1920, 1080, 16f / 9f))
        assertEquals(landscape.width, landscape.height, 0f)
        val portrait = requireNotNull(playerZoomEdges(1080, 1920, 16f / 9f))
        assertEquals(1f, portrait.width, 0f)
        assertTrue(portrait.height > 3f)
    }
}
