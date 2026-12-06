package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3UiVideoCounterCacheTest {
    private fun counters(rendered: Int) = Media3UiVideoCounters(rendered, 3, 4, 2, 1, -21L, 3)

    @Test fun nearbyUiConsumersShareAnImmutableSampleAndOriginalTimestamp() {
        val cache = Media3UiVideoCounterCache()
        val decoder = Any()
        var now = 100L
        var reads = 0
        fun read() = cache.read(decoder, 0, { now }) { counters(++reads) }
        val first = read()
        now += 50L
        assertSame(first, read())
        assertEquals(100L, first.sampledAtMs)
        assertEquals(1, reads)
        now++
        assertEquals(2, read().counters.rendered)
        assertEquals(2, reads)
        assertEquals(1, first.counters.rendered)
    }

    @Test fun generationIdentityAndClockRegressionRequireFreshRead() {
        val cache = Media3UiVideoCounterCache()
        var decoder = Any()
        var generation = 0
        var now = 100L
        var reads = 0
        fun read() = cache.read(decoder, generation, { now }) { counters(++reads) }
        assertEquals(1, read().counters.rendered)
        generation++
        assertEquals(2, read().counters.rendered)
        decoder = Any()
        assertEquals(3, read().counters.rendered)
        now--
        assertEquals(4, read().counters.rendered)
        cache.clear()
        assertEquals(5, read().counters.rendered)
    }

    @Test fun failedRefreshCannotRestoreStaleSampleAndUnknownOffsetStaysUnknown() {
        val cache = Media3UiVideoCounterCache()
        val decoder = Any()
        cache.read(decoder, 0, { 100L }) { counters(1) }
        assertTrue(runCatching {
            cache.read(decoder, 1, { 100L }) { error("capture failed") }
        }.isFailure)
        val next = cache.read(decoder, 0, { 100L }) { counters(2) }
        assertEquals(2, next.counters.rendered)
        assertEquals(-7L, next.counters.averageProcessingOffsetUs)
        assertNull(next.counters.copy(processingOffsetCount = 0).averageProcessingOffsetUs)
    }
}
