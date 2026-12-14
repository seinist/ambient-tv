package com.ambient.tv.ui.player

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOsdKeysTest {
    private class Recorder(var playing: Boolean = true, private val hasNext: Boolean = true, private val chapterDelta: Long? = null) : OsdKeyTarget {
        val calls = mutableListOf<String>()
        override fun isPlaying() = playing
        override fun togglePlayback() { calls += "toggle"; playing = !playing }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun stop() { calls += "stop" }
        override fun seek(deltaMs: Long, revealOsd: Boolean) { calls += "seek:$deltaMs:${if (revealOsd) "osd" else "bar"}" }
        override fun chapterSeekDelta(direction: Int) = chapterDelta
        override fun showOsd() { calls += "osd" }
        override fun hideSeekFeedback() { calls += "hideBar" }
        override fun restart() { calls += "restart" }
        override fun next() { if (hasNext) calls += "next" }
        override fun previousTrack() { calls += "previousTrack" }
        override fun zap(delta: Int) { calls += "zap:$delta" }
    }

    private val steps = OsdSeekSteps(jumpMs = 60_000, held = { it * 2 })
    private fun state(content: OsdContent = OsdContent.VIDEO, visible: Boolean = false, panel: Boolean = false,
        bar: Boolean = false, zapOsd: Boolean = false, canSeekForward: Boolean = true) =
        OsdKeyState(content, visible, panel, bar, zapOsd, canSeekForward)

    private fun press(key: Key, state: OsdKeyState, target: Recorder = Recorder(), down: Boolean = true): Pair<Boolean, List<String>> =
        handlePlayerOsdKey(key, down, state, steps, target) to target.calls

    @Test fun keyUpAndBackAreNeverHandled() {
        assertEquals(false to emptyList<String>(), press(Key.DirectionCenter, state(), down = false))
        assertEquals(false to emptyList<String>(), press(Key.Back, state()))
        assertEquals(false to emptyList<String>(), press(Key.Back, state(visible = true)))
    }

    @Test fun backLikeAndVolumeKeysNeverOpenTheOsd() {
        listOf(Key.Escape, Key.Backspace, Key.VolumeUp, Key.VolumeDown, Key.VolumeMute).forEach { key ->
            OsdContent.entries.forEach { content ->
                assertEquals(false to emptyList<String>(), press(key, state(content)))
            }
        }
    }

    @Test fun okOpensTheOsdWithoutChangingPlaybackEvenAfterAJump() {
        listOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter).forEach { key ->
            assertEquals(true to listOf("osd"), press(key, state()))
            assertEquals(true to listOf("hideBar", "osd"), press(key, state(bar = true), Recorder(playing = true)))
            assertEquals(true to listOf("hideBar", "osd"), press(key, state(bar = true), Recorder(playing = false)))
            assertEquals(false to emptyList<String>(), press(key, state(visible = true)))
        }
    }

    @Test fun leftRightJumpWithTheBarAndMoveFocusInTheOsd() {
        assertEquals(true to listOf("seek:-120000:bar"), press(Key.DirectionLeft, state()))
        assertEquals(true to listOf("seek:120000:bar"), press(Key.DirectionRight, state()))
        assertEquals(true to listOf("osd"), press(Key.DirectionRight, state(canSeekForward = false)))
        assertEquals(false to emptyList<String>(), press(Key.DirectionLeft, state(visible = true)))
        assertEquals(true to listOf("osd"), press(Key.DirectionLeft, state(OsdContent.LIVE)))
        assertEquals(true to listOf("seek:-120000:bar"), press(Key.DirectionLeft, state(OsdContent.RECORDING)))
    }

    @Test fun passiveFeedbackRetainsDownAsBackwardJumpUntilOkClaimsTimeline() {
        val direct = state(bar = true)
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, direct))
        assertEquals(true to listOf("seek:-60000:bar"), press(Key.DirectionDown, direct))
        assertEquals(true to listOf("seek:-120000:bar"), press(Key.DirectionLeft, direct))
        assertEquals(true to listOf("seek:120000:bar"), press(Key.DirectionRight, direct))
        assertEquals(true to listOf("hideBar", "osd"), press(Key.DirectionCenter, direct))
        // After OK reveals the interactive timeline, Down belongs to focus navigation.
        assertEquals(false to emptyList<String>(), press(
            Key.DirectionDown, state(visible = true).copy(seekBarFocused = true),
        ))
    }

    @Test fun upOnTheSeekBarOfTheOpenOsdJumpsAndContinuesInSeekMode() {
        val onSeekBar = state(visible = true).copy(seekBarFocused = true)
        // Same jump as with the OSD hidden, shown with the passive seek bar.
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, onSeekBar))
        assertEquals(true to listOf("seek:25000:bar"), press(Key.DirectionUp, onSeekBar, Recorder(chapterDelta = 25_000)))
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, onSeekBar.copy(content = OsdContent.MUSIC), Recorder(chapterDelta = 25_000)))
        // Everything else in the open OSD stays focus navigation.
        assertEquals(false to emptyList<String>(), press(Key.DirectionDown, onSeekBar))
        assertEquals(false to emptyList<String>(), press(Key.DirectionLeft, onSeekBar))
        assertEquals(false to emptyList<String>(), press(Key.DirectionCenter, onSeekBar))
        assertEquals(false to emptyList<String>(), press(Key.DirectionUp, state(visible = true)))
        assertEquals(false to emptyList<String>(), press(Key.DirectionUp, onSeekBar.copy(content = OsdContent.LIVE)))
        // An open panel keeps its keys.
        assertEquals(false to emptyList<String>(), press(Key.DirectionUp, onSeekBar.copy(panelOpen = true)))
    }

    @Test fun firstOkClaimsAutomaticChannelInformationWithoutPausing() {
        for (key in listOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter)) {
            assertEquals(true to listOf("osd"), press(key, state(OsdContent.LIVE, visible = true, zapOsd = true)))
        }
    }

    @Test fun directionsDuringClosingReopenWithoutJumpingOrZapping() {
        for (content in OsdContent.entries) {
            for (key in listOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)) {
                assertEquals(true to listOf("osd"), press(key, state(content).copy(closing = true)))
            }
        }
    }

    @Test fun upDownJumpOrChangeChannels() {
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, state()))
        assertEquals(true to listOf("seek:-60000:bar"), press(Key.DirectionDown, state(OsdContent.MUSIC)))
        assertEquals(false to emptyList<String>(), press(Key.DirectionUp, state(visible = true)))
        assertEquals(true to listOf("zap:1"), press(Key.DirectionUp, state(OsdContent.LIVE)))
        assertEquals(true to listOf("zap:-1"), press(Key.DirectionDown, state(OsdContent.LIVE, visible = true, zapOsd = true)))
        assertEquals(false to emptyList<String>(), press(Key.DirectionDown, state(OsdContent.LIVE, visible = true)))
        // The zap OSD is a live-TV thing only.
        assertEquals(false to emptyList<String>(), press(Key.DirectionUp, state(visible = true, zapOsd = true)))
    }

    @Test fun firstLiveChannelAllowsBothZapDirectionsWithStartupOsdVisible() {
        val chrome = PlayerChromeState(initialZapOsd = true)
        for ((key, delta) in listOf(Key.DirectionUp to 1, Key.DirectionDown to -1)) {
            val startup = state(OsdContent.LIVE, visible = chrome.visible.value, zapOsd = chrome.shownByZap.value)
            assertEquals(true to listOf("zap:$delta"), press(key, startup))
            assertEquals(false to emptyList<String>(), press(key, startup.copy(panelOpen = true)))
            // Explicit interaction changes the info OSD into the navigable controls.
            assertEquals(false to emptyList<String>(), press(key, startup.copy(zapOsd = false)))
        }
        assertFalse(PlayerChromeState().shownByZap.value)
    }

    @Test fun chaptersTakePrecedenceOnlyForHiddenVideoAndRecordings() {
        for (content in listOf(OsdContent.VIDEO, OsdContent.RECORDING)) {
            assertEquals(true to listOf("seek:18000:bar"), press(Key.DirectionUp, state(content), Recorder(chapterDelta = 18_000)))
            assertEquals(true to listOf("seek:-32000:bar"), press(Key.DirectionDown, state(content), Recorder(chapterDelta = -32_000)))
            assertEquals(true to emptyList<String>(), press(Key.DirectionUp, state(content), Recorder(chapterDelta = 0)))
            assertEquals(false to emptyList<String>(), press(Key.DirectionUp, state(content, visible = true), Recorder(chapterDelta = 18_000)))
            assertEquals(false to emptyList<String>(), press(Key.DirectionDown, state(content, panel = true), Recorder(chapterDelta = -32_000)))
        }
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, state(OsdContent.MUSIC), Recorder(chapterDelta = 18_000)))
        assertEquals(true to listOf("zap:1"), press(Key.DirectionUp, state(OsdContent.LIVE), Recorder(chapterDelta = 18_000)))
    }

    @Test fun mediaKeysActAndShowTheOsdForEveryContent() {
        OsdContent.entries.forEach { content ->
            assertEquals(true to listOf("toggle", "osd"), press(Key.MediaPlayPause, state(content)))
            assertEquals(true to listOf("toggle", "osd"), press(Key.Spacebar, state(content)))
            // Play and Pause toggle, as in Kodi.
            assertEquals(true to listOf("toggle", "osd"), press(Key.MediaPlay, state(content)))
            assertEquals(true to listOf("toggle", "osd"), press(Key.MediaPause, state(content)))
            assertEquals(true to listOf("stop"), press(Key.MediaStop, state(content)))
        }
    }

    @Test fun rewindForwardJumpAndShowTheOsdExceptLive() {
        assertEquals(true to listOf("seek:-120000:osd"), press(Key.MediaRewind, state()))
        assertEquals(true to listOf("seek:120000:osd"), press(Key.MediaFastForward, state(OsdContent.RECORDING)))
        assertEquals(false to emptyList<String>(), press(Key.MediaFastForward, state(canSeekForward = false)))
        assertEquals(false to emptyList<String>(), press(Key.MediaRewind, state(OsdContent.LIVE)))
        val music = OsdSeekSteps(jumpMs = 60_000, backMs = 10_000, forwardMs = 30_000)
        val target = Recorder()
        assertTrue(handlePlayerOsdKey(Key.MediaRewind, true, state(OsdContent.MUSIC), music, target))
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, true, state(OsdContent.MUSIC), music, target))
        assertEquals(listOf("seek:-10000:osd", "seek:30000:bar"), target.calls)
    }

    @Test fun nextAndPreviousFollowTheContent() {
        assertEquals(true to listOf("next"), press(Key.MediaNext, state()))
        assertEquals(true to emptyList<String>(), press(Key.MediaNext, state(), Recorder(hasNext = false)))
        assertEquals(true to listOf("restart", "osd"), press(Key.MediaPrevious, state()))
        assertEquals(true to listOf("restart", "osd"), press(Key.MediaPrevious, state(OsdContent.RECORDING)))
        assertEquals(true to listOf("zap:1"), press(Key.MediaNext, state(OsdContent.LIVE)))
        assertEquals(true to listOf("zap:-1"), press(Key.MediaPrevious, state(OsdContent.LIVE)))
        assertEquals(true to listOf("previousTrack"), press(Key.MediaPrevious, state(OsdContent.MUSIC)))
    }

    @Test fun anOpenPanelGetsEveryKeyButMediaKeys() {
        listOf(Key.DirectionUp, Key.DirectionLeft, Key.DirectionCenter, Key.Enter, Key.Menu).forEach { key ->
            assertEquals(false to emptyList<String>(), press(key, state(panel = true)))
        }
        assertEquals(true to listOf("toggle", "osd"), press(Key.MediaPlayPause, state(panel = true)))
        assertEquals(true to listOf("zap:1"), press(Key.MediaNext, state(OsdContent.LIVE, panel = true)))
    }

    @Test fun otherKeysShowTheOsdAndPassOn() {
        val (handled, calls) = press(Key.Menu, state())
        assertFalse(handled)
        assertEquals(listOf("osd"), calls)
    }
    @Test fun directLeftRightOnlyCommitsOnceOnReleaseAndDoesNotChangeChapterJump() {
        var now = 0L
        val controller = ProgressiveSeekController { now }
        val recorder = Recorder()
        val progressive = OsdSeekSteps(
            jumpMs = 60_000L,
            progressive = controller,
            currentPositionMs = 100_000L,
            durationMs = 600_000L,
            onProgressiveStart = { recorder.calls += "preview" },
        )
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, true, state(), progressive, recorder))
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, true, state(bar = true), progressive, recorder))
        assertEquals(listOf("preview"), recorder.calls)
        now = 2_000L
        controller.advance()
        val target = controller.previewTargetMs!!
        assertTrue(target > 105_000L)
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, false, state(bar = true), progressive, recorder))
        assertEquals(listOf("preview", "seek:${target - 100_000L}:bar"), recorder.calls)
        assertFalse(controller.active)
        assertFalse(handlePlayerOsdKey(Key.DirectionRight, false, state(), progressive, recorder))
        assertEquals(true to listOf("seek:60000:bar"), press(Key.DirectionUp, state(), Recorder()))
    }

    @Test fun directSeekReleaseSurvivesFocusMovingFromEngineToVisibleTimeline() {
        var now = 0L
        val progressive = ProgressiveSeekController { now }
        val recorder = Recorder()
        val sharedSteps = OsdSeekSteps(
            jumpMs = 60_000L, progressive = progressive,
            currentPositionMs = 100_000L, durationMs = 600_000L,
            onProgressiveStart = { recorder.calls += "preview" },
        )

        // The first press came from the engine with the OSD hidden.
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, true, state(), sharedSteps, recorder))
        // Focus may move into the newly visible seekbar while the remote remains held.
        // The outer player preview gate must continue routing this burst to the engine owner.
        now = 2_000L
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) {
            handlePlayerOsdKey(
                Key.DirectionRight, true, state(bar = true).copy(seekBarFocused = true),
                sharedSteps, recorder,
            )
        })
        progressive.advance()
        val destination = progressive.previewTargetMs!!
        assertTrue(destination > 105_000L)
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) {
            handlePlayerOsdKey(
                Key.DirectionRight, false, state(visible = true).copy(seekBarFocused = true),
                sharedSteps, recorder,
            )
        })
        assertEquals(listOf("preview", "seek:${destination - 100_000L}:bar"), recorder.calls)
        assertFalse(progressive.active)
        // A duplicate release cannot send a second native seek.
        assertFalse(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) {
            handlePlayerOsdKey(Key.DirectionRight, false, state(), sharedSteps, recorder)
        })
        assertEquals(2, recorder.calls.size)
    }

    @Test fun changingDirectionAfterOsdFocusTransferKeepsOneScrubOwner() {
        var now = 0L
        val progressive = ProgressiveSeekController { now }
        val recorder = Recorder()
        val steps = OsdSeekSteps(
            jumpMs = 60_000L, progressive = progressive,
            currentPositionMs = 100_000L, durationMs = 600_000L,
        )
        assertTrue(handlePlayerOsdKey(Key.DirectionRight, true, state(), steps, recorder))
        now = 700L
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionLeft, progressive) {
            handlePlayerOsdKey(Key.DirectionLeft, true, state(visible = true), steps, recorder)
        })
        assertTrue(progressive.isPressedIn(-1))
        assertFalse(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) {
            handlePlayerOsdKey(Key.DirectionRight, false, state(visible = true), steps, recorder)
        })
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionLeft, progressive) {
            handlePlayerOsdKey(Key.DirectionLeft, false, state(visible = true), steps, recorder)
        })
        assertEquals(listOf("seek:-5000:bar"), recorder.calls)
        assertFalse(progressive.active)
    }

    @Test fun onlyAnActivePlayerScrubClaimsTimelineKeys() {
        val progressive = ProgressiveSeekController { 0L }
        var forwarded = 0
        assertFalse(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) { forwarded++; true })
        assertEquals(0, forwarded)
        progressive.press(-1, 120_000L, 600_000L)
        // Direction changes are forwarded too, not started on another scrub controller.
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionRight, progressive) { forwarded++; true })
        assertTrue(forwardActiveDirectSeekKey(Key.DirectionLeft, progressive) { forwarded++; true })
        assertFalse(forwardActiveDirectSeekKey(Key.DirectionUp, progressive) { forwarded++; true })
        assertEquals(2, forwarded)
    }

}
