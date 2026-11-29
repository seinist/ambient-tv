package com.ambient.tv.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererHandoffPlayIntentTest {
    @Test fun `decoder failure does not turn an intended Play into Pause on same-item fallback`() {
        assertTrue(rendererHandoffPlayIntent(
            samePlayback = true, failed = true, readyToPlay = false, requestedToPlay = true))
    }

    @Test fun `explicit Pause stays paused even if failed renderer is replaced`() {
        assertFalse(rendererHandoffPlayIntent(
            samePlayback = true, failed = true, readyToPlay = false, requestedToPlay = false))
    }

    @Test fun `healthy handoff preserves requested play while the renderer is not ready`() {
        assertTrue(rendererHandoffPlayIntent(
            samePlayback = true, failed = false, readyToPlay = false, requestedToPlay = true))
        assertTrue(rendererHandoffPlayIntent(
            samePlayback = true, failed = false, readyToPlay = true, requestedToPlay = false))
    }

    @Test fun `automatic display hold remains play intent for the same item only`() {
        assertTrue(rendererHandoffPlayIntent(true, false, false, false, automaticHold = true))
        assertFalse(rendererHandoffPlayIntent(false, false, false, false, automaticHold = true))
        assertFalse(rendererHandoffPlayIntent(true, false, false, false))
    }

    @Test fun `display hold cannot resume after explicit pause or a newer lease`() {
        val intent = DisplaySwitchIntent<Any>()
        val first = Any()
        val second = Any()
        val token = intent.begin(first)
        assertTrue(intent.isHeld(first))
        intent.cancel(first)
        assertFalse(intent.owns(first, token))
        val next = intent.begin(second)
        intent.finish(first, token)
        assertTrue(intent.owns(second, next))
        intent.finish(second, next)
        assertFalse(intent.isHeld(second))
    }

    @Test fun `explicit off is distinguished from a track or an unknown selection`() {
        assertTrue(subtitleChoiceIsOff("off"))
        assertTrue(subtitleChoiceIsOff("-1"))
        assertTrue(subtitleChoiceIsOff("no"))
        assertFalse(subtitleChoiceIsOff(null))
        assertFalse(subtitleChoiceIsOff("0:1"))
        assertFalse(subtitleChoiceIsOff("1"))
    }

    @Test fun `different item does not inherit errored decoder play request`() {
        assertFalse(rendererHandoffPlayIntent(
            samePlayback = false, failed = true, readyToPlay = false, requestedToPlay = true))
    }
}
