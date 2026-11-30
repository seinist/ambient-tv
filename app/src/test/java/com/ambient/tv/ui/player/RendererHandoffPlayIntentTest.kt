package com.ambient.tv.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererHandoffPlayIntentTest {
    @Test fun `decoder failure does not turn an intended Play into Pause on same-item fallback`() {
        assertTrue(rendererHandoffPlayIntent(
            samePlayback = true, readyToPlay = false, requestedToPlay = true))
    }

    @Test fun `explicit Pause stays paused even if failed renderer is replaced`() {
        assertFalse(rendererHandoffPlayIntent(
            samePlayback = true, readyToPlay = false, requestedToPlay = false))
    }

    @Test fun `healthy handoff preserves requested play while the renderer is not ready`() {
        assertTrue(rendererHandoffPlayIntent(
            samePlayback = true, readyToPlay = false, requestedToPlay = true))
        assertFalse(rendererHandoffPlayIntent(
            samePlayback = true, readyToPlay = true, requestedToPlay = false))
    }

    @Test fun `automatic display hold remains play intent for the same item only`() {
        assertTrue(rendererHandoffPlayIntent(true, false, false, automaticHold = true))
        assertFalse(rendererHandoffPlayIntent(false, false, false, automaticHold = true))
        assertFalse(rendererHandoffPlayIntent(true, false, false))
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

    private class FakeHandle(var playing: Boolean = true) : PlaybackHandle {
        var generation = 0
        override fun status() = PlaybackStatus(playing = playing)
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(positionMs: Long) = Unit
        override fun reopenGeneration() = generation
        override fun release() = Unit
    }

    @Test fun `native display adapter cannot resume an explicitly paused player`() {
        val handle = FakeHandle()
        val adapter = handle.asDisplaySwitchPlayer()
        try {
            adapter.pause()
            assertFalse(handle.playing)
            assertTrue(DisplaySwitchPlayIntent.isHeld(handle))
            assertTrue(rendererHandoffPlayIntent(true, false, false, DisplaySwitchPlayIntent.isHeld(handle)))
            DisplaySwitchPlayIntent.cancel(handle)
            adapter.play()
            assertFalse(handle.playing)
        } finally { adapter.finishHold() }
    }

    @Test fun `manual subtitle off survives renderer handoff, late track restoration and native reopen`() {
        val first = FakeHandle()
        val next = FakeHandle()
        var selected = true
        var audio = "de"
        var selections = 0
        val policy = SubtitleSessionPolicy(
            candidates = { _, _ -> listOf(com.ambient.tv.data.local.SubtitleCandidate("1", "de", false, selected)) },
            audioLanguage = { audio },
            select = { _, id -> selected = id != null; selections++ },
        )
        val defaults = com.ambient.tv.data.local.SubtitlePreferences(
            mode = com.ambient.tv.data.local.SubtitleMode.FULL,
            language = "de",
            fullOnForeignAudio = true,
            preferredAudioLanguage = "de",
        )
        policy.manualSelection("off")
        policy.apply(first, emptyList(), defaults, "de", "de", false)
        assertFalse(selected)
        policy.replaceRenderer(first, emptyList())
        selected = true
        audio = "en"
        policy.apply(next, emptyList(), defaults, "de", "de", false)
        assertFalse(selected)
        selected = true
        audio = "fr"
        next.generation++
        policy.apply(next, emptyList(), defaults, "de", "de", false)
        assertFalse(selected)
        assertTrue(selections == 3)
    }

    @Test fun `different item does not inherit errored decoder play request`() {
        assertFalse(rendererHandoffPlayIntent(
            samePlayback = false, readyToPlay = false, requestedToPlay = true))
    }
}
