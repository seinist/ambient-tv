package com.ambient.tv.ui.player

import com.ambient.tv.ui.player.BackgroundPlaybackSession.Snapshot
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackUiProjectionTest {
    @Test fun toolMetadataAndSubtitleOwnerIgnoreTransportButKeepExactReplacementIdentity() = runBlocking {
        val first = PlaybackMetadata(route = "player", title = "title", source = "plex", mediaId = "1",
            sourceAccessIdentity = "account-a")
        val edited = first.copy(title = "renamed", timelineOffsetMs = 123)
        val accountSwitch = edited.copy(sourceAccessIdentity = "account-b")
        val active = Snapshot(metadata = first, generation = 1)
        val sameTitleNewRenderer = active.copy(metadata = edited, generation = 2)
        val sequence = listOf(Snapshot(), active) + (0 until 5000).map {
            active.copy(status = PlaybackStatus(positionMs = it.toLong(), playing = it % 2 == 0))
        } + listOf(active.copy(metadata = edited), sameTitleNewRenderer,
            sameTitleNewRenderer.copy(metadata = accountSwitch), Snapshot(generation = 3))
        assertEquals(listOf(null, first, edited, accountSwitch, null),
            sequence.asFlow().playbackToolMetadata().toList())
        assertEquals(listOf(0L, 1L, 2L, 3L), sequence.asFlow().playbackUiGenerations().toList())
    }
    @Test fun toolOwnerObservesEqualMetadataHandoffsAndSuppressesPositionTicks() = runBlocking {
        val metadata = PlaybackMetadata(route = "player", title = "title", source = "plex", mediaId = "1")
        val first = Snapshot(metadata = metadata, generation = 1, wantsToPlay = true)
        val handoff = first.copy(generation = 2, replacingSource = true)
        val replacement = handoff.copy(replacingSource = false)
        val stop = Snapshot(generation = 3)
        val ticks = (0 until 5000).map { first.copy(status = PlaybackStatus(positionMs = it.toLong())) }
        val owners = (listOf(first) + ticks + listOf(handoff, replacement, stop))
            .asFlow().playbackToolOwners().toList()
        assertEquals(listOf(first, handoff, replacement, stop).map { it.playbackToolOwner() }, owners)
        assertTrue(owners[0].canAct)
        assertFalse(owners[1].canAct)
        assertTrue(owners[2].canAct)
        assertFalse(owners[3].canAct)
        assertNotEquals(owners[0], owners[2])
    }
}
