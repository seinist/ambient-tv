package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmAudioDspDifferentialTest {
    @Test fun normalizationAndNightTransitionsPreserveEverySample() {
        val rng = Random(769)
        for (rate in listOf(8000, 44100, 48000, 96000)) for (channels in 1..8) {
            val dsp = PcmAudioDsp(rate, channels)
            val reference = LegacyDynamics(rate, channels)
            val frame = FloatArray(channels)
            val expected = FloatArray(channels)
            repeat(8192) { n ->
                if (n % 127 == 0) {
                    val options = AudioOptions(normalize = rng.nextBoolean(), night = rng.nextBoolean(),
                        eqEnabled = rng.nextBoolean(), preampDb = -rng.nextInt(13))
                    dsp.configure(options)
                    reference.configure(options)
                }
                for (c in frame.indices) {
                    frame[c] = when (n % 7) {
                        0 -> 0f
                        1 -> 1f
                        2 -> -1f
                        3 -> -0.0f
                        else -> rng.nextFloat() * 2f - 1f
                    }
                    expected[c] = frame[c]
                }
                dsp.process(frame)
                reference.process(expected)
                for (c in frame.indices) assertEquals(expected[c].toRawBits(), frame[c].toRawBits())
            }
        }
    }

    @Test fun noncanonicalPlanAndUnrelatedEditsKeepCanonicalDspHistory() {
        val rng = Random(644)
        val raw = PcmAudioDsp(48000, 6)
        val canonical = PcmAudioDsp(48000, 6)
        val frame = FloatArray(6)
        val expected = FloatArray(6)
        val mutableBands = MutableList(10) { 0 }
        repeat(4096) { n ->
            if (n % 97 == 0) mutableBands[rng.nextInt(10)] = rng.nextInt(-24, 25)
            val requested = AudioOptions(
                channels = if (n % 2 == 0) "5.1" else "7.1",
                delayMs = n, forceChannels = 8, eqEnabled = n % 127 < 100,
                eqDb = mutableBands, preampDb = -18, dialogue = n % 9,
                night = n % 57 < 40, normalize = n % 313 < 200,
            )
            raw.configure(requested)
            canonical.configure(requested.normalized().copy(channels = "auto", delayMs = 0))
            for (c in frame.indices) {
                frame[c] = rng.nextFloat() * 2f - 1f
                expected[c] = frame[c]
            }
            raw.process(frame)
            canonical.process(expected)
            for (c in frame.indices) assertEquals(expected[c].toRawBits(), frame[c].toRawBits())
        }
    }

    // Frozen original scalar dynamics equations, with zero EQ bands/dialogue.
    private class LegacyDynamics(rate: Int, private val channels: Int) {
        private var options = AudioOptions()
        private var gain = 1.0
        private var normalizationGain = 1.0
        private var compressorGain = 1.0
        private var energy = 0.0
        private val energyRate = 1.0 - exp(-1.0 / (rate * 0.25))
        private val rise = 1.0 - exp(-1.0 / (rate * 0.5))
        private val fall = 1.0 - exp(-1.0 / (rate * 0.01))

        fun configure(next: AudioOptions) {
            if (next == options) return
            val previous = options
            options = next.normalized()
            gain = if (options.eqEnabled) 10.0.pow(options.preampDb / 20.0) else 1.0
            if (previous.normalize != options.normalize) {
                normalizationGain = 1.0
                energy = 0.0
            }
            if (previous.night != options.night) compressorGain = 1.0
        }

        fun process(frame: FloatArray) {
            if (!options.eqEnabled && !options.night && !options.normalize) return
            var square = 0.0
            for (c in 0 until channels) {
                val value = frame[c].toDouble() * gain
                frame[c] = value.toFloat()
                square += value * value
            }
            energy += energyRate * (square / channels - energy)
            if (options.normalize) {
                val rms = sqrt(energy)
                val target = if (rms < 0.003) 1.0 else (0.14 / rms).coerceIn(0.25, 2.0)
                normalizationGain += (if (target < normalizationGain) fall else rise) * (target - normalizationGain)
            } else normalizationGain = 1.0
            var peak = 0.0
            for (c in 0 until channels) peak = max(peak, abs(frame[c].toDouble()) * normalizationGain)
            if (options.night) {
                val target = if (peak > 0.125) (peak / 0.125).pow(-0.75) else 1.0
                compressorGain += (if (target < compressorGain) fall else rise) * (target - compressorGain)
            } else compressorGain = 1.0
            val combined = normalizationGain * compressorGain
            val ceiling = if (peak * compressorGain > 0.95) 0.95 / (peak * compressorGain) else 1.0
            for (c in 0 until channels) frame[c] = (frame[c] * combined * ceiling).toFloat()
        }
    }
}
