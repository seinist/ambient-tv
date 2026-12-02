package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class VlcAudioOutputPolicyTest {
    @Test fun encodedDeviceContainsOnlyRequestedFormats() {
        assertEquals("encoded:32", vlcEncodedDevice(listOf("ac3")))
        assertEquals("encoded:96", vlcEncodedDevice(listOf("ac3", "eac3")))
        assertEquals("encoded:0", vlcEncodedDevice(emptyList()))
    }

    @Test fun rejectedDeviceRecoveryIsBoundedAndRespectsFallbackOff() {
        assertEquals(VlcAudioDeviceFallback.PCM, vlcAudioDeviceFallback("encoded:96", true))
        assertEquals(VlcAudioDeviceFallback.STEREO, vlcAudioDeviceFallback("pcm", true))
        assertEquals(VlcAudioDeviceFallback.NONE, vlcAudioDeviceFallback("stereo", true))
        assertEquals(VlcAudioDeviceFallback.NONE, vlcAudioDeviceFallback("encoded:96", false))
        assertEquals(VlcAudioDeviceFallback.NONE, vlcAudioDeviceFallback("pcm", false))
    }

    @Test fun deviceSelectionUsesEffectivePlanAndChannelCapacity() {
        val pcm = com.ambient.tv.ui.player.AudioOutputPlan(com.ambient.tv.ui.player.AudioOutputMode.PCM)
        assertEquals("pcm", vlcRequestedAudioDevice(pcm, 8))
        assertEquals("stereo", vlcRequestedAudioDevice(pcm, 2))
        assertEquals("stereo", vlcRequestedAudioDevice(pcm.copy(channels = "left"), 8))
        val encoded = pcm.copy(mode = com.ambient.tv.ui.player.AudioOutputMode.PASSTHROUGH, spdifCodecs = listOf("ac3"))
        assertEquals("encoded:32", vlcRequestedAudioDevice(encoded, 2))
    }

    @Test fun audioTrackSelectionWaitsForActualIdAndTimesOut() {
        assertFalse(vlcAudioTrackSelectionSettled(2, 1, 1))
        assertFalse(vlcAudioTrackSelectionSettled(2, 1, 19))
        assertTrue(vlcAudioTrackSelectionSettled(2, 2, 12))
        assertTrue(vlcAudioTrackSelectionSettled(2, 1, 20))
        assertTrue(vlcAudioTrackSelectionSettled(-1, -1, 1))
        assertFalse(vlcAudioTrackSelectionSettled(3, -1, 1))
    }

    @Test fun downmixReservesCoherentPeakHeadroom() {
        for ((channels, peak) in listOf(3 to 1.5, 4 to 2.5, 6 to 2.414214, 7 to 3.414214, 8 to 2.207107)) {
            val gain = 10.0.pow(-vlcDownmixHeadroomDb(channels) / 20.0)
            assertTrue("channels=$channels", peak * gain <= 1.000001)
        }
        assertEquals(0f, vlcDownmixHeadroomDb(2), 0f)
        assertEquals(vlcDownmixHeadroomDb(7), vlcDownmixHeadroomDb(null), 0f)
    }
}
