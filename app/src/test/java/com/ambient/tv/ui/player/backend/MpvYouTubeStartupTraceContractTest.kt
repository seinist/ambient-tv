package com.ambient.tv.ui.player.backend

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source contracts for the native-owner/Compose boundary; not a presentation or device test. */
class MpvYouTubeStartupTraceContractTest {
    private fun source(path: String) = File("src/main/java/com/ambient/tv/ui/$path").readText()

    @Test fun launchTraceReachesNativeOwnerWithoutBecomingAControllerIdentityKey() {
        val youtube = source("youtube/YouTubePlayerScreen.kt").substringAfter("private fun YouTubeMpvPlayback(")
        val view = source("player/backend/MpvPlaybackView.kt")
        val controller = source("player/backend/MpvPlaybackController.kt")
        assertTrue(youtube.contains("startupTraceNs = playback.startupStartedNs"))
        assertTrue(youtube.contains("controller.startupTraceNs == playback.startupStartedNs"))
        assertTrue(youtube.contains("LaunchedEffect(controller, snapshot.isPlaying, playback.startupStartedNs)"))
        assertTrue(view.contains("startupTraceNs = startupTraceNs"))
        assertTrue(controller.contains("expectedLibraryVideo, preparationState, startupTraceNs, processingGuard)"))
        val key = view.substringAfter("val key = listOf(").substringBefore('\n')
        assertFalse(key.contains("startupTraceNs"))
    }

    @Test fun releaseGateIsNotBypassedForDiagnostics() {
        val controller = source("player/backend/MpvPlaybackController.kt")
        val init = controller.substringAfter("mailbox.submit(\"initialize\")").substringBefore("main.post(tick)")
        val settled = init.indexOf("\"release_gate_settled\"")
        val guard = init.indexOf("PreviousReleaseOutcome.BLOCKED, PreviousReleaseOutcome.TIMED_OUT")
        val create = init.indexOf("engine = MpvPlaybackEngine(")
        assertTrue(settled >= 0 && settled < guard && guard < create)
        assertTrue(init.substring(guard, create).contains("return@submit"))
    }

    @Test fun nativeRestartIsNotReportedAsAnActualPicture() {
        val engine = source("player/backend/MpvPlaybackEngine.kt")
        val restart = engine.substringAfter("MPV_EVENT_PLAYBACK_RESTART ->").substringBefore("MPV_EVENT_VIDEO_RECONFIG ->")
        assertTrue(restart.contains("\"native_playback_restart\""))
        assertTrue(restart.contains("fileReady && startupRestartAt != 0L"))
        assertTrue(restart.contains("startupRestartAt = 0L"))
        assertFalse(restart.contains("\"first_picture_observed\""))
        assertFalse(restart.contains("\"first_frame_callback\""))
        assertTrue(engine.contains("\"native_file_loaded\""))
        assertTrue(engine.contains("\"native_initialized\""))
        assertTrue(engine.contains("native_open_ns="))
    }
}
