package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class HdrOutputPolicyTest {
    @Test fun surfaceHdrTransferNeedsExplicitWideColorAndPqOrHlg() {
        fun data(standard: Int, transfer: Int, range: Int) =
            (standard shl 16) or (transfer shl 22) or (range shl 27)
        for (standard in 0..63) for (transfer in 0..31) for (range in 0..7) {
            val expected = if (standard in 6..7 && range in 1..2) when (transfer) {
                7 -> HdrStandard.HDR10
                8 -> HdrStandard.HLG
                else -> null
            } else null
            assertEquals("dataspace $standard/$transfer/$range", expected,
                hdrSurfaceTransferStandard(data(standard, transfer, range)))
        }
        assertNull(hdrSurfaceTransferStandard(0))
    }

    @Test fun runtimeHdrRequiresCompatibleProducerTransferWithoutMetadataUpgrade() {
        val tags = listOf(null, HdrStandard.HDR10, HdrStandard.HLG, HdrStandard.HDR10_PLUS, HdrStandard.DOLBY_VISION)
        for (expected in tags) for (tagged in tags) {
            val result = when (expected) {
                HdrStandard.HDR10, HdrStandard.HDR10_PLUS -> if (tagged == HdrStandard.HDR10) tagged else null
                HdrStandard.HLG -> if (tagged == HdrStandard.HLG) tagged else null
                HdrStandard.DOLBY_VISION -> if (tagged in listOf(HdrStandard.HDR10, HdrStandard.HLG)) tagged else null
                null -> null
            }
            assertEquals("$expected / $tagged", result, compatibleHdrTransfer(expected, tagged))
        }
    }

    @Test fun nativeSurfaceOnlyWhenTheDisplaySupportsTheHdrTransfer() {
        assertTrue(nativeHdrSurfacePreferred(HdrStandard.HDR10, setOf(HdrStandard.HDR10)))
        assertTrue(nativeHdrSurfacePreferred(HdrStandard.HDR10_PLUS, setOf(HdrStandard.HDR10)))
        assertFalse(nativeHdrSurfacePreferred(HdrStandard.HLG, setOf(HdrStandard.HDR10)))
        assertFalse(nativeHdrSurfacePreferred(null, setOf(HdrStandard.HDR10)))
    }
    @Test fun plexDolbyVisionLabelKeepsTheHdrBaseLayerOnANonDvDisplay() {
        assertEquals(HdrStandard.HDR10, dolbyVisionBaseLayer("Dolby Vision P8.1"))
        assertEquals(HdrStandard.HLG, dolbyVisionBaseLayer("Dolby Vision P8.4"))
        assertEquals(HdrStandard.HDR10, dolbyVisionBaseLayer("Dolby Vision P7"))
        assertNull(dolbyVisionBaseLayer("Dolby Vision P5"))
        assertTrue(nativeHdrSurfacePreferred(HdrStandard.DOLBY_VISION, setOf(HdrStandard.HDR10), HdrStandard.HDR10))
        assertFalse(nativeHdrSurfacePreferred(HdrStandard.DOLBY_VISION, setOf(HdrStandard.HDR10)))
    }
    private val hdr10Tv = setOf(HdrStandard.HDR10, HdrStandard.HLG)

    @Test
    fun `dolby vision profile is read from codec strings`() {
        assertEquals(8, dolbyVisionProfile("dvhe.08.06"))
        assertEquals(5, dolbyVisionProfile("hvc1.2.4.L153, dvh1.05.06"))
        assertEquals(10, dolbyVisionProfile("dav1.10.09"))
        assertNull(dolbyVisionProfile("hvc1.2.4.L153"))
        assertNull(dolbyVisionProfile(null))
    }

    @Test
    fun `native formats pass through`() {
        assertEquals(HdrStandard.HDR10, hdrOutputStandard(HdrStandard.HDR10, null, null, hdr10Tv))
        assertNull(hdrOutputStandard(null, null, null, hdr10Tv))
    }

    @Test
    fun `fallback formats play as their base layer`() {
        assertEquals(HdrStandard.HDR10, hdrOutputStandard(HdrStandard.HDR10_PLUS, null, null, hdr10Tv))
        assertEquals(HdrStandard.HDR10, hdrOutputStandard(HdrStandard.DOLBY_VISION, 8, null, hdr10Tv))
        assertEquals(HdrStandard.HLG, hdrOutputStandard(HdrStandard.DOLBY_VISION, 8, HdrStandard.HLG, hdr10Tv))
        assertEquals(HdrStandard.HDR10, hdrOutputStandard(HdrStandard.DOLBY_VISION, 7, null, hdr10Tv))
        assertEquals(HdrStandard.HDR10, hdrOutputStandard(HdrStandard.DOLBY_VISION, null, HdrStandard.HDR10, hdr10Tv))
    }

    @Test
    fun `profile 5 and SDR displays need tone mapping`() {
        assertNull(hdrOutputStandard(HdrStandard.DOLBY_VISION, 5, null, hdr10Tv))
        assertNull(hdrOutputStandard(HdrStandard.DOLBY_VISION, null, null, hdr10Tv))
        assertNull(hdrOutputStandard(HdrStandard.HDR10, null, null, emptySet()))
        assertNull(hdrOutputStandard(HdrStandard.HLG, null, null, setOf(HdrStandard.HDR10)))
        assertEquals(HdrStandard.DOLBY_VISION,
            hdrOutputStandard(HdrStandard.DOLBY_VISION, 5, null, hdr10Tv + HdrStandard.DOLBY_VISION))
    }

    @Test
    fun `server labels name the base layer`() {
        assertEquals(HdrStandard.HDR10, dolbyVisionBaseLayer("Dolby Vision/HDR10"))
        assertEquals(HdrStandard.HLG, dolbyVisionBaseLayer("DoVi/HLG"))
        assertNull(dolbyVisionBaseLayer("Dolby Vision"))
    }

    @Test fun profile10BaseRequiresExplicitCompatibilityEvidence() {
        assertEquals(HdrStandard.HDR10, dolbyVision10CompatibleBase("av1", "Dolby Vision P10.1"))
        assertEquals(HdrStandard.HLG, dolbyVision10CompatibleBase("av1", "Dolby Vision P10.4"))
        assertEquals(HdrStandard.HDR10, dolbyVision10CompatibleBase("dav1.10.09/db1p", null))
        assertEquals(HdrStandard.HLG, dolbyVision10CompatibleBase("av1", null, "dav1.10.09/db4h"))
        assertNull(dolbyVision10CompatibleBase("dav1.10.01", "Dolby Vision P10"))
        assertNull(dolbyVision10CompatibleBase("av1", "Dolby Vision P10.0"))
        assertNull(dolbyVision10CompatibleBase("hevc", "Dolby Vision P8.1"))
        assertNull(dolbyVision10CompatibleBase("av1", "HDR10"))
    }

    @Test fun profile10RoutingKeepsNativeDolbyVisionGuard() {
        assertTrue(RendererCapabilityPolicy.isDolbyVision("av1", null, "Profile 10.1"))
        assertFalse(RendererCapabilityPolicy.isDolbyVision("av1", "HDR10", "Main 10"))
        assertEquals("mpv", RendererCapabilityPolicy.effectiveBackend("mpv", "av1", "Dolby Vision P10.4", null))
        assertEquals("mpv", RendererCapabilityPolicy.effectiveBackend("mpv", "av1", "Dolby Vision P10.4", null, videoTranscoded = true))
        assertEquals(HdrStandard.HLG, hdrOutputStandard(HdrStandard.DOLBY_VISION, 10, dolbyVisionBaseLayer("Dolby Vision P10.4"), hdr10Tv))
        assertNull(hdrOutputStandard(HdrStandard.DOLBY_VISION, 10, null, hdr10Tv))
    }
    @Test fun av1DolbyVisionLevelMatchesAndroidProfileLevel() {
        assertEquals(256, dolbyVisionAv1MinimumLevel("dav1.10.09", null))
        assertEquals(1, dolbyVisionAv1MinimumLevel(null, "dav1.10.01"))
        assertNull(dolbyVisionAv1MinimumLevel("av1", "Profile 10.1"))
        assertNull(dolbyVisionAv1MinimumLevel("dav1.10.99", null))
    }
}
