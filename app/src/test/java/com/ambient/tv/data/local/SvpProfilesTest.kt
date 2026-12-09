package com.ambient.tv.data.local

import com.ambient.tv.ui.player.SVP_PROFILE_CHOICE
import com.ambient.tv.ui.player.svpApplyPresetChoice
import com.ambient.tv.ui.player.svpPresetKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SvpProfilesTest {
    private val device = SvpOptions(backend = 2, threads = 4, copyBackChosen = true, processingScale = 2, block = 16)
    private val anime = SvpProfile("a", "Anime", "quality", device)

    @Test fun profileCarriesDeviceSettingsAndLinks() {
        val (mode, options) = svpApplyPresetChoice(SVP_PROFILE_CHOICE + "a", "light", SvpOptions(), listOf(anime))
        assertEquals("quality", mode)
        assertEquals(2, options.backend); assertTrue(options.copyBackChosen); assertEquals(SvpOptions.SVP_SEAMLESS_WARM, options.seamless)
        assertEquals("a", options.profileId)
        assertEquals(SVP_PROFILE_CHOICE + "a", svpPresetKey(mode, options, listOf(anime)))
        assertTrue(svpProfileMatches(mode, options, anime))
        assertFalse(svpProfileMatches(mode, options.copy(threads = 2), anime))
    }

    @Test fun fixedPresetEndsTheLink() {
        val linked = device.copy(profileId = "a")
        assertNull(svpApplyPresetChoice("balanced", "quality", linked, listOf(anime)).second.profileId)
        assertNull(svpApplyPresetChoice("off", "quality", linked, listOf(anime)).second.profileId)
        // A deleted profile shows as the preset it is based on.
        assertEquals("custom", svpPresetKey("quality", linked, emptyList()))
    }

    @Test fun relinkFollowsUpdatesAndFallsBackAfterDelete() {
        val stored = MpvImageOptions(svpMode = "quality", svp = device.copy(profileId = "a"))
        val updated = anime.copy(mode = "light", svp = device.copy(threads = 8))
        val relinked = stored.relinkedSvp(listOf(updated), "a")
        assertEquals("light", relinked.svpMode); assertEquals(8, relinked.svp.threads); assertEquals("a", relinked.svp.profileId)
        val deleted = stored.relinkedSvp(emptyList(), "a")
        assertEquals("balanced", deleted.svpMode); assertEquals(SvpOptions(), deleted.svp)
        val other = MpvImageOptions(svpMode = "light")
        assertEquals(other, other.relinkedSvp(emptyList(), "a"))
    }

    @Test fun namesStayUniqueAndProfilesNormalise() {
        assertEquals("anime 2", uniqueSvpProfileName("anime", listOf(anime)))
        assertEquals("Anime", uniqueSvpProfileName("Anime", listOf(anime), except = "a"))
        val odd = SvpProfile("x", "  ", "off", SvpOptions(profileId = "y")).normalized()
        assertEquals("SVP", odd.name); assertEquals("balanced", odd.mode); assertNull(odd.svp.profileId)
        assertEquals(listOf("Anime", "Sport/50 Hz"), SvpProfile.templates.map { it.name })
    }
}
