package com.ambient.tv.ui.player.backend

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VlcYouTubeStartupTraceContractTest {
    private fun source(path: String) = File("src/main/java/com/ambient/tv/ui/$path").readText()

    @Test fun startupUsesImmutableLaunchWithoutRebuildingTheController() {
        val screen = source("youtube/YouTubePlayerScreen.kt").substringAfter("private fun YouTubeVlcPlayback(")
            .substringBefore("private fun YouTubeMpvPlayback(")
        val view = source("player/backend/VlcPlaybackView.kt")
        assertTrue(screen.contains("startupTraceNs = playback.startupStartedNs"))
        assertTrue(screen.contains("controller.startupTraceNs == playback.startupStartedNs"))
        assertTrue(screen.contains("controller.observeStartupPicture(playback.startupStartedNs)"))
        assertFalse(screen.contains("controller.runtimeStats()?.displayedPictures"))
        val remember = view.substringAfter("fun rememberVlcPlaybackController(")
        assertTrue(remember.contains("startupTraceNs = startupTraceNs"))
        assertFalse(remember.substringAfter("val key = listOf(").substringBefore('\n').contains("startupTraceNs"))
    }

    @Test fun pictureCounterIsBoundedToTheCurrentVideoOwnerAndReportedOnce() {
        val view = source("player/backend/VlcPlaybackView.kt")
        val sample = view.substringAfter("internal fun observeStartupPicture(").substringBefore("fun runtimeStats(")
        val read = sample.indexOf("readRuntimeCounters")
        assertTrue(read > 0)
        val guard = sample.substring(0, read)
        for (required in listOf("startupPictureReported", "traceNs != startupTraceNs",
            "BackgroundPlaybackSession.owns(this)", "released", "audioOnly", "ended", "errorMessage != null",
            "nativeMediaOpened", "openingOrRestarting", "dvPrimeActive", "hdrSceneHold.active",
            "frameDropSamples.buffering", "attachedView?.holder?.surface?.isValid != true")) {
            assertTrue(required, guard.contains(required))
        }
        // Main may remove the specialized SVP flag; the shared priming gate is authoritative.
        assertFalse(guard.contains("svpPreparing"))
        assertTrue(guard.contains("readVlcCounterInEpoch(::counterEpoch)"))
        val publish = sample.indexOf("startupPictureReported = true")
        val afterRead = sample.substring(read, publish)
        assertTrue(afterRead.contains("startupOpenedAt != openedAt"))
        assertTrue(afterRead.contains("!BackgroundPlaybackSession.owns(this)"))
        assertTrue(sample.contains("displayed == null || displayed <= 0"))
        assertTrue(sample.contains("startupPictureReported = true"))
        assertTrue(sample.contains("\"first_picture_observed\""))
        assertFalse(sample.contains("decodedVideo"))
        assertFalse(sample.contains("runtimeStats()"))
    }
}
