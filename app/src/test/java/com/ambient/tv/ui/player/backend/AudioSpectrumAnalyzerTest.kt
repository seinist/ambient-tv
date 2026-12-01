package com.ambient.tv.ui.player.backend

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioSpectrumAnalyzerTest {
    @Test
    fun pcmOnlySinkReceivesFiniteClampedValuesWithoutSpectrumWork() {
        val analyzer = AudioSpectrumAnalyzer()
        assertFalse(analyzer.spectrumWorkspaceAllocated)
        val packets = mutableListOf<FloatArray>()
        val sink = AudioPcmSink { packets.add(it.copyOf()) }
        analyzer.addPcmSink(sink)
        val pcm = FloatArray(1024) { 0.25f }
        pcm[0] = Float.NaN
        pcm[1] = Float.POSITIVE_INFINITY
        pcm[2] = 2f
        pcm[3] = -2f
        analyzer.feedMonoFloat(pcm)
        assertEquals(2, packets.size)
        assertFalse(analyzer.spectrumWorkspaceAllocated)
        // Mono input arrives as interleaved stereo with both channels equal.
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 1f, 1f, -1f, -1f), packets[0].copyOf(8), 0f)
        assertTrue(analyzer.snapshot().all { it == 0f })
        analyzer.removePcmSink(sink)
        analyzer.feedMonoFloat(pcm)
        assertEquals(2, packets.size)
    }

    @Test
    fun pcmSinkKeepsStereoChannelsSeparate() {
        val analyzer = AudioSpectrumAnalyzer()
        val packets = mutableListOf<FloatArray>()
        analyzer.addPcmSink { packets.add(it.copyOf()) }
        analyzer.flush(48000, 2, C.ENCODING_PCM_16BIT)
        val buffer = java.nio.ByteBuffer.allocate(512 * 4).order(java.nio.ByteOrder.nativeOrder())
        repeat(512) {
            buffer.putShort(16384)
            buffer.putShort(-16384)
        }
        buffer.flip()
        analyzer.handleBuffer(buffer)
        assertEquals(1, packets.size)
        assertEquals(1024, packets[0].size)
        assertEquals(0.5f, packets[0][0], 0f)
        assertEquals(-0.5f, packets[0][1], 0f)
        assertEquals(-0.5f, packets[0][1023], 0f)
    }

    @Test
    fun fftDetectsToneAndFlushInvalidatesOldSpectrum() {
        val analyzer = AudioSpectrumAnalyzer()
        assertFalse(analyzer.spectrumWorkspaceAllocated)
        analyzer.addSpectrumConsumer()
        assertTrue(analyzer.spectrumWorkspaceAllocated)
        try {
            val rate = 48000
            val samples = FloatArray(1024) { sin(2 * PI * 1000 * it / rate).toFloat() }
            analyzer.feedMonoFloat(samples, rate)
            val deadline = System.nanoTime() + 3_000_000_000L
            var snapshot = analyzer.snapshot()
            while (snapshot.all { it == 0f } && System.nanoTime() < deadline) {
                Thread.sleep(5)
                snapshot = analyzer.snapshot()
            }
            assertTrue(snapshot.any { it > 0.4f })
            val display = analyzer.snapshotForDisplay(FloatArray(AudioSpectrumAnalyzer.BAND_COUNT))
            assertArrayEquals(snapshot, display, 0f)
            assertSame(display, analyzer.snapshotForDisplay(display))
            display[0] = 100f
            assertArrayEquals(snapshot, analyzer.snapshotForDisplay(display), 0f)
            val strongest = snapshot.indices.maxByOrNull { snapshot[it] }!!
            // 1 kHz lies in the middle of the logarithmic 55 Hz–18 kHz range.
            assertTrue("dominant band: $strongest", strongest in 14..18)
            analyzer.flush(rate, 1, C.ENCODING_PCM_FLOAT)
            assertTrue(analyzer.snapshot().all { it == 0f })
            val cleared = analyzer.snapshotForDisplay(display)
            assertTrue(cleared.all { it.toRawBits() == 0 })
            assertSame(cleared, analyzer.snapshotForDisplay(cleared))
            analyzer.feedMonoFloat(samples, rate)
            analyzer.removeSpectrumConsumer()
            assertTrue(analyzer.snapshot().all { it == 0f })
        } finally {
            analyzer.removeSpectrumConsumer()
        }
    }

    @Test fun displaySnapshotsKeepOnlyOwnedChangedValues() {
        val zero = FloatArray(AudioSpectrumAnalyzer.BAND_COUNT)
        assertSame(zero, displaySpectrumSnapshot(zero, null))
        assertSame(zero, displaySpectrumSnapshot(zero, zero.copyOf()))
        val published = FloatArray(AudioSpectrumAnalyzer.BAND_COUNT) { 0.25f }
        val display = displaySpectrumSnapshot(zero, published)
        assertNotSame(published, display)
        assertArrayEquals(published, display, 0f)
        assertSame(display, displaySpectrumSnapshot(display, published.copyOf()))
        published.fill(0.75f)
        assertTrue(display.all { it == 0.25f })
        val negativeZero = FloatArray(AudioSpectrumAnalyzer.BAND_COUNT) { -0f }
        assertTrue(displaySpectrumSnapshot(negativeZero, null).all { it.toRawBits() == 0 })
    }

    @Test fun transformWorkspacesRemainIndependentAndAbsentWithoutSpectrumDemand() {
        val first = AudioSpectrumAnalyzer()
        val second = AudioSpectrumAnalyzer()
        val idle = AudioSpectrumAnalyzer()
        val rate = 48000
        val samples = FloatArray(1024) { sin(2 * PI * 1000 * it / rate).toFloat() }
        idle.flush(rate, 1, C.ENCODING_PCM_FLOAT)
        idle.feedMonoFloat(samples, rate)
        assertTrue(idle.snapshot().all { it == 0f })
        assertFalse(idle.spectrumWorkspaceAllocated)
        first.addSpectrumConsumer()
        assertTrue(first.spectrumWorkspaceAllocated)
        assertFalse(second.spectrumWorkspaceAllocated)
        second.addSpectrumConsumer()
        try {
            fun oneWindow(analyzer: AudioSpectrumAnalyzer): FloatArray {
                analyzer.feedMonoFloat(samples, rate)
                val deadline = System.nanoTime() + 3_000_000_000L
                var snapshot = analyzer.snapshot()
                while (snapshot.all { it == 0f } && System.nanoTime() < deadline) {
                    Thread.sleep(5)
                    snapshot = analyzer.snapshot()
                }
                assertTrue(snapshot.any { it > .4f })
                return snapshot
            }
            val a = oneWindow(first)
            val b = oneWindow(second)
            assertArrayEquals(a, b, 0f)
            first.flush(rate, 1, C.ENCODING_PCM_FLOAT)
            assertTrue(first.snapshot().all { it == 0f })
            assertArrayEquals(b, second.snapshot(), 0f)
            first.removeSpectrumConsumer()
            first.addSpectrumConsumer()
            assertTrue(first.spectrumWorkspaceAllocated)
            assertFalse(idle.spectrumWorkspaceAllocated)
        } finally {
            first.removeSpectrumConsumer()
            second.removeSpectrumConsumer()
        }
    }

    @Test fun allPcmEncodingsRetainDownmixAndBufferOwnership() {
        val formats = listOf(C.ENCODING_PCM_8BIT to 1, C.ENCODING_PCM_16BIT to 2,
            C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4, C.ENCODING_PCM_FLOAT to 4)
        for ((encoding, bytes) in formats) for (channels in listOf(1, 2, 6, 8))
            for (direct in listOf(false, true)) for (spectrum in listOf(false, true)) {
                val analyzer = AudioSpectrumAnalyzer()
                val packets = mutableListOf<FloatArray>()
                val sink = AudioPcmSink { packets.add(it.copyOf()) }
                analyzer.addPcmSink(sink)
                if (spectrum) analyzer.addSpectrumConsumer()
                try {
                    analyzer.flush(48000, channels, encoding)
                    val prefix = 3
                    val frameBytes = bytes * channels
                    val tail = frameBytes - 1
                    val limit = prefix + 1024 * frameBytes + tail
                    val buffer = (if (direct) ByteBuffer.allocateDirect(limit + 7) else ByteBuffer.allocate(limit + 7))
                        .order(ByteOrder.nativeOrder())
                    val expected = FloatArray(1024 * 2)
                    buffer.position(prefix)
                    for (frame in 0 until 1024) {
                        val samples = FloatArray(channels)
                        for (channel in 0 until channels) {
                            // Exactly representable signed quarter-scale samples.
                            val quarter = ((frame / 12 + channel) % 8) - 4
                            val sample = quarter / 4f
                            when (encoding) {
                                C.ENCODING_PCM_8BIT -> buffer.put((128 + quarter * 32).toByte())
                                C.ENCODING_PCM_16BIT -> buffer.putShort((quarter * 8192).toShort())
                                C.ENCODING_PCM_24BIT -> {
                                    val value = quarter * 2_097_152
                                    buffer.put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
                                }
                                C.ENCODING_PCM_32BIT -> buffer.putInt(quarter * 536_870_912)
                                C.ENCODING_PCM_FLOAT -> buffer.putFloat(sample)
                            }
                            samples[channel] = sample
                        }
                        val shared = if (channels > 2) samples.drop(2).average().toFloat() else 0f
                        expected[frame * 2] = if (channels > 2) (samples[0] + shared) * 0.5f else samples[0]
                        val right = samples[if (channels == 1) 0 else 1]
                        expected[frame * 2 + 1] = if (channels > 2) (right + shared) * 0.5f else right
                    }
                    buffer.position(prefix).limit(limit)
                    analyzer.handleBuffer(buffer)
                    assertEquals(prefix, buffer.position())
                    assertEquals(limit, buffer.limit())
                    assertEquals(ByteOrder.nativeOrder(), buffer.order())
                    assertEquals(2, packets.size)
                    assertArrayEquals(expected, packets[0] + packets[1], 0f)
                    assertEquals(spectrum, analyzer.spectrumWorkspaceAllocated)
                    if (!spectrum) assertTrue(analyzer.snapshot().all { it == 0f })
                    analyzer.flush(48000, channels, encoding)
                    assertTrue(analyzer.snapshot().all { it == 0f })
                } finally {
                    if (spectrum) analyzer.removeSpectrumConsumer()
                    analyzer.removePcmSink(sink)
                }
            }
    }
}
