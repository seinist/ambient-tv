package com.ambient.tv.ui.player

import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Media3ColorMatrixDownscalerTest {
    private fun apply(matrix: FloatArray, rgb: FloatArray): FloatArray =
        FloatArray(3) { row -> (0 until 3).sumOf { column -> (matrix[column * 4 + row] * rgb[column]).toDouble() }.toFloat() }

    @Test fun colourMatrixIsMpvsHookInMedia3sColumnMajorLayout() {
        val matrix = media3ColorMatrix("601_to_709")
        // Red channel of MPV's hook: dot(vec3(1.086400, -0.072349, -0.014051), c.rgb).
        val red = apply(matrix, floatArrayOf(1f, 0f, 0f))
        assertEquals(1.086400f, red[0], 1e-6f)
        assertEquals(0.096546f, red[1], 1e-6f)
        assertEquals(-0.014106f, red[2], 1e-6f)
        assertEquals(1f, matrix[15], 0f)
        // Alpha row and column stay untouched.
        for (i in 0 until 3) { assertEquals(0f, matrix[i * 4 + 3], 0f); assertEquals(0f, matrix[12 + i], 0f) }
    }

    @Test fun bothCorrectionsUndoEachOther() {
        // M709 * inv(M601) and M601 * inv(M709) are inverses: the transcribed values must agree.
        val there = media3ColorMatrix("601_to_709")
        val back = media3ColorMatrix("709_to_601")
        for (rgb in listOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0.2f, 0.5f, 0.8f))) {
            val result = apply(back, apply(there, rgb))
            for (c in 0 until 3) assertTrue("channel $c of ${rgb.toList()}: ${result[c]}", abs(result[c] - rgb[c]) < 2e-3f)
        }
        // White stays white (both matrices keep luma of grey).
        val white = apply(there, floatArrayOf(1f, 1f, 1f))
        white.forEach { assertEquals(1f, it, 2e-3f) }
    }

    @Test fun colourMatrixRunsFirstAndCountsAsAChoice() {
        val options = Media3ImageOptions(colorMatrix = "601_to_709", deband = "light").withProcessingFromChoices()
        assertTrue(options.enabled)
        val plan = media3EffectPlan(options, upscaling = false)
        assertEquals(Media3Stage.ColorMatrix("601_to_709"), plan.first())
        assertTrue(Media3ImageOptions(colorMatrix = "709_to_601").hasProcessing())
        assertFalse(Media3ImageOptions().hasProcessing())
        assertEquals("auto", Media3ImageOptions(colorMatrix = "bogus").normalized().colorMatrix)
        assertEquals("709_to_601", Media3ImageOptions(colorMatrix = "709_to_601").normalized().colorMatrix)
        // A stand-alone matrix is no fusable gamma predecessor.
        val fused = media3FusedStages(listOf(Media3Stage.ColorMatrix("601_to_709"), Media3Stage.Gamma(5)))
        assertEquals(2, fused.size)
    }

    @Test fun everyOfferedDownscalerIsASeparableKernelOrAnOwnEffect() {
        val own = setOf("display", "lanczos", "ssim_down")
        val keys = VideoImageCatalog.media3Downscalers.keys
        // MPV's separable built-ins are all offered, its polar (EWA) ones are not.
        val mpvSeparable = VideoImageCatalog.mpvBuiltins.keys.filterNot { it.startsWith("ewa_") || it == "oversample" }
        assertTrue(keys.containsAll(mpvSeparable))
        assertTrue(keys.none { it.startsWith("ewa_") })
        for (key in keys - own) {
            val kernel = MEDIA3_KERNELS[key] ?: MEDIA3_DOWNSCALE_ONLY_KERNELS[key]
            assertNotNull("downscaler $key has no kernel", kernel)
            assertFalse("downscaler $key is polar", kernel!!.polar)
        }
    }

    @Test fun downscaleOnlyKernelsLeaveTheUpscalersAlone() {
        // As upscalers these keys keep Media3's cubic shader and the display's bilinear.
        for (key in MEDIA3_DOWNSCALE_ONLY_KERNELS.keys) assertFalse(key in MEDIA3_KERNEL_SCALERS)
        assertEquals(1.0, MEDIA3_DOWNSCALE_ONLY_KERNELS.getValue("bilinear").value(0.0), 1e-9)
        assertEquals(0.5, MEDIA3_DOWNSCALE_ONLY_KERNELS.getValue("bilinear").value(0.5), 1e-9)
        // Catmull-Rom interpolates: 1 at the centre, 0 at the neighbours.
        assertEquals(1.0, MEDIA3_DOWNSCALE_ONLY_KERNELS.getValue("catmull_rom").value(0.0), 1e-9)
        assertEquals(0.0, MEDIA3_DOWNSCALE_ONLY_KERNELS.getValue("catmull_rom").value(1.0), 1e-9)
        val plan = media3EffectPlan(Media3ImageOptions(downscaler = "catmull_rom").withProcessingFromChoices(),
            upscaling = false, downscaling = true)
        assertEquals(listOf<Media3Stage>(Media3Stage.Downscale("catmull_rom", 0)), plan)
    }
}
