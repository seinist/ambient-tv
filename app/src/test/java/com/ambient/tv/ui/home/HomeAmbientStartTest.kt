package com.ambient.tv.ui.home

import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.server.ServerConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAmbientStartTest {
    private fun row(system: String, key: String) = HomeRowDefinition(id = "$system:$key", system = system, contentKey = key)

    private val definitions = listOf(row("plex", "continue"), row("plex", "recent"), row("tvheadend", "live"),
        row("radio", "favorites"), row("trailers", "popular"))
    private val keys = listOf("plex.continue", "plex.recentlyAdded", "live-tv", "radio.favorites", "trailers.popular")
    private val order = homeRowKeyOrder(definitions, homeRowKeySources(keys - "live-tv", emptyList(), hasLive = true, hasRecent = false))

    @Test fun serverShelvesStayWhileOfflineOnlyWebFeedsHide() {
        val hidden = homeHiddenSystems(setOf("plex", "tvheadend", "romm", "youtube", "radio"))
        assertEquals(setOf("youtube", "radio"), hidden)
        assertTrue(homeRowVisible("plex.continue", hidden) { true })
        assertFalse(homeRowVisible("radio.favorites", hidden) { true })
    }

    @Test fun aSleepingServerLetsTheRingStartOnTheFirstUsableRowWithoutChangingNeighbours() {
        val anchor = homeStartRowAnchor(keys, order) { it.startsWith("plex") || it == "live-tv" }
        val rotated = rotateHomeRowKeys(keys, order, anchor)
        assertEquals(listOf("radio.favorites", "trailers.popular", "plex.continue", "plex.recentlyAdded", "live-tv"), rotated)
        // Same ring: every row keeps both neighbours.
        fun neighbours(list: List<String>) = list.indices.associate { list[it] to (list[(it + 1) % list.size]) }
        assertEquals(neighbours(keys), neighbours(rotated))
    }

    @Test fun anAwakeHomeKeepsTheEditorStartAndALateEarlierRowJoinsAboveIt() {
        val anchor = homeStartRowAnchor(keys - "plex.continue" - "plex.recentlyAdded", order) { false }
        // Plex shelves arrive after the first paint: they join the ring above Live TV.
        assertEquals(listOf("live-tv", "radio.favorites", "trailers.popular", "plex.continue", "plex.recentlyAdded"),
            rotateHomeRowKeys(keys, order, anchor))
        assertEquals(keys, rotateHomeRowKeys(keys, order, homeStartRowAnchor(keys, order) { false }))
    }

    @Test fun noUsableRowStartsAtTheTopAndUnknownRowsNeverAnchor() {
        assertEquals(keys, rotateHomeRowKeys(keys, order, homeStartRowAnchor(keys, order) { true }))
        assertNull(homeStartRowAnchor(listOf("unknown.row"), order) { false })
        assertEquals(listOf("a"), rotateHomeRowKeys(listOf("a"), order, 3))
    }

    @Test fun onlyKnownSleepOrFailureMakesAServerUnusable() {
        assertFalse(homeConnectionUnusable(ServerConnectionState.Checking))
        assertFalse(homeConnectionUnusable(ServerConnectionState.Connecting))
        assertFalse(homeConnectionUnusable(ServerConnectionState.NotConfigured))
        assertTrue(homeConnectionUnusable(ServerConnectionState.SendingWakePacket))
        assertTrue(homeConnectionUnusable(ServerConnectionState.Waking(5)))
        assertTrue(homeConnectionUnusable(ServerConnectionState.WakeTimedOut))
        assertTrue(homeConnectionUnusable(ServerConnectionState.Offline))
        // Still being checked: the start row waits (bounded) instead of guessing.
        assertTrue(homeConnectionPending(ServerConnectionState.Checking))
        assertTrue(homeConnectionPending(ServerConnectionState.NotConfigured))
        assertFalse(homeConnectionPending(ServerConnectionState.Waking(1)))
        assertFalse(homeConnectionPending(ServerConnectionState.Offline))
    }

    @Test fun theStartSceneKeepsOnlyRealBackdrops() {
        assertNull(HomeStartScene.of(HomeHeroContent("livetv:a", "Channel", artworkUrl = "https://x/logo.png", artworkIsLogo = true)))
        assertNull(HomeStartScene.of(HomeHeroContent("plex:1", "Film")))
        val scene = HomeStartScene.of(HomeHeroContent("plex:1", "Film", artworkUrl = "https://x/art.jpg"))
        assertEquals("https://x/art.jpg", scene?.asHero()?.artworkUrl)
    }
}
