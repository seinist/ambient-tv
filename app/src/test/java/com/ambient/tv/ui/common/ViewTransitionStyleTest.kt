package com.ambient.tv.ui.common

import org.junit.Assert.*
import org.junit.Test

class ViewTransitionStyleTest {
    @Test fun missingAndUnknownModesPreserveTheAtomicNavigationDefault() {
        assertEquals(ViewTransitionStyle.OFF, ViewTransitionStyle.fromKey(null))
        assertEquals(ViewTransitionStyle.OFF, ViewTransitionStyle.fromKey("future"))
        assertEquals(ViewTransitionStyle.OFF, ViewTransitionStyle.fromKey(""))
        assertFalse(viewTransitionVisual(ViewTransitionStyle.OFF, false, false).animate)
        assertEquals(ViewTransitionStyle.entries.size, ViewTransitionStyle.entries.map { it.key }.toSet().size)
    }

    @Test fun eachOptInStyleIsACrossfadeWithItsOwnShortBoundedMotion() {
        val fade = viewTransitionVisual(ViewTransitionStyle.SOFT_FADE, false, false)
        val slide = viewTransitionVisual(ViewTransitionStyle.MICRO_SLIDE, false, false)
        val cinematic = viewTransitionVisual(ViewTransitionStyle.CINEMATIC, false, false)
        for (visual in listOf(fade, slide, cinematic)) {
            assertTrue(visual.animate && visual.crossfade)
            assertTrue(visual.durationMs in 150..360)
            // The old page fades out over the new one: no dark veil over the incoming page.
            assertEquals(0f, visual.initialScrim, 0f)
        }
        assertEquals(0f, fade.offsetDp, 0f)
        assertTrue(slide.offsetDp in 2f..12f)
        assertTrue(cinematic.offsetDp in 2f..12f)
        assertTrue(cinematic.outgoingDim > 0f && fade.outgoingDim == 0f && slide.outgoingDim == 0f)
        assertTrue(cinematic.durationMs > slide.durationMs && slide.durationMs > fade.durationMs)
    }

    @Test fun reducedInterfaceAndVideoBackdropAvoidExpensiveLayers() {
        for (style in ViewTransitionStyle.entries) {
            assertFalse(viewTransitionVisual(style, true, false).animate)
            assertFalse(viewTransitionVisual(style, true, true).animate)
            assertFalse(viewTransitionCaptures(style, reducedEffects = true, lowEndDevice = false))
            val whileVideo = viewTransitionVisual(style, false, true)
            assertEquals(0f, whileVideo.offsetDp, 0f)
            // A video plane is not part of the window's drawing: never captured, only veiled.
            assertFalse(whileVideo.crossfade)
        }
        assertFalse(viewTransitionCaptures(ViewTransitionStyle.OFF, false, false))
        assertTrue(viewTransitionCaptures(ViewTransitionStyle.SOFT_FADE, false, false))
    }

    @Test fun lowEndHardwareGetsTheShortVeilWithoutCaptureOrMovement() {
        for (style in listOf(ViewTransitionStyle.SOFT_FADE, ViewTransitionStyle.MICRO_SLIDE, ViewTransitionStyle.CINEMATIC)) {
            val slowTv = viewTransitionVisual(style, reducedEffects = false,
                backgroundVideoVisible = false, lowEndDevice = true)
            assertTrue(slowTv.animate)
            assertFalse(slowTv.crossfade)
            assertEquals(0f, slowTv.offsetDp, 0f)
            assertTrue(slowTv.durationMs <= 160)
            assertFalse(viewTransitionCaptures(style, reducedEffects = false, lowEndDevice = true))
        }
    }

    @Test fun startupFullscreenPlayersAndRadioAtomicSwitchesNeverAnimate() {
        assertFalse(shouldAnimateViewTransition(null, "b", false, false, false))
        assertFalse(shouldAnimateViewTransition("a", "b", true, false, false))
        assertFalse(shouldAnimateViewTransition("a", "b", false, true, false))
        assertFalse(shouldAnimateViewTransition("a", "b", false, false, true))
        assertTrue(shouldAnimateViewTransition("a", "b", false, false, false))
        assertFalse(shouldAnimateViewTransition("a", "b", false, false, false,
            rapidNavigation = true))
    }

    @Test fun offsetsAreWholePixelsAndSettleExactlyAtZero() {
        for (density in listOf(1f, 1.5f, 2f, 2.625f, 3f)) {
            var p = 0f
            while (p <= 1f) {
                val px = viewTransitionOffsetPx(8f, density, p, backward = false)
                assertEquals(px, px.toInt().toFloat(), 0f)
                assertTrue(px >= 0f)
                assertTrue(viewTransitionOffsetPx(8f, density, p, backward = true) <= 0f)
                p += .01f
            }
            assertEquals(0f, viewTransitionOffsetPx(8f, density, 1f, false), 0f)
            assertEquals(0f, viewTransitionOffsetPx(8f, density, 1.2f, true), 0f)
        }
    }

    private val ms = 1_000_000L

    @Test fun theBlendWaitsForTheIncomingPagesLongFirstFrames() {
        val settle = ViewTransitionSettle()
        var t = 0L
        assertFalse(settle.onFrame(t))
        // Composition and first images: two long frames.
        t += 90 * ms; assertFalse(settle.onFrame(t))
        t += 60 * ms; assertFalse(settle.onFrame(t))
        // Frames in time again: the clock starts after two of them.
        t += 16 * ms; assertFalse(settle.onFrame(t))
        t += 17 * ms; assertTrue(settle.onFrame(t))
    }

    @Test fun aSmoothPageStartsAfterAFewFrames() {
        val settle = ViewTransitionSettle()
        var t = 0L
        var frames = 0
        while (!settle.onFrame(t)) { t += 16 * ms; frames++ }
        assertTrue(frames in 2..3)
    }

    @Test fun aSlowPageDoesNotHoldTheOldPictureLong() {
        val settle = ViewTransitionSettle()
        var t = 0L
        assertFalse(settle.onFrame(t))
        var started = false
        while (!started) { t += 50 * ms; started = settle.onFrame(t) }
        assertTrue(t <= 250 * ms)
    }
}
