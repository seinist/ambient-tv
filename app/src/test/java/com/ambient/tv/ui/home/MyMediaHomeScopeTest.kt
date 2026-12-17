package com.ambient.tv.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyMediaHomeScopeTest {
    @Test fun combinedHomeAndDedicatedOverviewsUseTheSameProviderDecision() {
        assertNull(homeOverviewProvider(false, false, false, false))
        assertEquals("plex", homeOverviewProvider(true, false, false, false))
        assertEquals("jellyfin", homeOverviewProvider(false, true, false, false))
        assertEquals("emby", homeOverviewProvider(false, false, true, false))
        assertEquals("mymedia", homeOverviewProvider(false, false, false, true))
    }

    @Test fun localOverviewNeverRestoresOrConnectsRemoteServers() {
        assertTrue(homeBrowseProviders(true, true, true, false, false, false, myMediaOnly = true).isEmpty())
        assertEquals(listOf("plex", "jellyfin", "emby"), homeBrowseProviders(true, true, true, false, false, false))
    }
}
