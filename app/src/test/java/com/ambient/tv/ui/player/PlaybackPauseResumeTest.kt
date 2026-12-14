package com.ambient.tv.ui.player

import android.app.Application
import com.ambient.tv.companion.CompanionPlaybackControls
import com.ambient.tv.data.local.AppPreferences
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlaybackSeekStopTest.PreferencesApplication::class)
class PlaybackPauseResumeTest {
    private lateinit var application: Application
    private lateinit var preferences: AppPreferences
    private val sourceOwners = mutableListOf<Any>()
    private val seekStates = mutableListOf<PlaybackSeekState>()

    private class FakePlaybackHandle : PlaybackHandle {
        var positionMs = 60_000L
        var playing = true
        var released = false
        var reopenVersion = 0
        var seekable = true
        val events = mutableListOf<String>()

        override fun status() = PlaybackStatus(positionMs = positionMs, durationMs = 600_000L, playing = playing)
        override fun reopenGeneration() = reopenVersion
        override fun canSeekNow() = seekable
        override fun play() { events += "play"; playing = true }
        override fun pause() { events += "pause"; playing = false }
        override fun seekTo(positionMs: Long) { events += "seek:$positionMs"; this.positionMs = positionMs }
        override fun release() { events += "release"; released = true; playing = false }
    }

    private data class PendingSeek(
        val targetMs: Long,
        val stillCurrent: () -> Boolean,
        val complete: (Boolean) -> Unit,
    )

    private data class DeferredResume(val player: FakePlaybackHandle, val request: PendingSeek)

    @Before fun setUp() {
        BackgroundPlaybackSession.stop()
        BackgroundPlaybackSession.takeCompleted()
        application = RuntimeEnvironment.getApplication()
        application.getSharedPreferences("test", 0).edit().clear().commit()
        preferences = videoImagePreferences(application)
        preferences.pauseRewindSeconds = 5
        preferences.pauseRewindMinPauseSeconds = 10
    }

    @After fun tearDown() {
        sourceOwners.forEach(CompanionPlaybackControls::remove)
        BackgroundPlaybackSession.stop()
        seekStates.forEach(BackgroundPlaybackSession::unregisterSeekState)
        BackgroundPlaybackSession.takeCompleted()
        preferences.pauseRewindSeconds = 0
    }

    private fun metadata(
        hasVideo: Boolean = true,
        source: String = "plex",
        offsetMs: Long = 0L,
    ) = PlaybackMetadata(
        route = "pause-resume-test", title = "Pause rewind test", source = source, mediaId = "video",
        hasVideo = hasVideo, durationMs = 600_000L, timelineOffsetMs = offsetMs,
    )

    private fun acquire(metadata: PlaybackMetadata = metadata(), backend: String = "fixture") =
        BackgroundPlaybackSession.acquire(application, metadata, backend, Any()) { FakePlaybackHandle() }

    private fun pauseLongEnough() {
        BackgroundPlaybackSession.userPause()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
    }

    private fun deferredResume(offsetMs: Long = 0L): DeferredResume {
        val player = acquire(metadata(offsetMs = offsetMs))
        val requests = mutableListOf<PendingSeek>()
        val owner = Any().also(sourceOwners::add)
        CompanionPlaybackControls.update(owner, "pause-resume-test", CompanionPlaybackControls.SourceControls(
            resumeSeek = { target, stillCurrent, complete -> requests += PendingSeek(target, stillCurrent, complete) },
        ))
        pauseLongEnough()
        player.events.clear()
        BackgroundPlaybackSession.userPlay()
        assertFalse(player.playing)
        assertTrue(player.events.isEmpty())
        val request = requests.single()
        assertTrue(request.stillCurrent())
        return DeferredResume(player, request)
    }

    private fun attachSeekState(player: FakePlaybackHandle, offsetMs: Long = 0L): PlaybackSeekState {
        val generation = BackgroundPlaybackSession.snapshot.value.generation
        return PlaybackSeekState(
            PlaybackSeekCoordinator(), player.positionMs + offsetMs,
            onSeekRequested = BackgroundPlaybackSession::userSeek,
            isCurrent = {
                val current = BackgroundPlaybackSession.snapshot.value
                BackgroundPlaybackSession.owns(player) && current.generation == generation && !current.replacingSource
            },
            readEnginePositionMs = { player.positionMs + offsetMs },
            commit = { BackgroundPlaybackSession.seekTo(it - offsetMs) },
        ).also {
            seekStates += it
            BackgroundPlaybackSession.registerSeekState(player, it)
        }
    }

    private fun deferRestart(player: FakePlaybackHandle): PendingSeek {
        val requests = mutableListOf<PendingSeek>()
        val owner = Any().also(sourceOwners::add)
        CompanionPlaybackControls.update(owner, "pause-resume-test", CompanionPlaybackControls.SourceControls(
            resumeSeekCanReload = true,
            resumeSeek = { target, stillCurrent, complete -> requests += PendingSeek(target, stillCurrent, complete) },
        ))
        player.events.clear()
        BackgroundPlaybackSession.userPlayFromStart()
        assertEquals(listOf("pause"), player.events)
        assertFalse(player.playing)
        return requests.single().also {
            assertEquals(0L, it.targetMs)
            assertTrue(it.stillCurrent())
        }
    }

    @Test fun explicitRestartPlaysFromZeroEvenWhenPausedAndPauseRewindIsOff() {
        preferences.pauseRewindSeconds = 0
        val player = acquire()
        BackgroundPlaybackSession.userPause()
        player.events.clear()
        BackgroundPlaybackSession.userPlayFromStart()
        assertEquals(listOf("pause", "seek:0", "play"), player.events)
        assertEquals(0L, player.positionMs)
        assertTrue(player.playing)
    }

    @Test fun explicitRestartRetiresAnEarlierDebouncedSeek() {
        val player = acquire()
        val seek = attachSeekState(player)
        seek.seekTo(80_000L)
        seek.seekTo(120_000L)
        player.events.clear()
        BackgroundPlaybackSession.userPlayFromStart()
        seek.flushPending()
        assertEquals(listOf("pause", "seek:0", "play"), player.events)
        assertEquals(0L, seek.positionMs)
        assertEquals(0L, player.positionMs)
    }

    @Test fun transcodeRestartWaitsAtTheRealClockAndPreservesPlayAcrossSourceReplacement() {
        val player = acquire(metadata(offsetMs = 300_000L))
        val seek = attachSeekState(player, offsetMs = 300_000L)
        val request = deferRestart(player)
        assertEquals(360_000L, seek.positionMs)
        seek.flushPending()
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause"), player.events)
        BackgroundPlaybackSession.beginSourceReplacement(playWhenReadyOverride = true)
        assertTrue(request.stillCurrent())
        request.complete(true)
        assertTrue(player.released)
        assertFalse(player.events.contains("play"))
        assertTrue(BackgroundPlaybackSession.snapshot.value.wantsToPlay)
        val replacement = BackgroundPlaybackSession.acquire(application, metadata(), "fixture", Any()) {
            FakePlaybackHandle().apply { positionMs = 0L }
        }
        assertEquals(0L, replacement.positionMs)
        assertTrue(replacement.playing)
    }

    @Test fun failedRestartKeepsTheRealTimelinePausedAndRejectsDuplicateCompletion() {
        val player = acquire(metadata(offsetMs = 300_000L))
        val seek = attachSeekState(player, offsetMs = 300_000L)
        val request = deferRestart(player)
        request.complete(false)
        assertFalse(request.stillCurrent())
        request.complete(true)
        assertEquals(listOf("pause"), player.events)
        assertEquals(360_000L, seek.positionMs)
        assertFalse(player.playing)
    }

    @Test fun pauseCancelsPendingRestartWithoutLeavingTheTimelineAtZero() {
        val player = acquire()
        val seek = attachSeekState(player)
        val request = deferRestart(player)
        BackgroundPlaybackSession.userPause()
        request.complete(true)
        assertFalse(request.stillCurrent())
        assertFalse(player.playing)
        assertEquals(60_000L, seek.positionMs)
        assertFalse(player.events.contains("play"))
    }

    @Test fun aNewSeekToZeroCancelsRestartPreparationAndStillCommitsItsOwnTarget() {
        val player = acquire()
        val seek = attachSeekState(player)
        val request = deferRestart(player)
        seek.seekTo(0L)
        seek.flushPending()
        request.complete(true)
        assertFalse(request.stillCurrent())
        assertEquals(listOf("pause", "seek:0"), player.events)
        assertEquals(0L, seek.positionMs)
        assertEquals(0L, player.positionMs)
        assertFalse(player.playing)
    }

    @Test fun internalReopenCancelsRestartAndRealignsThePausedClock() {
        val player = acquire(metadata(offsetMs = 300_000L))
        val seek = attachSeekState(player, offsetMs = 300_000L)
        val request = deferRestart(player)
        player.reopenVersion++
        player.positionMs = 5_000L
        assertFalse(request.stillCurrent())
        request.complete(false)
        assertEquals(305_000L, seek.positionMs)
        assertEquals(listOf("pause"), player.events)
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "play"), player.events)
    }

    @Test fun restartNeverMistakesATranscodeDecoderStartForTheTitleBeginning() {
        val player = acquire(metadata(offsetMs = 300_000L))
        val seek = attachSeekState(player, offsetMs = 300_000L)
        BackgroundPlaybackSession.userPlayFromStart()
        assertEquals(listOf("pause"), player.events)
        assertFalse(player.playing)
        assertEquals(360_000L, seek.positionMs)
    }

    @Test fun userPauseSeeksBeforePlayingAndConsumesTheJumpOnce() {
        val player = acquire()
        pauseLongEnough()
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "seek:55000", "play"), player.events)
        assertEquals(55_000L, player.positionMs)
        BackgroundPlaybackSession.userPlay()
        assertEquals(1, player.events.count { it.startsWith("seek:") })
        assertTrue(player.playing)
    }

    @Test fun configuredMinimumPauseIsRespectedByTheSession() {
        val player = acquire()
        BackgroundPlaybackSession.userPause()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(9))
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "play"), player.events)
        player.events.clear()
        pauseLongEnough()
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "seek:55000", "play"), player.events)
    }

    @Test fun technicalPauseAndPlayDoNotArmOrRetainAUserJump() {
        val player = acquire()
        BackgroundPlaybackSession.pause()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        BackgroundPlaybackSession.play()
        pauseLongEnough()
        BackgroundPlaybackSession.pause() // HDMI/audio-focus handling cancels the user pause context.
        BackgroundPlaybackSession.userPlay()
        assertFalse(player.events.any { it.startsWith("seek:") })
        assertTrue(player.playing)
    }

    @Test fun transientFocusPauseResumesOnlyWithCurrentOwner() {
        val player = acquire()
        val owner = BackgroundPlaybackSession.audioFocusResumeOwner()
        BackgroundPlaybackSession.pauseForAudioFocus()
        assertFalse(player.playing)
        assertTrue(BackgroundPlaybackSession.resumeAfterAudioFocus(owner))
        assertTrue(player.playing)
    }

    @Test fun explicitPauseWhileAlreadyFocusPausedRevokesResume() {
        val player = acquire()
        val owner = BackgroundPlaybackSession.audioFocusResumeOwner()
        BackgroundPlaybackSession.pauseForAudioFocus()
        BackgroundPlaybackSession.userPause()
        assertFalse(BackgroundPlaybackSession.resumeAfterAudioFocus(owner))
        assertFalse(player.playing)
        BackgroundPlaybackSession.userPlay()
        assertTrue(player.playing)
    }

    @Test fun nonFocusPauseAndReplacementInvalidateOldFocusResume() {
        val player = acquire()
        val owner = BackgroundPlaybackSession.audioFocusResumeOwner()
        BackgroundPlaybackSession.pauseForAudioFocus()
        BackgroundPlaybackSession.pause()
        assertFalse(BackgroundPlaybackSession.resumeAfterAudioFocus(owner))
        assertFalse(player.playing)
        val currentOwner = BackgroundPlaybackSession.audioFocusResumeOwner()
        val replacement = acquire(backend = "other-renderer")
        assertFalse(BackgroundPlaybackSession.resumeAfterAudioFocus(currentOwner))
        assertFalse(replacement.playing)
    }

    @Test fun beginningASeekPreviewCancelsTheJumpBeforeAnyDecoderSeek() {
        val player = acquire()
        pauseLongEnough()
        val seekVersion = BackgroundPlaybackSession.externalSeekVersion
        BackgroundPlaybackSession.userSeek()
        assertEquals(seekVersion + 1, BackgroundPlaybackSession.externalSeekVersion)
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "play"), player.events)
        assertEquals(60_000L, player.positionMs)
    }

    @Test fun deferredSourceSeekUsesAbsoluteTimeAndWaitsForPreparationBeforePlaying() {
        val (player, request) = deferredResume(offsetMs = 300_000L)
        assertEquals(355_000L, request.targetMs)
        player.seekTo(request.targetMs - 300_000L)
        request.complete(true)
        assertEquals(listOf("seek:55000", "play"), player.events)
        assertFalse(request.stillCurrent())
        request.complete(true)
        assertEquals(1, player.events.count { it == "play" })
    }

    private fun assertDeferredResumeCancelled(cancel: () -> Unit) {
        val (player, request) = deferredResume()
        cancel()
        assertFalse(request.stillCurrent())
        player.events.clear()
        request.complete(true)
        assertTrue("A stale preparation callback restarted playback", player.events.isEmpty())
        assertFalse(player.playing)
    }

    @Test fun anotherUserPauseCancelsDeferredResume() =
        assertDeferredResumeCancelled(BackgroundPlaybackSession::userPause)

    @Test fun toggleWhilePreparingActsAsPause() =
        assertDeferredResumeCancelled(BackgroundPlaybackSession::userToggle)

    @Test fun rendererChoiceCancelsBeforeTheNewEngineIsAcquired() =
        assertDeferredResumeCancelled(BackgroundPlaybackSession::cancelResumeRewind)

    @Test fun repeatedPlayWaitsForTheSamePreparedSeek() {
        val (player, request) = deferredResume()
        BackgroundPlaybackSession.userPlay()
        assertTrue(player.events.isEmpty())
        assertTrue(request.stillCurrent())
        request.complete(true)
        assertEquals(listOf("play"), player.events)
    }

    @Test fun internalReopenDuringPreparationDiscardsTheRequestWithoutBlockingLaterPlay() {
        val (player, request) = deferredResume()
        player.reopenVersion++
        assertFalse(request.stillCurrent())
        request.complete(false)
        assertTrue(player.events.isEmpty())
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("play"), player.events)
    }

    @Test fun seekPreviewCancelsDeferredResume() =
        assertDeferredResumeCancelled(BackgroundPlaybackSession::userSeek)

    @Test fun stopCancelsDeferredResume() =
        assertDeferredResumeCancelled { BackgroundPlaybackSession.stop() }

    @Test fun failedSeekStillHonoursTheCurrentPlayRequestAtTheOldPosition() {
        val (player, request) = deferredResume()
        request.complete(false)
        assertEquals(listOf("play"), player.events)
        assertEquals(60_000L, player.positionMs)
        assertTrue(player.playing)
    }

    @Test fun rendererReplacementClearsAnArmedPauseJump() {
        val previous = acquire()
        pauseLongEnough()
        val replacement = acquire(backend = "other-renderer")
        assertTrue(previous.released)
        assertFalse(replacement.playing)
        replacement.events.clear() // The normal renderer hand-off restored its position and pause.
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("play"), replacement.events)
        assertEquals(60_000L, replacement.positionMs)
    }

    @Test fun rendererReplacementInvalidatesDelayedPreparationFromItsPredecessor() {
        val (_, request) = deferredResume()
        val replacement = acquire(backend = "other-renderer")
        assertFalse(request.stillCurrent())
        replacement.events.clear()
        request.complete(true)
        assertTrue(replacement.events.isEmpty())
        assertFalse(replacement.playing)
    }

    @Test fun internalStreamReopenDoesNotReuseTheEarlierPause() {
        val player = acquire()
        pauseLongEnough()
        player.reopenVersion++
        player.events.clear()
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("play"), player.events)
    }

    @Test fun audioAndSpotifyNeverGetVideoPauseRewind() {
        for (item in listOf(metadata(hasVideo = false), metadata(source = "spotify"))) {
            val player = acquire(item)
            pauseLongEnough()
            player.events.clear()
            BackgroundPlaybackSession.userPlay()
            assertEquals(listOf("play"), player.events)
            assertEquals(60_000L, player.positionMs)
            BackgroundPlaybackSession.stop()
        }
    }

    @Test fun aSourceCallbackAloneDoesNotMakeAnUnseekableFileSeekable() {
        val player = acquire()
        player.seekable = false
        val owner = Any().also(sourceOwners::add)
        var requests = 0
        CompanionPlaybackControls.update(owner, "pause-resume-test", CompanionPlaybackControls.SourceControls(
            resumeSeek = { _, _, complete -> requests++; complete(false) },
        ))
        assertFalse(BackgroundPlaybackSession.resumeCapabilities().pauseRewind)
        pauseLongEnough()
        BackgroundPlaybackSession.userPlay()
        assertEquals(0, requests)
        assertEquals(listOf("pause", "play"), player.events)
    }

    @Test fun aRealServerReloadCanResumeWithoutANativeSeekIndex() {
        val player = acquire()
        player.seekable = false
        val owner = Any().also(sourceOwners::add)
        CompanionPlaybackControls.update(owner, "pause-resume-test", CompanionPlaybackControls.SourceControls(
            resumeSeekCanReload = true,
            resumeSeek = { target, stillCurrent, complete ->
                assertTrue(stillCurrent())
                player.seekTo(target)
                complete(true)
            },
        ))
        assertTrue(BackgroundPlaybackSession.resumeCapabilities().pauseRewind)
        pauseLongEnough()
        BackgroundPlaybackSession.userPlay()
        assertEquals(listOf("pause", "seek:55000", "play"), player.events)
    }
}
