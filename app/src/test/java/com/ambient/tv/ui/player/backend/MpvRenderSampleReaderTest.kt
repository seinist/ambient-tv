package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvRenderSampleReaderTest {
    private val names = listOf("frame-drop-count", "decoder-frame-drop-count", "vf-metadata/plex-svp/bypass",
        "vf-metadata/plex-svp/analysis-us", "vf-metadata/plex-svp/synthesis-us", "vf-metadata/plex-svp/passthrough")
    private fun slots(mode: Int): List<Int> = when (mode) {
        MPV_SAMPLE_DROPS -> listOf(0, 1)
        MPV_SAMPLE_DROPS_SVP -> listOf(0, 1, 2, 3, 4)
        else -> listOf(2, 5)
    }

    @Test fun liveNativeAndLegacyParityAcrossModesAndInvalidNumbers() {
        val numbers = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, -0.0, 0.0, 0.9, 1.0, 17.5, 4000.0, Double.MAX_VALUE)
        val sample = DoubleArray(6)
        var scratch: DoubleArray? = null
        val reads = mutableListOf<String>()
        val native = MpvRenderSampleReader({ mode, out ->
            if (scratch != null) check(scratch === out)
            scratch = out
            out.fill(0.0)
            slots(mode).forEach { out[it] = sample[it] }
            true
        }, { _, _ -> error("unexpected legacy read") })
        var missingCalls = 0
        val legacy = MpvRenderSampleReader({ _, _ -> missingCalls++; throw UnsatisfiedLinkError("old library") }, { name, fallback ->
            reads += name
            assertEquals(if (name in names.take(2)) Double.NaN else 0.0, fallback, 0.0)
            sample[names.indexOf(name)]
        })
        for (i in numbers.indices) for (j in numbers.indices) for (k in numbers.indices) {
            sample[0] = numbers[i]; sample[1] = numbers[j]; sample[2] = numbers[k]
            sample[3] = numbers[j]; sample[4] = numbers[k]; sample[5] = numbers[i]
            for (mode in 0..2) {
                reads.clear()
                native.read(mode); legacy.read(mode)
                val expected = DoubleArray(6)
                slots(mode).forEach { expected[it] = sample[it] }
                fun drop(v: Double) = v.takeIf { it.isFinite() && it >= 0.0 }?.toLong() ?: 0L
                fun cost(v: Double) = v.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                val drops = drop(expected[0]) + drop(expected[1])
                val nativeCost = (cost(expected[3]) + cost(expected[4])).toLong()
                assertEquals(drops, native.dropped); assertEquals(drops, legacy.dropped)
                assertEquals(expected[2].toInt(), native.bypass); assertEquals(expected[2].toInt(), legacy.bypass)
                assertEquals(nativeCost, native.nativeCost); assertEquals(nativeCost, legacy.nativeCost)
                assertEquals(expected[5].toInt(), native.passthrough); assertEquals(expected[5].toInt(), legacy.passthrough)
                assertEquals(slots(mode).map { names[it] }, reads)
            }
        }
        assertEquals(1, missingCalls)
    }

    @Test fun partialNativeFailureCannotLeakStaleValuesAndCanRetry() {
        var calls = 0
        val reader = MpvRenderSampleReader({ _, out ->
            calls++
            out.fill(999.0)
            if (calls == 1) false else { out.fill(0.0); out[0] = 3.0; true }
        }, { _, _ -> 2.0 })
        reader.read(MPV_SAMPLE_SVP_RUNTIME)
        assertEquals(0L, reader.dropped)
        assertEquals(2, reader.bypass)
        assertEquals(2, reader.passthrough)
        assertEquals(0L, reader.nativeCost)
        reader.read(MPV_SAMPLE_DROPS)
        assertEquals(3L, reader.dropped)
        assertEquals(0, reader.bypass)
        assertEquals(0, reader.passthrough)
        assertEquals(2, calls)
    }

    @Test fun svpMetadataIsReadAsStringsBecauseMpvCannotConvertItToDouble() {
        // Shield log: bypass "1" for minutes while the DOUBLE read kept returning 0.
        val strings = mapOf(
            "vf-metadata/plex-svp/bypass" to "1",
            "vf-metadata/plex-svp/analysis-us" to "1679767",
            "vf-metadata/plex-svp/synthesis-us" to " 200 ",
            "vf-metadata/plex-svp/passthrough" to "5",
        )
        val reader = MpvRenderSampleReader({ mode, out ->
            out.fill(0.0)
            if (mode != MPV_SAMPLE_SVP_RUNTIME) { out[0] = 4.0; out[1] = 1.0 }
            true
        }, { _, fallback -> fallback }, { strings[it] })
        reader.read(MPV_SAMPLE_SVP_RUNTIME)
        assertEquals(1, reader.bypass)
        assertEquals(5, reader.passthrough)
        reader.read(MPV_SAMPLE_DROPS_SVP)
        assertEquals(5L, reader.dropped)
        assertEquals(1, reader.bypass)
        assertEquals(1_679_967L, reader.nativeCost)
        assertEquals(0, reader.passthrough)
        reader.read(MPV_SAMPLE_DROPS)
        assertEquals(0, reader.bypass)
        assertEquals(0L, reader.nativeCost)
    }

    @Test fun missingOrGarbledMetadataReadsAsZero() {
        val reader = MpvRenderSampleReader({ _, out -> out.fill(0.0); true }, { _, f -> f },
            { if (it.endsWith("bypass")) "n/a" else null })
        reader.read(MPV_SAMPLE_SVP_RUNTIME)
        assertEquals(0, reader.bypass)
        assertEquals(0, reader.passthrough)
    }
}
