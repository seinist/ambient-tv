package com.ambient.tv.modules

import com.ambient.tv.BuildConfig
import com.ambient.tv.ui.common.MediaSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemModuleRequirementsTest {
    @Test fun systemsNameTheEngineTheyCannotRunWithout() {
        assertEquals(SystemModule.LIBRETRODROID, SystemModuleRequirements.moduleFor(MediaSystem.ROMM))
        assertEquals(SystemModule.MONOGRAM, SystemModuleRequirements.moduleFor(MediaSystem.TELEGRAM))
        assertEquals(SystemModule.SPOTIFY, SystemModuleRequirements.moduleFor(MediaSystem.SPOTIFY))
        assertEquals(SystemModule.SMARTTUBE, SystemModuleRequirements.moduleFor(MediaSystem.YOUTUBE))
        assertEquals(
            if (BuildConfig.MOONLIGHT_EXPERIMENTAL && BuildConfig.MOONLIGHT_NATIVE) SystemModule.MOONLIGHT else null,
            SystemModuleRequirements.moduleFor(MediaSystem.MOONLIGHT),
        )
        // Built into every APK: never an install prompt.
        listOf(MediaSystem.PLEX, MediaSystem.JELLYFIN, MediaSystem.EMBY, MediaSystem.TVHEADEND, MediaSystem.IPTV,
            MediaSystem.RADIO, MediaSystem.X, MediaSystem.FILES, MediaSystem.DLNA, MediaSystem.TRAILERS)
            .forEach { assertNull(it.name, SystemModuleRequirements.moduleFor(it)) }
    }

    @Test fun onlyLibrariesThisApkCanTakeAreOffered() {
        SystemModule.entries.filter { it !in SystemModuleHost.supported }
            .forEach { assertFalse(it.id, SystemModuleRequirements.installable(it)) }
        // An offered library is never usable already, and the catalog only adds such systems.
        SystemModule.entries.filter(SystemModuleRequirements::installable)
            .forEach { assertFalse(it.id, SystemModuleAvailability.state(it).usable) }
        val ready = MediaSystem.addOrder.toSet()
        MediaSystem.addCatalog.filter { it !in ready }
            .forEach { assertTrue(it.name, SystemModuleRequirements.missingFor(it) != null) }
    }

    @Test fun everyLibraryHasADisplayName() {
        SystemModule.entries.forEach { assertTrue(it.id, it.displayName("Shaders").isNotBlank()) }
        assertEquals("Shaders", SystemModule.SHADERS.displayName("Shaders"))
    }
}
