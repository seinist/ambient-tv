package com.ambient.tv.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkAccentSamplingTest {
    @Test fun sparseSamplingMatchesPreviousScoreAndFirstBestTieBreaking() {
        val random = Random(642)
        val fallback = Color(0xFFE5A00D)
        repeat(1500) {
            val width = random.nextInt(1, 120)
            val height = random.nextInt(1, 90)
            val offset = random.nextInt(0, 4)
            val stride = width + random.nextInt(0, 5)
            val map = PixelMap(IntArray(offset + stride * height) { random.nextInt() },
                width, height, offset, stride)
            assertEquals(previous(map, fallback), sampleArtworkAccent(map, fallback))
        }
    }

    @Test fun fallbackAndFirstMatchingColorRemainUnchanged() {
        val fallback = Color(0xFFABCDEF)
        val gray = PixelMap(intArrayOf(0xFF000000.toInt(), 0xFF808080.toInt(), 0xFFFFFFFF.toInt()), 3, 1, 0, 3)
        assertEquals(fallback, sampleArtworkAccent(gray, fallback))
        val repeated = PixelMap(intArrayOf(0x4000FF00, 0xFF00FF00.toInt()), 2, 1, 0, 2)
        assertEquals(Color(0xFF00FF00), sampleArtworkAccent(repeated, fallback))
    }

    private fun previous(map: PixelMap, fallback: Color): Color {
        val stepX = (map.width / 12).coerceAtLeast(1)
        val stepY = (map.height / 8).coerceAtLeast(1)
        var best = fallback
        var bestScore = 0f
        var y = 0
        while (y < map.height) {
            var x = 0
            while (x < map.width) {
                val c = map[x, y]
                val max = maxOf(c.red, c.green, c.blue)
                val min = minOf(c.red, c.green, c.blue)
                val saturation = if (max <= 0f) 0f else (max - min) / max
                val luminance = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
                val score = saturation * (1f - kotlin.math.abs(luminance - 0.55f))
                if (luminance in 0.20f..0.86f && saturation > 0.22f && score > bestScore) {
                    best = c.copy(alpha = 1f)
                    bestScore = score
                }
                x += stepX
            }
            y += stepY
        }
        return best
    }
}
