package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvTextSampleReaderTest {
    private val names = listOf(
        listOf("video-params/gamma", "video-dec-params/gamma"),
        listOf("current-vo", "gpu-api"),
        listOf("hwdec-current", "video-codec-name"),
        listOf("video-target-params/gamma", "video-target-params/primaries", "video-target-params/pixelformat"),
    )

    @Test fun liveValuesAndLegacyPropertyOrderMatchAcrossGroups() {
        val inputs = listOf(null, "", " ", "PQ", "hlg", "bt.709", "gpu-next", "vulkan", "opengl", "mediacodec", "hevc", "p010", "日本語")
        val sample = arrayOfNulls<String>(3)
        var scratch: Array<String?>? = null
        var missingCalls = 0
        var mode = 0
        val reads = mutableListOf<String>()
        val native = MpvTextSampleReader({ m, out ->
            if (scratch != null) check(scratch === out)
            scratch = out
            out.fill(null)
            for (i in names[m].indices) out[i] = sample[i]
            true
        }, { error("unexpected legacy read") })
        val legacy = MpvTextSampleReader({ _, _ -> missingCalls++; throw UnsatisfiedLinkError("old library") }, { name ->
            reads += name
            sample[names[mode].indexOf(name)]
        })
        for (a in inputs) for (b in inputs) for (c in inputs) {
            sample[0] = a; sample[1] = b; sample[2] = c
            for (m in names.indices) {
                mode = m
                reads.clear()
                native.read(mode); legacy.read(mode)
                assertEquals(a, native.first); assertEquals(a, legacy.first)
                assertEquals(b, native.second); assertEquals(b, legacy.second)
                val third = if (names[mode].size == 3) c else null
                assertEquals(third, native.third); assertEquals(third, legacy.third)
                assertEquals(names[mode], reads)
            }
        }
        assertEquals(1, missingCalls)
    }

    @Test fun partialFailureClearsScratchAndNativeCanRetry() {
        var calls = 0
        val reader = MpvTextSampleReader({ _, out ->
            calls++
            out.fill("stale")
            if (calls == 1) false else { out.fill(null); out[0] = "live"; true }
        }, { name -> if (name == "current-vo") "gpu" else null })
        reader.read(MPV_TEXT_ROUTE)
        assertEquals("gpu", reader.first)
        assertEquals(null, reader.second)
        assertEquals(null, reader.third)
        reader.read(MPV_TEXT_TRANSFER)
        assertEquals("live", reader.first)
        assertEquals(null, reader.second)
        assertEquals(null, reader.third)
        assertEquals(2, calls)
    }
}
