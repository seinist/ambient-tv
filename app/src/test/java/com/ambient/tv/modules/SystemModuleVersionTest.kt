package com.ambient.tv.modules

import org.junit.Assert.*
import org.junit.Test

class SystemModuleVersionTest {
    private val base = 8_000_000_000_000_000L
    private val time = 1_800_000_000_000L
    private val stamp = base + time
    private fun build(module: SystemModule, version: Long, changed: Boolean = false) =
        SystemModuleBuild(module.id, "arm64-v8a", "baseline", version, 1, 29,
            "${module.id}--arm64-v8a--baseline.zip", 10L, (if (changed) "b" else "a").repeat(64))

    @Test fun noCrossChannelUpdateOnLegacyRunIds() {
        for (module in SystemModule.entries) {
            val local = SystemModuleSelection("local", "modules-local-v1800000000", build(module, time / 1000))
            assertFalse(SystemModuleVersion.shouldOffer(local, build(module, 50658624014, true), true, null))
            assertFalse(SystemModuleVersion.shouldOffer(local, build(module, 50658624014, true), false, null))
            assertFalse(SystemModuleVersion.shouldOffer(local, build(module, stamp + 999, true), true, null))
            assertTrue(SystemModuleVersion.shouldOffer(local, build(module, stamp + 1000, true), true, null))
        }
    }

    @Test fun stampedLocalOnlyOffersLaterChangedCompatibleChannelBuild() {
        val module = SystemModule.MPV
        val local = SystemModuleSelection("local", "modules-local-v$stamp", build(module, stamp))
        assertFalse(SystemModuleVersion.shouldOffer(local, build(module, stamp - 1, true), true, null))
        assertFalse(SystemModuleVersion.shouldOffer(local, build(module, stamp, true), true, null))
        assertFalse(SystemModuleVersion.shouldOffer(local, build(module, stamp + 1), true, null))
        assertTrue(SystemModuleVersion.shouldOffer(local, build(module, stamp + 1, true), true, null))
    }

    @Test fun channelFloorAndBundledChronologyAreIndependent() {
        val module = SystemModule.VLC
        val channel = SystemModuleSelection("channel", "modules-vlc-v123", build(module, 123))
        assertTrue(SystemModuleVersion.shouldOffer(channel, build(module, 124, true), true, null))
        assertFalse(SystemModuleVersion.shouldOffer(channel, build(module, 122, true), false, null))
        assertFalse(SystemModuleVersion.shouldOffer(channel, build(module, 124, true), true, stamp))
        assertFalse(SystemModuleVersion.shouldOffer(channel, build(module, stamp, true), true, stamp))
        assertTrue(SystemModuleVersion.shouldOffer(channel, build(module, stamp + 1, true), true, stamp))
        assertFalse(SystemModuleVersion.shouldOffer(channel, build(module, stamp + 1, true), true, 0))
        assertFalse(SystemModuleVersion.newerThanBundled("modules-local-v1800000000", time / 1000, stamp))
        assertTrue(SystemModuleVersion.newerThanBundled("modules-local-v1800000001", time / 1000 + 1, stamp))
    }

    @Test fun versionNamespaceAndCacheIdentityAreStable() {
        assertEquals(time, SystemModuleVersion.stampMillis(stamp))
        assertNull(SystemModuleVersion.stampMillis(50658624014))
        assertNull(SystemModuleVersion.stampMillis(base))
        val current = SystemModuleSelection("local", "modules-local-v$stamp", build(SystemModule.MPV, stamp))
        val offer = SystemModuleUpdateOffer("host1", current, build(SystemModule.MPV, stamp + 1, true))
        assertEquals(offer.identity(), offer.copy().identity())
        assertNotEquals(offer.identity(), offer.copy(hostIdentity = "host2").identity())
        assertNotEquals(offer.identity(), offer.copy(selection = current.copy(id = "changed")).identity())
    }
}
