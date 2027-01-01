package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvGpuImportPolicyTest {
    @Test fun affectedFirmwareNeverStartsMediaCodecGpuImport() {
        assertFalse(mpvMediaCodecGpuImportAllowed(true, "hevc", emptySet()))
        assertFalse(mpvMediaCodecGpuImportAllowed(true, "h264", emptySet()))
        assertFalse(mpvMediaCodecGpuImportAllowed(true, null, emptySet()))
    }

    @Test fun rememberedHangBlocksCodecBeforeOpening() {
        val hangs = setOf("hevc")
        assertFalse(mpvMediaCodecGpuImportAllowed(false, " H265 ", hangs))
        assertFalse(mpvMediaCodecGpuImportAllowed(false, "hevc", hangs))
        assertFalse(mpvMediaCodecGpuImportAllowed(false, null, hangs))
        assertFalse(mpvMediaCodecGpuImportAllowed(false, "unknown", hangs))
        assertTrue(mpvMediaCodecGpuImportAllowed(false, "h264", hangs))
        assertTrue(mpvMediaCodecGpuImportAllowed(false, "vp9", hangs))
        assertTrue(mpvMediaCodecGpuImportAllowed(false, null, emptySet()))
    }
}
