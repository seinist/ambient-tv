package com.ambient.tv.ui.player.backend

import androidx.media3.common.C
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
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, -1f), packets[0].copyOf(4), 0f)
        assertTrue(analyzer.snapshot().all { it == 0f })
        analyzer.removePcmSink(sink)
        analyzer.feedMonoFloat(pcm)
        assertEquals(2, packets.size)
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
}
