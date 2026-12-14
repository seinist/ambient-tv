package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightFramePacerTest {
    @Test fun latencyDoesNotScheduleFutureFrames() {
        val pacer = MoonlightFramePacer("latency", 60)
        assertEquals(1000000000L, pacer.presentationTime(1000000000L))
        assertEquals(1001000000L, pacer.presentationTime(1001000000L))
        assertTrue(pacer.shouldDrain(1000000L, 1000000000L))
    }
    @Test fun smoothingNeverSchedulesBeyondTwoIntervals() {
        val pacer = MoonlightFramePacer("smooth", 60)
        repeat(100) {
            val now = 1000000000L + it * 1000000L
            assertTrue(pacer.presentationTime(now) in now..(now + 33333334L))
        }
        assertFalse(pacer.shouldDrain(1000000L, 1001000000L))
        assertTrue(pacer.shouldDrain(1000000L, 1100000000L))
    }
    @Test fun backlogThresholdTracksNativeQueueBound() {
        assertEquals(2, moonlightVideoBacklogThreshold(24))
        assertEquals(5, moonlightVideoBacklogThreshold(60))
        assertEquals(11, moonlightVideoBacklogThreshold(120))
        assertEquals(14, moonlightVideoBacklogThreshold(240))
    }

    @Test fun decoderWaitsScaleWithoutBlockingDirectIngress() {
        assertEquals(500L, moonlightDecoderInputTimeoutUs("latency", 120, true, false))
        assertEquals(3_000L, moonlightDecoderInputTimeoutUs("latency", 120, false, true))
        assertEquals(3_000L, moonlightDecoderInputTimeoutUs("smooth", 120, false, false))
        assertTrue(moonlightDecoderInputTimeoutUs("latency", 120, false, false) <
            moonlightDecoderInputTimeoutUs("latency", 30, false, false))
        assertTrue(moonlightDecoderInputTimeoutUs("latency", 240, false, false) >= 750L)
    }
    @Test fun resetDiscardsPreviousPresentationSchedule() {
        val pacer = MoonlightFramePacer("smooth", 60)
        pacer.presentationTime(1_000_000_000L)
        assertTrue(pacer.presentationTime(1_001_000_000L) > 1_001_000_000L)
        pacer.reset()
        assertEquals(1_002_000_000L, pacer.presentationTime(1_002_000_000L))
    }
    @Test fun p95IsBoundedAndIgnoresInvalidSamples() {
        val h = MoonlightLatencyHistogram()
        assertNull(h.p95Ms())
        h.recordUs(-1)
        repeat(95) { h.recordUs(1000) }
        repeat(5) { h.recordUs(16000) }
        assertEquals(1, h.p95Ms())
    }

    @Test fun sampleKeepsRawBucketsAndPercentileTogetherAcrossUpdates() {
        val h = MoonlightLatencyHistogram()
        val empty = h.sample()
        assertNull(empty.p95Ms)
        assertEquals(0L, empty.buckets.sum())
        repeat(19) { h.recordUs(1000) }
        h.recordUs(16000)
        val first = h.sample()
        assertEquals(1, first.p95Ms)
        assertEquals(20L, first.buckets.sum())
        repeat(100) { h.recordUs(16000) }
        val next = h.sample()
        assertEquals(16, next.p95Ms)
        assertEquals(120L, next.buckets.sum())
        assertEquals(19L, first.buckets[0])
        assertEquals(1, first.p95Ms)
        assertEquals(20L, first.buckets.sum())
    }

    @Test fun sampledPercentileMatchesCapturedBucketsWhileRecording() {
        val h = MoonlightLatencyHistogram()
        val limits = intArrayOf(1, 2, 4, 8, 12, 16, 25, 33, 50, 75, 100, 250, 500, 1000, 2000, 5000, 10000)
        val writer = Thread {
            repeat(50_000) { h.recordUs(limits[it % limits.size] * 1000L) }
        }
        writer.start()
        try {
            repeat(1_000) {
                val sample = h.sample()
                val total = sample.buckets.sum()
                val threshold = total - total / 20
                var count = 0L
                val expected = if (total == 0L) null else limits[sample.buckets.indexOfFirst {
                    count += it
                    count >= threshold
                }]
                assertEquals(expected, sample.p95Ms)
            }
        } finally {
            writer.join()
        }
        assertEquals(50_000L, h.sample().buckets.sum())
    }
}
