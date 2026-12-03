package com.ambient.tv.ui.games

import com.ambient.tv.diagnostics.DiagnosticLevel
import com.ambient.tv.ui.performance.GameCoreSample
import com.ambient.tv.ui.performance.gamePerformanceLogLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameNativeLogRelayTest {
    @Test fun parsesNativeQueueLines() {
        assertEquals(GameNativeLogEntry(DiagnosticLevel.ERROR, "game-core", "[GLideN64] shader failed"),
            parseGameNativeLogLine("E|Libretro Core|[GLideN64] shader failed"))
        assertEquals(GameNativeLogEntry(DiagnosticLevel.WARN, "game-frontend", "Core rejected | optional SYNC_FD"),
            parseGameNativeLogLine("W|libretrodroid|Core rejected | optional SYNC_FD"))
        assertEquals(DiagnosticLevel.INFO, parseGameNativeLogLine("I|Libretro Core|RDP: parallel")?.priority)
        assertNull(parseGameNativeLogLine("D|Libretro Core|debug"))
        assertNull(parseGameNativeLogLine("W|libretrodroid|   "))
        assertNull(parseGameNativeLogLine("garbage"))
        assertNull(parseGameNativeLogLine("WW|tag|x"))
    }

    @Test fun performanceLineNamesCadenceAndTransport() {
        val line = gamePerformanceLogLine(GameCoreSample(30.0, 60.0, 12.5, intervalMs = 33.3),
            GameFrameTransportSnapshot(vulkanBridgeCopies = 1, directNativeSource = false))
        assertEquals("Game performance fps=30.0 target=60.0 speed=50.0% core_ms=12.5 interval_ms=33.3 gles_draws_s=-" +
            " wsi_fail=-% pacing_late=-% vulkan_copies=1 direct_native=false software_path=0", line)
    }
}
