package com.ambient.tv.ui.display

import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.PlaybackMetadata
import com.ambient.tv.ui.player.PlaybackStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiHdrWorkDemandTest {
    private val empty = BackgroundPlaybackSession.Snapshot()
    private val video = empty.copy(
        metadata = PlaybackMetadata("route", "title", source = "plex", mediaId = "id"),
        backend = "vlc", generation = 1L, status = PlaybackStatus(playing = true),
    )

    @Test fun idleAndAudioOnlyDoNotPollButVideoHandoffsAndAmbientOwnersWakeImmediately() = runTest {
        val snapshots = MutableStateFlow(empty)
        val owners = MutableStateFlow<Any?>(null)
        var samples = 0
        var idle = 0
        val job = backgroundScope.launch {
            observeUiHdrWorkDemand(snapshots, owners, false, { idle++ }, { samples++; true })
        }
        runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(1, idle); assertEquals(0, samples)
        snapshots.value = video.copy(metadata = video.metadata!!.copy(hasVideo = false))
        runCurrent(); advanceTimeBy(1_000); runCurrent()
        assertEquals(1, idle); assertEquals(0, samples)
        snapshots.value = video; runCurrent()
        assertEquals(1, samples)
        advanceTimeBy(250)
        snapshots.value = video.copy(status = video.status.copy(positionMs = 250, playing = false))
        runCurrent(); assertEquals(1, samples)
        advanceTimeBy(250); runCurrent(); assertEquals(2, samples)
        snapshots.value = video.copy(backend = "mpv", generation = 2L); runCurrent()
        assertEquals(3, samples)
        owners.value = Any(); runCurrent()
        assertEquals(4, samples)
        snapshots.value = empty; runCurrent()
        assertEquals(4, samples)
        advanceTimeBy(500); runCurrent(); assertEquals(5, samples)
        owners.value = Any(); runCurrent(); assertEquals(6, samples)
        owners.value = null; runCurrent(); assertEquals(2, idle)
        advanceTimeBy(10_000); runCurrent(); assertEquals(6, samples)
        job.cancel()
    }

    @Test fun forceDoesNotRestartOnPlaybackOrAmbientChangesAndCancelsWithLifecycle() = runTest {
        val snapshots = MutableStateFlow(empty)
        val owners = MutableStateFlow<Any?>(null)
        var samples = 0
        val job = backgroundScope.launch {
            observeUiHdrWorkDemand(snapshots, owners, true, { error("Force must not become idle") }, { samples++; true })
        }
        runCurrent(); assertEquals(1, samples)
        advanceTimeBy(250)
        snapshots.value = video; owners.value = Any(); runCurrent()
        assertEquals(1, samples)
        advanceTimeBy(250); runCurrent(); assertEquals(2, samples)
        job.cancel(); runCurrent()
        advanceTimeBy(10_000); runCurrent(); assertEquals(2, samples)
    }
}
