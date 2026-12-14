package com.ambient.tv.ui.common

import com.ambient.tv.livetv.teletext.LiveTeletext
import com.ambient.tv.livetv.teletext.TeletextAnnouncedPage
import com.ambient.tv.ui.player.bookmarkClockSecond
import com.ambient.tv.ui.player.bookmarkTickFractions
import com.ambient.tv.ui.player.teletext.sameTeletextSubtitleOptions
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedPlaybackPanelProjectionTest {
    @Test fun seekCapabilitySamplingIsRestrictedToPagesThatDisplayIt() {
        for (panel in UnifiedPlayerPanel.entries) {
            assertEquals(panel == UnifiedPlayerPanel.SEEK, playerPanelNeedsSeekSettings(panel, false))
            assertEquals(panel == UnifiedPlayerPanel.SEEK || panel == UnifiedPlayerPanel.SETTINGS,
                playerPanelNeedsSeekSettings(panel, true))
        }
    }

    @Test fun bookmarkClockPreservesDisplayTextAndOnlyEmitsChangedSeconds() = runBlocking {
        val positions = listOf(Long.MIN_VALUE, -1L, 0L, 1L, 999L, 1000L, 1200L, 1999L,
            2000L, 1001L, 1000L, 0L, 3599999L, 3600000L, Long.MAX_VALUE)
        for (position in positions) {
            assertEquals(formatPlaybackClock(position), formatPlaybackClock(bookmarkClockSecond(position) * 1000L))
        }
        assertEquals(positions.map(::formatPlaybackClock).fold(mutableListOf<String>()) { result, text ->
            if (result.lastOrNull() != text) result.add(text)
            result
        }, positions.asFlow().map(::bookmarkClockSecond).distinctUntilChanged()
            .map { formatPlaybackClock(it * 1000L) }.toList())
    }

    @Test fun preparedBookmarkTicksRetainClampedEndpointsOrderAndDuplicates() {
        val random = Random(642)
        repeat(4000) {
            val duration = when (it % 5) {
                0 -> 0L
                1 -> -1L
                2 -> Long.MAX_VALUE
                else -> random.nextLong(1L, 300000L)
            }
            val marks = List(random.nextInt(0, 40)) { index ->
                when (index % 7) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> duration
                    3 -> 0L
                    4 -> 0L
                    else -> random.nextLong(-300000L, 600000L)
                }
            }
            val actual = bookmarkTickFractions(marks, duration)
            assertEquals(if (duration > 0) marks.size else 0, actual.size)
            if (duration > 0) for (width in listOf(0f, 137f, 1920f, 3840f)) {
                for (index in marks.indices) {
                    val previous = (marks[index].toDouble() / duration).toFloat().coerceIn(0f, 1f) * width
                    assertEquals(previous.toRawBits(), (actual[index] * width).toRawBits())
                }
            }
        }
    }

    @Test fun teletextSubtitleOptionsObserveOnlyRelevantStateChanges() = runBlocking {
        val idle = LiveTeletext.Status()
        val active = idle.copy(hasTeletext = true)
        val announced = active.copy(announced = listOf(TeletextAnnouncedPage(0x150, "deu", 2)))
        val seen = announced.copy(subtitlePagesSeen = listOf(0x151))
        val selected = seen.copy(subtitlePage = 0x151)
        val changedLanguage = selected.copy(announced = listOf(TeletextAnnouncedPage(0x150, "eng", 5)))
        assertTrue(sameTeletextSubtitleOptions(idle, idle.copy(revision = 100L, probed = true)))
        assertFalse(sameTeletextSubtitleOptions(idle, active))
        assertFalse(sameTeletextSubtitleOptions(active, announced))
        assertFalse(sameTeletextSubtitleOptions(announced, seen))
        assertFalse(sameTeletextSubtitleOptions(seen, selected))
        assertFalse(sameTeletextSubtitleOptions(selected, changedLanguage))
        assertTrue(sameTeletextSubtitleOptions(selected, selected.copy(revision = 12L, running = true)))
        val actual = listOf(idle, idle.copy(revision = 1L), active, active.copy(probed = true),
            announced, announced.copy(revision = 2L), seen, selected, selected.copy(revision = 3L),
            changedLanguage, idle).asFlow().distinctUntilChanged(::sameTeletextSubtitleOptions).toList()
        assertEquals(listOf(idle, active, announced, seen, selected, changedLanguage, idle), actual)
    }
}
