package com.ambient.tv.ui.player.backend

import com.ambient.tv.diagnostics.DiagnosticLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MpvNativeLogRelayTest {
    @Test fun nativeLinesKeepTheirPriorityAndPrefix() {
        assertEquals(DiagnosticLevel.ERROR to "vo/gpu: failed", parseMpvNativeLogLine("E|vo/gpu: failed"))
        assertEquals(DiagnosticLevel.WARN to "ambient: 5 lines dropped", parseMpvNativeLogLine("W|ambient: 5 lines dropped"))
        assertEquals(DiagnosticLevel.INFO to "vd: Using hardware decoding", parseMpvNativeLogLine("I|vd: Using hardware decoding "))
    }

    @Test fun malformedOrEmptyLinesAreSkipped() {
        assertNull(parseMpvNativeLogLine(""))
        assertNull(parseMpvNativeLogLine("X|vo: x"))
        assertNull(parseMpvNativeLogLine("E:vo: x"))
        assertNull(parseMpvNativeLogLine("E|  "))
    }
}
