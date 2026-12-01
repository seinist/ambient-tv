package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class MoonlightPcmDownmixTest {
    @Test fun coherentPeaksStayLinearAndKeepBothChannelsLinked() {
        for (channels in listOf(6, 8)) {
            for (sample in listOf(-32768, -29490, -1234, 0, 1234, 29490, 32767)) {
                val input = ShortArray(channels * 7) { sample.toShort() }
                val output = ShortArray(14)
                moonlightDownmixStereo(input, output, 7, channels)
                assertTrue(output.all { abs(it.toInt() - sample) <= 1 })
            }
        }
    }

    @Test fun isolatedSpeakersRetainTheirRelativeGainAndSide() {
        val left = floatArrayOf(1f, 0f, .707f, .25f, .707f, 0f, .5f, 0f)
        val right = floatArrayOf(0f, 1f, .707f, .25f, 0f, .707f, 0f, .5f)
        for (channels in listOf(6, 8)) {
            val denominator = if (channels == 8) 3.164f else 2.664f
            for (speaker in 0 until channels) {
                val input = ShortArray(channels * 5)
                for (frame in 0 until 5) input[frame * channels + speaker] = 16000
                val output = ShortArray(12) { 123 }
                moonlightDownmixStereo(input, output, 5, channels)
                for (frame in 0 until 5) {
                    assertTrue(abs(output[frame * 2].toInt() - (16000 * left[speaker] / denominator).toInt()) <= 1)
                    assertTrue(abs(output[frame * 2 + 1].toInt() - (16000 * right[speaker] / denominator).toInt()) <= 1)
                }
                assertEquals(123, output[10].toInt())
                assertEquals(123, output[11].toInt())
            }
        }
    }
}
