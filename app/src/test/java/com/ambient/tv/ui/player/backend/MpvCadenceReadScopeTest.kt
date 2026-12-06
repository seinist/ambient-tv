package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvCadenceReadScopeTest {
    @Test fun nestedCadenceQueriesShareNativeReadsOnlyInsidePass() {
        var sourceReads = 0
        var filteredReads = 0
        var displayReads = 0
        var svpReads = 0
        lateinit var scope: MpvCadenceReadScope<String>
        scope = MpvCadenceReadScope(
            readSource = { sourceReads++; 24000.0 / 1001.0 },
            readFiltered = { filteredReads++; 59.94 },
            readDisplay = { displayReads++; 60.0 },
            readSvp = { svpReads++; "${scope.source()} -> ${scope.display()}" },
            canShare = { true },
        )
        scope.sample {
            val svp = scope.svp()
            assertEquals(svp, scope.svp())
            assertEquals(24000.0 / 1001.0, scope.source()!!, 0.0)
            assertEquals(60.0, scope.display()!!, 0.0)
            assertEquals(59.94, scope.filtered(), 0.0)
            assertEquals(59.94, scope.filtered(), 0.0)
        }
        assertEquals(1, sourceReads)
        assertEquals(1, filteredReads)
        assertEquals(1, displayReads)
        assertEquals(1, svpReads)
        scope.sample { scope.source() }
        scope.source()
        assertEquals(3, sourceReads)
        assertEquals(1, displayReads)
    }

    @Test fun invalidOwnershipAndExceptionClearAllPreviouslySampledValues() {
        var allowed = true
        var sourceReads = 0
        val scope = MpvCadenceReadScope<String>({ (++sourceReads).toDouble() }, { 0.0 }, { null }, { null }, { allowed })
        scope.sample {
            assertEquals(1.0, scope.source()!!, 0.0)
            allowed = false
            assertEquals(2.0, scope.source()!!, 0.0)
            allowed = true
            assertEquals(3.0, scope.source()!!, 0.0)
            assertEquals(3.0, scope.source()!!, 0.0)
        }
        assertTrue(runCatching { scope.sample { scope.source(); error("aborted") } }.isFailure)
        scope.sample { assertEquals(5.0, scope.source()!!, 0.0) }
    }

    @Test fun nestedReadCannotRepopulateAnInvalidatedPass() {
        var allowed = true
        var svpReads = 0
        lateinit var scope: MpvCadenceReadScope<String>
        scope = MpvCadenceReadScope(
            { 24.0 }, { 24.0 }, { 60.0 },
            {
                svpReads++
                if (svpReads == 1) {
                    allowed = false
                    scope.source()
                    allowed = true
                }
                "svp-$svpReads"
            },
            { allowed },
        )
        scope.sample {
            assertEquals("svp-1", scope.svp())
            assertEquals("svp-2", scope.svp())
            assertEquals("svp-2", scope.svp())
        }
        assertEquals(2, svpReads)
    }

    @Test fun nullAndUnusedDemandAreNotQueriedTwiceOrSpeculatively() {
        var sourceReads = 0
        val scope = MpvCadenceReadScope<String>({ sourceReads++; null },
            { error("unused filtered") }, { error("unused display") }, { error("unused svp") }, { true })
        scope.sample {
            assertNull(scope.source())
            assertNull(scope.source())
        }
        assertEquals(1, sourceReads)
        scope.sample { }
        assertEquals(1, sourceReads)
    }
}
