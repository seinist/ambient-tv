package com.ambient.tv.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAmbientStartTest {
    @Test fun serverShelvesStayWhileOfflineOnlyWebFeedsHide() {
        val hidden = homeHiddenSystems(setOf("plex", "tvheadend", "romm", "youtube", "radio"))
        assertEquals(setOf("youtube", "radio"), hidden)
        assertTrue(homeRowVisible("plex.continue", hidden) { true })
        assertFalse(homeRowVisible("radio.favorites", hidden) { true })
    }

    @Test fun theStartSceneKeepsOnlyRealBackdrops() {
        assertNull(HomeStartScene.of(HomeHeroContent("livetv:a", "Channel", artworkUrl = "https://x/logo.png", artworkIsLogo = true)))
        assertNull(HomeStartScene.of(HomeHeroContent("plex:1", "Film")))
        val scene = HomeStartScene.of(HomeHeroContent("plex:1", "Film", artworkUrl = "https://x/art.jpg"))
        assertEquals("https://x/art.jpg", scene?.asHero()?.artworkUrl)
    }
}
