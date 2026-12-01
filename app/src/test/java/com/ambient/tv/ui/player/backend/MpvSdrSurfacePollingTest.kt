package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvSdrSurfacePollingTest {
    private fun legacy(vo: String?, source: String?, filtered: String?, primaries: String?, target: String?,
                       targetPrimaries: String?, converting: Boolean, toneMapped: Boolean): Int? {
        if (converting || vo !in setOf("gpu", "gpu-next")) return null
        if (!toneMapped && (source != "bt.1886" || filtered != "bt.1886" || primaries != "bt.709")) return null
        if (targetPrimaries != "bt.709") return null
        return when (target) {
            "bt.1886" -> MPV_BT709_FULL
            "gamma2.2" -> MPV_BT709_GAMMA22_FULL
            else -> null
        }
    }

    @Test fun lazyPolicyMatchesOriginalAcrossAllRoutesAndTransfers() {
        val transfers = listOf(null, "bt.1886", "gamma2.2", "pq", "hlg", "linear")
        val primaries = listOf(null, "bt.709", "bt.2020")
        for (vo in listOf(null, "gpu", "gpu-next", "mediacodec_embed"))
            for (source in transfers) for (filtered in transfers) for (p in primaries)
                for (target in transfers) for (tp in primaries)
                    for (converting in listOf(false, true)) for (toneMapped in listOf(false, true))
                        for (custom in listOf(false, true)) {
                            val expected = legacy(vo, source, filtered, p, target, tp, converting || custom, toneMapped)
                            val actual = mpvSdrSurfaceDataSpaceLazy(vo, { source }, { filtered }, { p },
                                { target }, { tp }, converting, toneMapped) { custom }
                            assertEquals(expected, actual)
                        }
    }

    @Test fun directAndConvertingPathsNeverReadColorProperties() {
        val forbidden = { error("Unexpected color metadata read") }
        for (vo in listOf(null, "mediacodec_embed", "null"))
            assertNull(mpvSdrSurfaceDataSpaceLazy(vo, forbidden, forbidden, forbidden,
                forbidden, forbidden, false, false) { error("Unexpected LUT read") })
        assertNull(mpvSdrSurfaceDataSpaceLazy("gpu-next", forbidden, forbidden, forbidden,
            forbidden, forbidden, true, false) { error("Unexpected LUT read") })
    }

    @Test fun hdrRejectionAndToneMappedOutputSkipIrrelevantReads() {
        val forbidden = { error("Unexpected color metadata read") }
        assertNull(mpvSdrSurfaceDataSpaceLazy("gpu-next", { "pq" }, forbidden, forbidden,
            forbidden, forbidden, false, false) { error("Unexpected LUT read") })
        assertEquals(MPV_BT709_FULL, mpvSdrSurfaceDataSpaceLazy("gpu-next", forbidden, forbidden, forbidden,
            { "bt.1886" }, { "bt.709" }, false, true) { false })
    }

    @Test fun lutChecksRetainShortCircuitAndBlankSemantics() {
        val reads = mutableListOf<String>()
        assertTrue(mpvHasCustomColorProfile { reads.add(it); if (it == "image-lut") "custom.cube" else " " })
        assertEquals(listOf("icc-profile", "image-lut"), reads)
        assertFalse(mpvHasCustomColorProfile { null })
    }
}
