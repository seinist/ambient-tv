package com.ambient.tv.ui.common

import com.ambient.tv.ui.navigation.Destinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InPlaceSectionSelectionTest {
    @Test fun moonlightRoutesAcceptOnlyValidSections() {
        assertEquals("all", moonlightSectionKeyOfRoute(Destinations.MOONLIGHT))
        assertEquals("favorites", moonlightSectionKeyOfRoute("moonlight/favorites"))
        assertEquals("host:pc-42", moonlightSectionKeyOfRoute("moonlight/host%3Apc-42"))
        assertNull(moonlightSectionKeyOfRoute("moonlight/host%3A"))
        assertNull(moonlightSectionKeyOfRoute("moonlight/host%3A..%2Fpc"))
        assertNull(moonlightSectionKeyOfRoute("moonlight/%zz"))
        assertNull(moonlightSectionKeyOfRoute("moonlight/unrecognized"))
        assertNull(moonlightSectionKeyOfRoute(Destinations.HOME))
        assertTrue(sectionSwitchesInPlace(Destinations.MOONLIGHT_SECTION, MOONLIGHT_SECTION_ROUTES, "all", "host:pc-42"))
        assertFalse(sectionSwitchesInPlace(Destinations.HOME, MOONLIGHT_SECTION_ROUTES, "all", "host:pc-42"))
    }

    @Test fun rootRoutesMeanTheDefaultSection() {
        assertEquals("recent", telegramSectionKeyOfRoute(Destinations.TELEGRAM))
        assertEquals("channel:42", telegramSectionKeyOfRoute("telegram_section/channel%3A42"))
        assertNull(telegramSectionKeyOfRoute(Destinations.RADIO))
        assertEquals("popular", radioSectionKeyOfRoute(Destinations.RADIO))
        assertEquals("favorites", radioSectionKeyOfRoute("radio_section/favorites"))
        assertNull(radioSectionKeyOfRoute(Destinations.HOME))
        assertEquals("all", gameSectionKeyOfRoute(Destinations.GAME_LIBRARY))
        assertEquals("nds", gameSectionKeyOfRoute("game_library/nds"))
        assertEquals("all", rommSectionKeyOfRoute(Destinations.ROMM))
        assertEquals("platform:42", rommSectionKeyOfRoute("romm/platform%3A42"))
        assertNull(gameSectionKeyOfRoute(Destinations.ROMM))
        assertNull(rommSectionKeyOfRoute(Destinations.GAME_LIBRARY))
    }

    @Test fun switchesInPlaceOnlyOnTheLiveScreenAndForAnotherSection() {
        assertTrue(sectionSwitchesInPlace(Destinations.TELEGRAM, TELEGRAM_SECTION_ROUTES, "recent", "videos"))
        assertTrue(sectionSwitchesInPlace(Destinations.RADIO_SECTION, RADIO_SECTION_ROUTES, "favorites", "popular"))
        assertFalse(sectionSwitchesInPlace(Destinations.TELEGRAM, TELEGRAM_SECTION_ROUTES, "recent", "recent"))
        assertFalse(sectionSwitchesInPlace(Destinations.HOME, TELEGRAM_SECTION_ROUTES, "recent", "videos"))
        assertFalse(sectionSwitchesInPlace(Destinations.RADIO, RADIO_SECTION_ROUTES, null, "favorites"))
        assertTrue(sectionSwitchesInPlace(Destinations.GAME_LIBRARY_SECTION, GAME_SECTION_ROUTES, "nds", "snes"))
        assertTrue(sectionSwitchesInPlace(Destinations.ROMM, ROMM_SECTION_ROUTES, "all", "recent"))
        assertFalse(sectionSwitchesInPlace(Destinations.GAME_PLAYER, GAME_SECTION_ROUTES, "nds", "snes"))
        assertFalse(sectionSwitchesInPlace(Destinations.ROMM, GAME_SECTION_ROUTES, "all", "recent"))
    }

    @Test fun onlyTheOwnerClearsItsSection() {
        val selection = InPlaceSectionSelection()
        val first = Any()
        val second = Any()
        selection.show(first, "recent")
        selection.show(second, "videos")
        selection.hide(first)
        assertEquals("videos", selection.displayed.value?.second)
        selection.hide(second)
        assertNull(selection.displayed.value)
        selection.request("audio")
        selection.request("audio")
        assertEquals(2L, selection.requests.value?.serial)
        assertEquals("audio", selection.requests.value?.key)
    }
}
