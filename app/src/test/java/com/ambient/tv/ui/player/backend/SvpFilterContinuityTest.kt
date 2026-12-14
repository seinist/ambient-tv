package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A seek, a rounding difference or briefly unknown inputs must not rebuild (and re-warm) plex-svp. */
class SvpFilterContinuityTest {
    @After fun tearDown() = SvpSessionMemory.resetForTest()

    private val resident = SvpOptions(hardwareResident = true)
    private fun filter(mode: String, source: Double, display: Double) =
        mpvSvpFilter(mode, source, display, resident, 1920, 1080, hardwareResident = true)!!
    private val held = filter("balanced", 23.976, 60.0)

    @Test fun unknownInputsDuringSeekKeepTheAttachedFilter() {
        assertTrue(held.endsWith(":hwresident=1"))
        assertEquals(held, mpvSvpHeldFilter(held, null, inputsTransient = true))
        // Geometry not read yet: resident admission is provisional, the running transport stays.
        val noSize = held.removeSuffix(":hwresident=1")
        assertEquals(held, mpvSvpHeldFilter(held, noSize, inputsTransient = true))
    }

    @Test fun realChangesStillReplaceOrRemove() {
        // Inputs known and SVP not needed (display switched to the source rate, HDR, off …).
        assertNull(mpvSvpHeldFilter(held, null, inputsTransient = false))
        // Another preset or option is a real change, transient or not.
        val quality = filter("quality", 23.976, 60.0)
        assertEquals(quality, mpvSvpHeldFilter(held, quality, inputsTransient = true))
        // 60 → 59.94 Hz is another cadence.
        val ntsc = filter("balanced", 23.976, 59.94)
        assertEquals(ntsc, mpvSvpHeldFilter(held, ntsc, inputsTransient = false))
        // Without transient inputs, a dropped resident flag is a real transport change.
        val noSize = held.removeSuffix(":hwresident=1")
        assertEquals(noSize, mpvSvpHeldFilter(held, noSize, inputsTransient = false))
        // Nothing attached yet: always the plan.
        assertEquals(held, mpvSvpHeldFilter(null, held, inputsTransient = false))
        assertNull(mpvSvpHeldFilter(null, null, inputsTransient = true))
    }

    @Test fun sameRateReadThroughAnotherPathIsKept() {
        val ntscHeld = filter("balanced", 23.976, 59.94)
        val androidRate = filter("balanced", 23.976023, 59.94006)
        assertTrue(androidRate != ntscHeld)
        assertEquals(ntscHeld, mpvSvpHeldFilter(ntscHeld, androidRate, inputsTransient = false))
    }

    @Test fun qualityMemoryIsKeyedByCadenceSizeAndProbeOptions() {
        val key = SvpSessionMemory.qualityKey("resident", SvpOptions(), 23.976, 60.0, 1920, 1080)
        assertNotNull(key)
        assertFalse(SvpSessionMemory.qualityHeld(key))
        SvpSessionMemory.rememberQuality(key)
        assertTrue(SvpSessionMemory.qualityHeld(SvpSessionMemory.qualityKey("resident", SvpOptions(), 23.976, 60.0, 1920, 1080)))
        assertFalse(SvpSessionMemory.qualityHeld(SvpSessionMemory.qualityKey("resident", SvpOptions(), 23.976, 60.0, 3840, 2160)))
        assertFalse(SvpSessionMemory.qualityHeld(SvpSessionMemory.qualityKey("resident", SvpOptions(), 25.0, 50.0, 1920, 1080)))
        assertNull(SvpSessionMemory.qualityKey("resident", SvpOptions(), null, 60.0, 1920, 1080))
        assertFalse(SvpSessionMemory.qualityHeld(null))
        SvpSessionMemory.forgetQuality(key)
        assertFalse(SvpSessionMemory.qualityHeld(key))
    }
}
