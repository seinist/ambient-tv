package com.ambient.tv.ui.common.shadertoy

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadertoyAudioTextureTest {
    private fun tone(bin: Int, amplitude: Float = 0.5f) = FloatArray(ShadertoyAudioTexture.SIZE * 2) { index ->
        val frame = index / 2
        (amplitude * sin(2 * PI * bin * frame / ShadertoyAudioTexture.SIZE)).toFloat()
    }

    @Test
    fun `a tone peaks at its bin and the waveform swings around 128`() {
        val texture = ShadertoyAudioTexture()
        val bytes = ByteArray(ShadertoyAudioTexture.SIZE)
        // Quiet enough that the peak stays below the -30 dB ceiling and its neighbours stay lower.
        repeat(20) {
            texture.pushStereo(tone(64, amplitude = 0.01f))
            assertTrue(texture.render(bytes))
        }
        val spectrum = (0 until ShadertoyAudioTexture.BANDS).map { bytes[it].toInt() and 255 }
        assertEquals(64, spectrum.indices.maxBy { spectrum[it] })
        assertTrue(spectrum[64] > 140)
        assertTrue(spectrum[300] < spectrum[64] / 2)
        texture.pushStereo(tone(64))
        assertTrue(texture.render(bytes))
        val wave = (0 until ShadertoyAudioTexture.BANDS).map { bytes[ShadertoyAudioTexture.BANDS + it].toInt() and 255 }
        assertTrue(wave.max() > 180 && wave.min() < 76)
    }

    @Test
    fun `no new audio holds the picture, then decays to silence`() {
        val texture = ShadertoyAudioTexture()
        val bytes = ByteArray(ShadertoyAudioTexture.SIZE)
        repeat(10) {
            texture.pushStereo(tone(32))
            texture.render(bytes)
        }
        val loud = bytes[32].toInt() and 255
        assertFalse(texture.render(bytes))
        var changed = false
        repeat(200) { changed = texture.render(bytes) || changed }
        assertTrue(changed)
        assertTrue((bytes[32].toInt() and 255) < loud)
        assertEquals(128, bytes[ShadertoyAudioTexture.BANDS + 10].toInt() and 255)
    }

    @Test
    fun `invalid decoder samples do not permanently silence the FFT`() {
        val audio = ShadertoyAudioTexture()
        val pixels = ByteArray(ShadertoyAudioTexture.SIZE)
        audio.pushStereo(floatArrayOf(Float.NaN, 0f, Float.POSITIVE_INFINITY, 0f))
        audio.render(pixels)
        audio.pushStereo(tone(32))
        assertTrue(audio.render(pixels))
        assertTrue((pixels[32].toInt() and 255) > 100)
    }
}
