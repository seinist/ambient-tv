package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourcePageTabsTest {
    @Test
    fun sectionHeadingsStartTheirTab() {
        assertEquals(SourceTab.CONNECTION, sourceTabForSection("plex-connection-section"))
        assertEquals(SourceTab.CONNECTION, sourceTabForSection("plex-network-section"))
        assertEquals(SourceTab.CONTENT, sourceTabForSection("plex-library-section"))
        assertEquals(SourceTab.CONTENT, sourceTabForSection("tvheadend-menu-section"))
        assertEquals(SourceTab.CONTENT, sourceTabForSection("spotify-display-section"))
        assertEquals(SourceTab.PLAYBACK, sourceTabForSection("youtube-playback-section"))
        assertEquals(SourceTab.PLAYBACK, sourceTabForSection("youtube-quality-section"))
        assertNull(sourceTabForSection("plex-known-server"))
    }
}
