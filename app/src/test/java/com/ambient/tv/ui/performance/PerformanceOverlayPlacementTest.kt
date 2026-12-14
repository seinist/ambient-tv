package com.ambient.tv.ui.performance
import org.junit.Assert.*
import org.junit.Test
class PerformanceOverlayPlacementTest {
    @Test fun reservedPlaybackCornerMovesOnlyConflictingPosition() {
        assertEquals(1, hardwareOverlayPosition(0, true))
        assertEquals(0, hardwareOverlayPosition(0, false))
        assertEquals(2, hardwareOverlayPosition(2, true))
        assertEquals(3, hardwareOverlayPosition(3, true))
    }
    @Test fun rightDrawerKeepsOverlayOnUncoveredLeftSide() {
        assertEquals(0, hardwareOverlayPosition(1, false, false, true))
        assertEquals(2, hardwareOverlayPosition(3, false, false, true))
        assertEquals(2, hardwareOverlayPosition(0, true, false, true))
        assertNull(hardwareOverlayPosition(0, true, true, true))
        assertEquals(620, performanceOverlayAvailableWidth(1000, 380))
        assertEquals(0, performanceOverlayAvailableWidth(360, 360))
    }
    @Test fun handheldTouchAreaKeepsHardwareAboveControls() {
        assertEquals(0, hardwareOverlayPosition(2, false, true))
        assertEquals(1, hardwareOverlayPosition(3, false, true))
    }
    @Test fun pairedOverlaysNeverOverlapEvenInPortrait() {
        for (window in listOf(320, 360, 540, 640, 960, 1920)) {
            val hardware = diagnosticOverlaySizing(window, true, 300)
            val game = diagnosticOverlaySizing(window, true, 280)
            assertTrue(hardware.widthDp + game.widthDp + 2 * (hardware.marginDp + game.marginDp) <= window)
            assertTrue(diagnosticOverlaySizing(window, false, 300).widthDp >= hardware.widthDp)
        }
    }

    @Test fun constrainedWindowsPreferRealRendererErrorsOverCoreDeficit() {
        assertEquals(listOf(GameDiagnosticGraph.WSI), gameDiagnosticGraphs(360, true, true, true))
        assertEquals(listOf(GameDiagnosticGraph.PACING), gameDiagnosticGraphs(360, true, false, true))
        assertEquals(listOf(GameDiagnosticGraph.CORE), gameDiagnosticGraphs(360, false, false, true))
        assertEquals(2, gameDiagnosticGraphs(720, true, true, true).size)
        assertEquals(4, gameDiagnosticGraphs(1080, true, true, true).size)
    }

    @Test fun gamesKeepSeparateHorizontalEdge() {
        assertEquals(1, gameDiagnosticsPosition(true, 0))
        assertEquals(0, gameDiagnosticsPosition(true, 1))
        assertEquals(1, gameDiagnosticsPosition(true, 2))
        assertEquals(0, gameDiagnosticsPosition(true, 3))
        assertEquals(0, gameDiagnosticsPosition(false, 0))
    }
}
