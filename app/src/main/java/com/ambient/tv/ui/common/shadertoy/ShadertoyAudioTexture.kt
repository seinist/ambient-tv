package com.ambient.tv.ui.common.shadertoy

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shadertoy's audio input: a 512×2 byte texture, row 0 the spectrum and row 1 the waveform,
 * computed like Kodi's Shadertoy visualization (and the Web Audio analyser Shadertoy uses):
 * 1024 mono samples, Blackman window, magnitude / N, smoothing 0.8, -100…-30 dB to 0…255, and
 * the waveform as (sample + 1) · 128.
 *
 * [push] may run on an audio thread; [render] runs on the GL thread. Neither ever waits for the other:
 * a frame that finds the buffer busy keeps the last texture.
 */
class ShadertoyAudioTexture {
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val ring = FloatArray(RING)
    private var end = 0
    private var written = 0L
    private var renderedAt = -1L
    private var silentFrames = 0

    private val window = FloatArray(SIZE) { i ->
        val x = i.toDouble() / SIZE
        (0.42 - 0.5 * cos(2 * PI * x) + 0.08 * cos(4 * PI * x)).toFloat()
    }
    private val mono = FloatArray(SIZE)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val smoothed = FloatArray(BANDS)
    private val cosTable = FloatArray(SIZE / 2) { cos(2 * PI * it / SIZE).toFloat() }
    private val sinTable = FloatArray(SIZE / 2) { sin(2 * PI * it / SIZE).toFloat() }
    private val reversed = IntArray(SIZE) { Integer.reverse(it) ushr (32 - BITS) }

    /** Interleaved stereo floats (L, R, …), as Media3's and Spotify's PCM sinks deliver them. */
    fun pushStereo(samples: FloatArray, frames: Int = samples.size / 2) {
        if (frames <= 0 || !lock.tryLock()) return
        try {
            val start = (frames - RING).coerceAtLeast(0)
            for (frame in start until frames) {
                val sample = (samples[frame * 2] + samples[frame * 2 + 1]) * 0.5f
                // One non-finite float would otherwise poison all smoothed FFT bins indefinitely.
                ring[end] = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
                end = (end + 1) % RING
            }
            written += frames - start
        } finally {
            lock.unlock()
        }
    }

    /**
     * Fills [texture] (1024 bytes: 512 spectrum, then 512 waveform) for one frame. Without new
     * samples the spectrum decays and the waveform flattens, as when the music pauses.
     * Returns false when nothing changed and the previous upload is still correct.
     */
    fun render(texture: ByteArray): Boolean {
        require(texture.size >= SIZE)
        val fresh: Boolean
        if (!lock.tryLock()) return false
        try {
            fresh = written != renderedAt
            renderedAt = written
            if (fresh) {
                for (i in 0 until SIZE) mono[i] = ring[(end - SIZE + i + RING * 2) % RING]
            }
        } finally {
            lock.unlock()
        }
        if (!fresh) {
            // Between two audio callbacks Shadertoy also holds the texture; after about a quarter
            // second without audio the music has stopped, so the spectrum decays to silence.
            if (silentFrames < SILENCE_FRAMES) {
                silentFrames++
                return false
            }
            if (smoothed.all { it < SILENT } && mono.all { it == 0f }) return false
            mono.fill(0f)
        } else {
            silentFrames = 0
        }
        analyze(texture)
        return true
    }

    fun reset() {
        lock.lock()
        try {
            ring.fill(0f)
            end = 0
            written = 0
            renderedAt = -1
        } finally {
            lock.unlock()
        }
        smoothed.fill(0f)
        mono.fill(0f)
        silentFrames = 0
    }

    private fun analyze(texture: ByteArray) {
        for (i in 0 until SIZE) {
            re[reversed[i]] = mono[i] * window[i]
            im[i] = 0f
        }
        var size = 2
        while (size <= SIZE) {
            val half = size / 2
            val step = SIZE / size
            var start = 0
            while (start < SIZE) {
                for (k in 0 until half) {
                    val wr = cosTable[k * step]
                    val wi = -sinTable[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += size
            }
            size *= 2
        }
        for (i in 0 until BANDS) {
            val magnitude = sqrt(re[i] * re[i] + im[i] * im[i]) / SIZE
            smoothed[i] = SMOOTHING * smoothed[i] + (1f - SMOOTHING) * magnitude
            val db = if (smoothed[i] > 0f) 20f * log10(smoothed[i]) else MIN_DB
            texture[i] = (255f * (db - MIN_DB) / (MAX_DB - MIN_DB)).toInt().coerceIn(0, 255).toByte()
        }
        // The waveform of the newest half, like the oscilloscope row of Shadertoy's texture.
        for (i in 0 until BANDS) {
            texture[BANDS + i] = ((mono[BANDS + i] + 1f) * 128f).toInt().coerceIn(0, 255).toByte()
        }
    }

    companion object {
        const val SIZE = 1024
        const val BANDS = SIZE / 2
        private const val BITS = 10
        private const val RING = 4096
        private const val SMOOTHING = 0.8f
        private const val MIN_DB = -100f
        private const val MAX_DB = -30f
        private const val SILENT = 1e-6f
        // Frames without new audio before the picture treats the music as stopped (about 1/4 s).
        private const val SILENCE_FRAMES = 15
    }
}
