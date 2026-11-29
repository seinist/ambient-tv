package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class OsdToolButtonsTest {
    private val tools = listOf(OsdButton.SCREENSHOT, OsdButton.BOOKMARK, OsdButton.AB_REPEAT, OsdButton.FRAME_STEP,
        OsdButton.LYRICS, OsdButton.TOOLS)

    @Test fun toolButtonsStartHiddenAndCanBeSwitchedOn() {
        tools.forEach { button ->
            assertTrue(button.optIn)
            assertFalse(osdButtonVisible(button, OsdPlayer.MEDIA, emptySet()))
            assertTrue(osdButtonVisible(button, OsdPlayer.MEDIA, setOf("+MEDIA/${button.name}")))
        }
    }

    @Test fun videoPlayersOfferTheToolsSpotifyDoesNot() {
        listOf(OsdPlayer.MEDIA, OsdPlayer.YOUTUBE, OsdPlayer.LIVE_TV).forEach { assertTrue(it.buttons.containsAll(tools)) }
        assertTrue(OsdPlayer.SPOTIFY.buttons.none { it in tools })
    }

    @Test fun youtubeOffersPreviousAndNextInItsOsdSettings() {
        assertTrue(OsdButton.NEXT in OsdPlayer.YOUTUBE.buttons)
        assertTrue(osdButtonVisible(OsdButton.NEXT, OsdPlayer.YOUTUBE, emptySet()))
    }

    @Test fun radioFavoriteStartsVisibleAndCanBeHiddenIndependently() {
        assertTrue(OsdButton.FAVORITE in OsdPlayer.RADIO.buttons)
        assertFalse(OsdButton.FAVORITE.optIn)
        assertTrue(osdButtonVisible(OsdButton.FAVORITE, OsdPlayer.RADIO, emptySet()))
        assertFalse(osdButtonVisible(OsdButton.FAVORITE, OsdPlayer.RADIO, setOf("RADIO/FAVORITE")))
        assertTrue(osdButtonVisible(OsdButton.FAVORITE, OsdPlayer.YOUTUBE, setOf("RADIO/FAVORITE")))
    }

    @Test fun audioOnlyOmitsVideoDiagnosticsAndDoesNotCreateEmptyInformationSection() {
        val informationOnly = listOf(OsdButton.STATS, OsdButton.FPS)
        assertTrue(filterVideoOnlyOsdButtons(informationOnly, hasVideo = false).isEmpty())
        val videoOnly = informationOnly + OsdButton.PLAY_FROM_START
        assertEquals(videoOnly, filterVideoOnlyOsdButtons(videoOnly, hasVideo = true))
        assertEquals(listOf(OsdButton.SLEEP), filterVideoOnlyOsdButtons(videoOnly + OsdButton.SLEEP, hasVideo = false))
        assertFalse(OsdButton.STATS in OsdPlayer.RADIO.buttons)
        assertFalse(OsdButton.FPS in OsdPlayer.RADIO.buttons)
    }

    @Test fun performanceIsOptInForEveryPlayerIncludingAudioOnly() {
        OsdPlayer.entries.forEach { player ->
            assertTrue(OsdButton.PERFORMANCE in player.buttons)
            assertFalse(osdButtonVisible(OsdButton.PERFORMANCE, player, emptySet()))
            assertTrue(osdButtonVisible(OsdButton.PERFORMANCE, player, setOf("+GAMES/PERFORMANCE")))
        }
        assertEquals(listOf(OsdButton.PERFORMANCE),
            filterVideoOnlyOsdButtons(listOf(OsdButton.PERFORMANCE, OsdButton.FPS, OsdButton.STATS), false))
    }

    @Test fun youtubePreviousAndNextVisibilityIsIndependentOfOtherPlayers() {
        val hidden = setOf("YOUTUBE/NEXT")
        assertFalse(osdButtonVisible(OsdButton.NEXT, OsdPlayer.YOUTUBE, hidden))
        assertTrue(osdButtonVisible(OsdButton.NEXT, OsdPlayer.MEDIA, hidden))
        assertTrue(osdButtonVisible(OsdButton.NEXT, OsdPlayer.SPOTIFY, hidden))
    }
}
