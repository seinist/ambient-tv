package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.BackgroundPlaybackSession.Snapshot
import com.ambient.tv.ui.player.PlaybackMetadata
import com.ambient.tv.ui.player.PlaybackStatus
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackDiagnosticsScopeTest {
    @Test fun combinedSampleRejectsRetirementAndReopenDuringRead() {
        var current = true
        var generation = 1
        var reads = 0
        fun sample(read: () -> String) =
            readOwnedPlaybackSample({ current }, { generation }) { reads++; read() }
        assertEquals("valid", sample { "valid" })
        current = false
        assertNull(sample { error("retired renderer read") })
        assertEquals(1, reads)
        current = true
        assertNull(sample { current = false; "stale" })
        current = true
        assertNull(sample { generation++; "mixed generation" })
        assertEquals("new", sample { "new" })
        assertEquals(4, reads)
    }

    @Test fun optionalSamplingRequiresSameActiveSessionAndExactRenderer() {
        val scope = PlaybackDiagnosticsScope(1L, active = true, replacingSource = false, hasVideo = true)
        val renderer = String(charArrayOf('r'))
        val equalButDifferent = String(charArrayOf('r'))
        assertTrue(scope.ownsRenderer(scope.copy(), renderer, renderer))
        assertFalse(scope.ownsRenderer(scope, renderer, equalButDifferent))
        assertFalse(scope.ownsRenderer(scope, null, null))
        assertFalse(scope.ownsRenderer(scope.copy(generation = 2L), renderer, renderer))
        assertFalse(scope.ownsRenderer(scope.copy(replacingSource = true), renderer, renderer))
        assertFalse(scope.ownsRenderer(scope.copy(active = false), renderer, renderer))
        assertFalse(scope.ownsRenderer(scope.copy(hasVideo = false), renderer, renderer))
        val inactive = scope.copy(active = false)
        assertFalse(inactive.ownsRenderer(inactive, renderer, renderer))
    }

    @Test fun transportTicksDoNotInvalidateDiagnosticsButOwnershipChangesDo() = runBlocking {
        val video = PlaybackMetadata(route = "player", title = "title", source = "plex", mediaId = "1")
        val initial = Snapshot()
        val playing = Snapshot(metadata = video, generation = 1, wantsToPlay = true)
        val replacing = playing.copy(replacingSource = true)
        val replacement = playing.copy(generation = 2)
        val audio = replacement.copy(metadata = video.copy(hasVideo = false))
        val stop = Snapshot(generation = 3)
        val ticks = (0 until 10_000).map {
            playing.copy(status = PlaybackStatus(positionMs = it.toLong(), playing = it % 2 == 0),
                requestedTimelinePositionMs = it.toLong(), focusPauseEpoch = it.toLong())
        }
        val actual = (listOf(initial, playing) + ticks + listOf(replacing, replacement, audio, stop))
            .asFlow().diagnosticsScopes().toList()
        assertEquals(listOf(initial, playing, replacing, replacement, audio, stop).map { it.diagnosticsScope() }, actual)
        assertFalse(actual[0].canSample)
        assertTrue(actual[1].hasVideo)
        assertFalse(actual[2].canSample)
        assertTrue(actual[3].canSample)
        assertFalse(actual[4].hasVideo)
        assertTrue(actual[4].canSample)
        assertFalse(actual[5].canSample)
    }
}
