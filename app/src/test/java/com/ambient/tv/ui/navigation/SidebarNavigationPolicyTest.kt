package com.ambient.tv.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SidebarNavigationPolicyTest {
    @Test fun moonlightOnlyKeepsHomeSearchAndHostSectionReachable() {
        assertTrue(sidebarShowsGlobalSearch(false, false, false, false, false, false, moonlightConfigured = true))
        assertTrue(sidebarShowsHome(false, false, false, false, false, false, moonlightConfigured = true))
        val route = Destinations.moonlightSection("host:abc")
        assertEquals(route, sidebarConcreteRoute(Destinations.MOONLIGHT_SECTION, sectionKey = "host:abc"))
        assertTrue(isParameterizedSidebarRoute(route))
        assertFalse(isParameterizedSidebarRoute(Destinations.MOONLIGHT))
    }

    @Test fun gamingSidebarUsesTheActualSectionAndParentDuringCatalogRefresh() {
        assertEquals("games", sidebarGameSystemId(Destinations.GAME_LIBRARY_SECTION))
        assertEquals("romm", sidebarGameSystemId(Destinations.ROMM_SECTION))
        assertEquals("games", sidebarGameSystemId(Destinations.GAME_LIBRARY))
        assertEquals("romm", sidebarGameSystemId(Destinations.ROMM))
        assertEquals(null, sidebarGameSystemId(Destinations.HOME))
    }

    @Test fun restoresRememberedChildEvenAfterListReordering() {
        assertEquals("series", chooseSidebarChild(listOf("music", "series", "home"), "series", "home"))
    }
    @Test fun removedChildFallsBackToActiveThenFirstAvailable() {
        assertEquals("home", chooseSidebarChild(listOf("music", "home"), "deleted", "home"))
        assertEquals("music", chooseSidebarChild(listOf("music", "home"), "deleted", "hidden"))
        assertNull(chooseSidebarChild(emptyList(), "deleted", "hidden"))
    }
    @Test fun reorderMovesPastDisabledSystemsWithoutDroppingThem() {
        assertEquals(listOf("spotify", "plex", "jellyfin", "youtube", "tvheadend"),
            reorderedSidebarSystems(listOf("plex", "jellyfin", "youtube", "spotify", "tvheadend"),
                "spotify", -1, listOf("plex", "spotify")))
    }
    @Test fun orderBoundariesAndUnknownSystemsAreSafe() {
        val order = listOf("plex", "youtube")
        assertEquals(order, reorderedSidebarSystems(order, "plex", -1, order))
        assertEquals(order, reorderedSidebarSystems(order, "youtube", 1, order))
        assertEquals(order, reorderedSidebarSystems(order, "missing", 1, order))
    }

    @Test fun contentHandoffWaitsForTheSelectedRoute() {
        assertFalse(sidebarContentHandoffReady(true, true, "plex", "home"))
        assertTrue(sidebarContentHandoffReady(true, true, "home", "home"))
        assertTrue(sidebarContentHandoffReady(true, true, "plex", null))
        assertFalse(sidebarContentHandoffReady(true, false, "home", "home"))
        assertFalse(sidebarContentHandoffReady(false, true, "home", "home"))
    }

    @Test fun contentFocusCanLeaveTheRailBeforeTheDestinationIsReady() {
        assertTrue(sidebarContentFocusAllowed(true, "home", "home"))
        assertTrue(sidebarContentFocusAllowed(true, "plex", null))
        assertFalse(sidebarContentFocusAllowed(true, "plex", "home"))
        assertFalse(sidebarContentFocusAllowed(false, "home", "home"))
        assertFalse(sidebarContentHandoffReady(true, false, "home", "home"))
    }

    @Test fun globalSearchHiddenWhenOnlyFilesWouldBeAvailable() {
        assertFalse(
            sidebarShowsGlobalSearch(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyCanSearch = false,
            ),
        )
    }


    @Test fun globalSearchShownForConfiguredMediaBackends() {
        assertTrue(
            sidebarShowsGlobalSearch(
                plexConfigured = true,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyCanSearch = false,
            ),
        )
        assertTrue(
            sidebarShowsGlobalSearch(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = true,
                youtubeEnabled = false,
                spotifyCanSearch = false,
            ),
        )
        assertTrue(
            sidebarShowsGlobalSearch(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = true,
                spotifyCanSearch = false,
            ),
        )
        // Spotify toggle alone is not enough — SearchViewModel needs auth + native.
        assertFalse(
            sidebarShowsGlobalSearch(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyCanSearch = false,
            ),
        )
        assertTrue(
            sidebarShowsGlobalSearch(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyCanSearch = true,
            ),
        )
    }

    @Test fun globalSearchShownForSearchableTelegramOnly() {
        assertTrue(sidebarShowsGlobalSearch(
            plexConfigured = false, jellyfinConfigured = false, embyConfigured = false,
            tvheadendConfigured = false, youtubeEnabled = false, spotifyCanSearch = false,
            telegramCanSearch = true,
        ))
        assertFalse(sidebarShowsGlobalSearch(
            plexConfigured = false, jellyfinConfigured = false, embyConfigured = false,
            tvheadendConfigured = false, youtubeEnabled = false, spotifyCanSearch = false,
            telegramCanSearch = com.ambient.tv.data.telegram.telegramSearchAvailable(
                nativeBuild = false, enabled = true, authorized = true),
        ))
    }

    @Test fun homeHiddenForFilesOnlySetup() {
        assertFalse(
            sidebarShowsHome(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyEnabled = false,
            ),
        )
        assertTrue(
            sidebarShowsHome(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyEnabled = true,
            ),
        )
    }

    @Test fun radioHomeShortcutMakesHomeAvailableWithoutOtherSystems() {
        assertFalse(
            sidebarShowsHome(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyEnabled = false,
                radioHomeEnabled = false,
            ),
        )
        assertTrue(
            sidebarShowsHome(
                plexConfigured = false,
                jellyfinConfigured = false,
                embyConfigured = false,
                tvheadendConfigured = false,
                youtubeEnabled = false,
                spotifyEnabled = false,
                radioHomeEnabled = true,
            ),
        )
    }

    @Test fun parameterizedRoutesResolveToTheVisibleSidebarEntry() {
        assertEquals("youtube_feed/history", sidebarConcreteRoute(Destinations.YOUTUBE_FEED, youtubeFeedKey = "history"))
        assertEquals("trailers/feed/MOVIES", sidebarConcreteRoute(Destinations.TRAILER_FEED, trailerFeedKey = "MOVIES"))
        assertEquals("dlna/server-1", sidebarConcreteRoute(Destinations.DLNA_SERVER, dlnaServerId = "server-1"))
        assertEquals("radio_section/favorites", sidebarConcreteRoute(Destinations.RADIO_SECTION, radioSectionKey = "favorites"))
    }

    @Test fun everyConcreteSidebarChildUsesArgumentAwareNavigation() {
        listOf(
            "section/movies",
            "youtube_feed/history",
            "trailers/feed/MOVIES",
            "spotify_section/liked",
            "radio_section/favorites",
            "live_tv/guide?sourceId=iptv%3Aone",
            "game_library/snes",
            "files_source/nas",
            "dlna/server-1",
        ).forEach { assertTrue(it, isParameterizedSidebarRoute(it)) }
        assertFalse(isParameterizedSidebarRoute(Destinations.HOME))
    }
}
