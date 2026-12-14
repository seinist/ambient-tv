package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightDiagnosticTest {
    @Test fun textIsBoundedWithoutSplittingSurrogates() {
        assertEquals("a\nb\tc", moonlightBoundedText("a\u0000\nb\tc"))
        assertEquals("a".repeat(511), moonlightBoundedText("a".repeat(511) + "😀"))
        assertEquals("a".repeat(510) + "😀", moonlightBoundedText("a".repeat(510) + "😀z"))
        assertEquals("x", moonlightBoundedText("\uD800x\uDC00"))
    }

    @Test fun motionUsesGameStreamUnits() {
        assertEquals(9.80665f, moonlightAccelerationFromG(1f), .0001f)
        assertEquals(180f, moonlightGyroDegrees(kotlin.math.PI.toFloat()), .001f)
        assertEquals(-90f, moonlightGyroDegrees((-kotlin.math.PI / 2).toFloat()), .001f)
    }

    @Test fun colorEvidenceRequiresBothReportedFields() {
        val hdr = MoonlightVideoMetrics(hdr = true)
        assertEquals("unknown", hdr.copy(outputColorStandard = 6).hdrOutputEvidence)
        assertEquals("confirmed", hdr.copy(outputColorStandard = 6, outputColorTransfer = 6).hdrOutputEvidence)
        assertEquals("unknown", hdr.copy(outputColorStandard = 6, outputColorTransfer = 6, hdrTransitionPending = true).hdrOutputEvidence)
        assertEquals("mismatch", hdr.copy(outputColorStandard = 1, outputColorTransfer = 6).hdrOutputEvidence)
        assertEquals("unknown", hdr.copy(hdr = false, outputColorStandard = 6, outputColorTransfer = 6).hdrOutputEvidence)
    }

    @Test fun copyFreeCapabilityIsReportedSeparatelyFromActualInputPath() {
        val video = MoonlightVideoMetrics(linearBlockCopyFreeCompatible = true,
            compressedInputPath = "codec_input_buffer", nativeDirectPictures = 41,
            nativeArrayFallbackPictures = 2, legacyArrayPictures = 3)
        val report = moonlightDiagnosticReport(MoonlightStreamMetrics(video = video), false, "")
        assertTrue(report.contains("compressed_input_path=codec_input_buffer"))
        assertTrue(report.contains("linear_block_copy_free_compatible=true"))
        assertTrue(report.contains("native_direct_pictures=41"))
        assertTrue(report.contains("native_array_fallback_pictures=2"))
        assertTrue(report.contains("legacy_array_pictures=3"))
    }

    @Test fun snapshotReportsMissingRatherThanInventedMeasurements() {
        val report = moonlightDiagnosticReport(MoonlightStreamMetrics(), false, "")
        assertTrue(report.contains("presentation_p95_ms=null"))
        assertTrue(report.contains("pending_video=null"))
        val measuredZero = moonlightDiagnosticReport(MoonlightStreamMetrics(pendingVideoFrames = 0), false, "")
        assertTrue(measuredZero.contains("pending_video=0 "))
        assertTrue(report.contains("decoder_hdr_evidence=unknown"))
        assertTrue(report.contains("not physical display"))
        assertTrue(report.contains("compressed_input_path=unknown"))
        assertTrue(report.contains("linear_block_copy_free_compatible=null"))
    }
}
