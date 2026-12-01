package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class StatisticsPanelCapabilitiesTest {
    @Test fun videoAndGameCardsDoNotLeakIntoAudioOrOtherPlayers() {
        val audio = statisticsPanelCards(video = false, game = false)
        val video = statisticsPanelCards(video = true, game = false)
        val games = statisticsPanelCards(video = false, game = true)
        val common = listOf(StatisticsCardKind.HARDWARE, StatisticsCardKind.CORES, StatisticsCardKind.THREADS)
        assertEquals(common, audio)
        assertEquals(listOf(StatisticsCardKind.FPS, StatisticsCardKind.DROPS, StatisticsCardKind.NERDS) + common, video)
        assertEquals(listOf(StatisticsCardKind.GAME, StatisticsCardKind.PACING, StatisticsCardKind.TRANSPORT) + common, games)
        val settings = statisticsPanelCards(video = false, game = false, inSettings = true)
        assertEquals((video + games).toSet(), settings.toSet())
        assertEquals(settings.size, settings.toSet().size)
        assertFalse(StatisticsCardKind.MOONLIGHT in settings)
    }
}
