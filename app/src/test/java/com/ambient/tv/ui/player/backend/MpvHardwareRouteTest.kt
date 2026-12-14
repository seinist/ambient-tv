package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.memoryPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class MpvHardwareRouteTest {
    private fun action(
        planned: String = "auto",
        gpu: Boolean = true,
        vo: String = "gpu",
        current: String? = "no",
        format: String? = "h264",
        hang: Set<String> = emptySet(),
        cpuRetried: Boolean = false,
        zeroCopyRetried: Boolean = false,
        dynamicHdr: Boolean = false,
        hardware: Set<String> = setOf("video/avc", "video/hevc"),
        softwareIntended: Boolean = false,
    ) = mpvHardwareRouteAction(planned, gpu, vo, current, format, hang, cpuRetried, zeroCopyRetried, dynamicHdr,
        softwareIntended) { it in hardware }

    @Test
    fun `intended software decoding for SVP codec vectors is not reopened on hardware`() {
        assertEquals(MpvHardwareRouteAction.NONE, action(softwareIntended = true))
    }

    @Test
    fun `an unplanned CPU decoder for a MediaCodec format reopens on hardware once`() {
        assertEquals(MpvHardwareRouteAction.REOPEN_HARDWARE, action())
        assertEquals(MpvHardwareRouteAction.REOPEN_HARDWARE, action(planned = "mediacodec", vo = "gpu-next", format = "HEVC"))
        // Second time: the CPU is the last resort and stays.
        assertEquals(MpvHardwareRouteAction.NONE, action(cpuRetried = true))
    }

    @Test
    fun `explicit CPU choices and formats without MediaCodec decoder keep the CPU`() {
        assertEquals(MpvHardwareRouteAction.NONE, action(planned = "software"))
        assertEquals(MpvHardwareRouteAction.NONE, action(format = "vc1"))
        // No hardware decoder for this format on the device: nothing to reopen on.
        assertEquals(MpvHardwareRouteAction.NONE, action(format = "mpeg4"))
        assertEquals(MpvHardwareRouteAction.NONE, action(dynamicHdr = true))
        // The direct surface has its own fallback; an unsettled decoder is no decision yet.
        assertEquals(MpvHardwareRouteAction.NONE, action(gpu = false))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = null))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = " "))
        assertEquals(MpvHardwareRouteAction.NONE, action(format = null))
    }

    @Test
    fun `a format that froze on zero-copy before moves to copy-back on vo gpu only`() {
        val hang = setOf("h264")
        assertEquals(MpvHardwareRouteAction.COPY_BACK, action(current = "mediacodec", hang = hang))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = "mediacodec", hang = hang, zeroCopyRetried = true))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = "mediacodec-copy", hang = hang))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = "mediacodec", hang = hang, vo = "gpu-next"))
        assertEquals(MpvHardwareRouteAction.NONE, action(current = "mediacodec", format = "vp9", hang = hang))
    }

    @Test
    fun `the hang key names the format only while zero-copy runs on vo gpu`() {
        assertEquals("h264", mpvZeroCopyHangKey("gpu", "mediacodec", " H264 "))
        assertNull(mpvZeroCopyHangKey("gpu", "mediacodec-copy", "h264"))
        assertNull(mpvZeroCopyHangKey("gpu-next", "mediacodec", "h264"))
        assertNull(mpvZeroCopyHangKey("gpu", "mediacodec", null))
    }

    @Test
    fun `mpv tries a hardware decoder for several frames before the CPU`() {
        check(MPV_HWDEC_SOFTWARE_FALLBACK_FRAMES.toInt() > 3)
        assertEquals("h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1", MPV_MEDIACODEC_FORMATS.joinToString(","))
        // Every format mpv hands to MediaCodec maps to the MIME type MediaCodecList reports.
        MPV_MEDIACODEC_FORMATS.forEach { check(mpvFormatMime(it)?.startsWith("video/") == true) { it } }
        assertEquals("video/x-vnd.on2.vp9", mpvFormatMime(" VP9 "))
        assertNull(mpvFormatMime("vc1"))
    }

    @Test
    fun `a frozen format is remembered for this app version and cleared by settings`() {
        val storage = memoryPreferences()
        val prefs = AppPreferences(storage)
        assertTrue(recordMpvZeroCopyHang(prefs, "h264"))
        assertFalse(recordMpvZeroCopyHang(prefs, "h264"))
        assertTrue(recordMpvZeroCopyHang(prefs, "vp9"))
        assertEquals(setOf("h264", "vp9"), prefs.mpvZeroCopyHangFormats)
        // An update (new native libraries) tries zero-copy again.
        storage.edit().putInt(AppPreferences.KEY_MPV_ZERO_COPY_HANG_VERSION, -7).commit()
        assertEquals(emptySet<String>(), prefs.mpvZeroCopyHangFormats)
        assertTrue(recordMpvZeroCopyHang(prefs, "h264"))
        assertEquals(setOf("h264"), prefs.mpvZeroCopyHangFormats)
        prefs.mpvZeroCopyHangFormats = emptySet()
        assertFalse(storage.contains(AppPreferences.KEY_MPV_ZERO_COPY_HANG_FORMATS))
        assertFalse(storage.contains(AppPreferences.KEY_MPV_ZERO_COPY_HANG_VERSION))
    }
}
