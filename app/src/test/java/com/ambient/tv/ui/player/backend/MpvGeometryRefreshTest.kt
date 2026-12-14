package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvGeometryRefreshTest {
    @Test fun liveNativeGeometryReusesScratchAndSelectsProperties() {
        var previous: DoubleArray? = null
        var calls = 0
        val reader = MpvGeometryReader({ display, values ->
            if (previous != null) check(previous === values)
            previous = values
            calls++
            values[0] = if (display) 1920.0 + calls else 1280.0 + calls
            values[1] = if (display) 1080.0 else 720.0
            true
        }, { error("unexpected legacy read: $it") })
        reader.read(true)
        assertEquals(1921.0, reader.width, 0.0)
        assertEquals(1080.0, reader.height, 0.0)
        reader.read(false)
        assertEquals(1282.0, reader.width, 0.0)
        assertEquals(720.0, reader.height, 0.0)
        reader.clear()
        assertEquals(0.0, reader.width, 0.0)
        assertEquals(0.0, reader.height, 0.0)
        reader.read(true)
        assertEquals(1923.0, reader.width, 0.0)
        assertEquals(3, calls)
    }

    @Test fun missingNativeSymbolFallsBackOnlyOnceAndPreservesOrder() {
        var nativeCalls = 0
        val names = mutableListOf<String>()
        val reader = MpvGeometryReader({ _, _ ->
            nativeCalls++
            throw UnsatisfiedLinkError("old library")
        }, { name -> names += name; names.size.toDouble() })
        reader.read(true)
        assertEquals(1.0, reader.width, 0.0)
        assertEquals(2.0, reader.height, 0.0)
        reader.read(false)
        assertEquals(3.0, reader.width, 0.0)
        assertEquals(4.0, reader.height, 0.0)
        assertEquals(1, nativeCalls)
        assertEquals(listOf("video-params/dw", "video-params/dh", "width", "height"), names)
    }

    @Test fun failedNativeReadUsesBothLegacyValuesWithoutDisablingNative() {
        var calls = 0
        val reader = MpvGeometryReader({ _, values ->
            calls++
            values[0] = 999.0
            values[1] = 888.0
            calls == 2
        }, { name -> if (name == "width") 640.0 else 480.0 })
        reader.read(false)
        assertEquals(640.0, reader.width, 0.0)
        assertEquals(480.0, reader.height, 0.0)
        reader.read(false)
        assertEquals(999.0, reader.width, 0.0)
        assertEquals(888.0, reader.height, 0.0)
        assertEquals(2, calls)
    }

    @Test fun numericGeometryMatchesPreviousNullableSignature() {
        val state = MpvGeometryRefreshState()
        var previous: String? = null
        val dimensions = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            -100.0, -0.0, 0.0, 0.9, 1.0, 1280.0, 1920.0, 1920.9, 3840.0, Double.MAX_VALUE)
        val surfaces = listOf(-1, 0, 720, 1080, 2160, Int.MAX_VALUE)
        for (active in listOf(false, true, false, true)) {
            for (w in dimensions) for (h in dimensions) for (ow in surfaces) for (oh in surfaces) {
                val next = if (active) mpvUpscalerGeometrySignature(w, h, ow, oh) else null
                assertEquals(next != previous, state.update(active, w, h, ow, oh))
                assertEquals(false, state.update(active, w, h, ow, oh))
                previous = next
            }
        }
        state.reset()
        assertEquals(false, state.update(false, 1920.0, 1080.0, 3840, 2160))
        assertEquals(true, state.update(true, 1920.0, 1080.0, 3840, 2160))
    }
}
