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
    @Test fun handheldTouchAreaKeepsHardwareAboveControls() {
        assertEquals(0, hardwareOverlayPosition(2, false, true))
        assertEquals(1, hardwareOverlayPosition(3, false, true))
    }
    @Test fun gamesKeepSeparateHorizontalEdge() {
        assertEquals(1, gameDiagnosticsPosition(true, 0))
        assertEquals(0, gameDiagnosticsPosition(true, 1))
        assertEquals(0, gameDiagnosticsPosition(false, 0))
    }
}
