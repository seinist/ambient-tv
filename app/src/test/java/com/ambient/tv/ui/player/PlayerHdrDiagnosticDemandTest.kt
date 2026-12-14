package com.ambient.tv.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerHdrDiagnosticDemandTest {
    private val video = PlaybackMetadata("route", "title", source = "plex", mediaId = "id")
    private val playing = BackgroundPlaybackSession.Snapshot(
        metadata = video, backend = "vlc", generation = 1L,
        status = PlaybackStatus(playing = true),
    )

    @Test fun audioOnlyEndedErrorAndOwnerlessHandoffDoNotDemandSampling() {
        assertNull(BackgroundPlaybackSession.Snapshot().hdrDiagnosticDemand())
        assertNull(playing.copy(metadata = null, replacingSource = true).hdrDiagnosticDemand())
        assertNull(playing.copy(metadata = video.copy(hasVideo = false)).hdrDiagnosticDemand())
        assertNull(playing.copy(status = playing.status.copy(ended = true)).hdrDiagnosticDemand())
        assertNull(playing.copy(status = playing.status.copy(error = "failed")).hdrDiagnosticDemand())
        assertEquals(playing.hdrDiagnosticDemand(), playing.copy(status = PlaybackStatus()).hdrDiagnosticDemand())
    }

    @Test fun idleNeverPollsAndPositionUpdatesDoNotRestartTheActiveCadence() = runTest {
        val snapshots = MutableStateFlow(BackgroundPlaybackSession.Snapshot())
        val samples = mutableListOf<HdrDiagnosticDemand>()
        var inactive = 0
        val job = backgroundScope.launch {
            observeHdrDiagnosticDemand(snapshots, { inactive++ }, { samples += it })
        }
        runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(1, inactive)
        assertTrue(samples.isEmpty())

        snapshots.value = playing; runCurrent()
        assertEquals(listOf(playing.hdrDiagnosticDemand()), samples)
        repeat(9) { index ->
            advanceTimeBy(100)
            snapshots.value = playing.copy(status = playing.status.copy(positionMs = (index + 1) * 100L))
            runCurrent()
            assertEquals(1, samples.size)
        }
        advanceTimeBy(100); runCurrent()
        assertEquals(2, samples.size)

        snapshots.value = playing.copy(status = playing.status.copy(playing = false))
        runCurrent()
        assertEquals(2, samples.size)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, samples.size)

        snapshots.value = playing.copy(status = playing.status.copy(ended = true))
        runCurrent()
        assertEquals(2, inactive)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(3, samples.size)
        job.cancel()
    }

    @Test fun rendererAndGenerationHandoffsSampleImmediatelyAndCancellationStopsTheTicker() = runTest {
        val snapshots = MutableStateFlow(playing)
        val samples = mutableListOf<HdrDiagnosticDemand>()
        var inactive = 0
        val job = backgroundScope.launch {
            observeHdrDiagnosticDemand(snapshots, { inactive++ }, { samples += it })
        }
        runCurrent()
        advanceTimeBy(250)
        val replacement = playing.copy(backend = "mpv", generation = 2L)
        snapshots.value = replacement; runCurrent()
        assertEquals(listOf(playing.hdrDiagnosticDemand(), replacement.hdrDiagnosticDemand()), samples)
        advanceTimeBy(750); runCurrent()
        assertEquals(2, samples.size)
        advanceTimeBy(250); runCurrent()
        assertEquals(3, samples.size)

        val next = replacement.copy(metadata = video.copy(route = "next"), generation = 3L)
        snapshots.value = next; runCurrent()
        assertEquals(next.hdrDiagnosticDemand(), samples.last())
        assertEquals(4, samples.size)
        assertEquals(0, inactive)
        job.cancel(); runCurrent()
        snapshots.value = BackgroundPlaybackSession.Snapshot()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(4, samples.size)
        assertEquals(0, inactive)
    }
}
