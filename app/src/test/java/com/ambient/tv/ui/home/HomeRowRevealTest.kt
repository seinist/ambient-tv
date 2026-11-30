package com.ambient.tv.ui.home

import com.ambient.tv.data.local.HomeRowDefinition
import org.junit.Assert.*
import org.junit.Test

class HomeRowRevealTest {
    private val definitions = listOf(
        HomeRowDefinition(system = "plex", contentKey = "continue"),
        HomeRowDefinition(system = "plex", contentKey = "recent"),
        HomeRowDefinition(system = "jellyfin", contentKey = "recent"),
        HomeRowDefinition(system = "tvheadend", contentKey = "live"),
        HomeRowDefinition(system = "radio", contentKey = "favorites"),
    )

    private fun reveal(contentIds: List<String>, hasLive: Boolean, unavailable: Set<String> = emptySet(),
                       active: Set<String> = definitions.map { it.system }.toSet()): List<String> {
        val visible = contentIds.filter { homeRowVisible(it, unavailable) { it in active } }
        return orderedHomeRowKeys(definitions, visible, emptyList(),
            hasLive && "tvheadend" !in unavailable && "tvheadend" in active, false)
    }

    @Test fun missingEarlierCachedRowDoesNotBlockLaterRows() {
        assertEquals(listOf("jellyfin.recentlyAdded", "live-tv", "radio.favorites"),
            reveal(listOf("jellyfin.recentlyAdded", "radio.favorites"), true))
        assertEquals(listOf("plex.continue", "jellyfin.recentlyAdded", "live-tv"),
            reveal(listOf("plex.continue", "jellyfin.recentlyAdded"), true))
    }

    @Test fun unavailableProviderDisappearsWithoutChangingItsSavedCatalog() {
        val cached = listOf("plex.continue", "plex.recentlyAdded", "jellyfin.recentlyAdded", "radio.favorites")
        assertEquals(listOf("jellyfin.recentlyAdded", "radio.favorites"),
            reveal(cached, true, setOf("plex", "tvheadend")))
        assertEquals(listOf("plex.continue", "plex.recentlyAdded", "jellyfin.recentlyAdded", "live-tv", "radio.favorites"),
            reveal(cached, true))
    }

    @Test fun checkingOrWakingIsNotAnOutageAndDisabledSystemsStayHidden() {
        val cached = listOf("plex.continue", "jellyfin.recentlyAdded", "radio.favorites")
        assertEquals(listOf("plex.continue", "jellyfin.recentlyAdded", "radio.favorites"),
            reveal(cached, false))
        assertEquals(listOf("radio.favorites"), reveal(cached, true, active = setOf("radio")))
    }

    @Test fun scheduledProgrammesRemainIndependentOfServerState() {
        assertTrue(homeRowVisible(HOME_PROGRAMME_REMINDER_ROW, setOf("tvheadend")) { false })
    }
}
