package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackAudioSampleCacheTest {
    @Test fun overlappingDemandSharesFieldsWithoutReadingUnrequestedValues() {
        val cache = PlaybackAudioSampleCache()
        val handle = Any()
        val reads = mutableListOf<Pair<Boolean, Boolean>>()
        fun sample(now: Long, codec: Boolean, bitrate: Boolean, session: Long = 1, generation: Int = 1, owner: Any = handle) =
            cache.read(owner, session, generation, now, codec, bitrate) { c, b ->
                reads += c to b
                PlaybackAudioSample(if (c) "aac" else null, if (b) 128000L else null)
            }
        assertEquals(PlaybackAudioSample(bitrate = 128000L), sample(0, false, true))
        assertEquals(PlaybackAudioSample("aac", 128000L), sample(100, true, true))
        assertEquals(PlaybackAudioSample(bitrate = 128000L), sample(499, false, true))
        assertEquals(listOf(false to true, true to false), reads)
        sample(500, true, true)
        assertEquals(false to true, reads.last())
        sample(501, true, true, generation = 2)
        assertEquals(true to true, reads.last())
        sample(502, false, true, session = 2, generation = 2)
        assertEquals(false to true, reads.last())
        sample(503, true, true, session = 2, generation = 2, owner = Any())
        assertEquals(true to true, reads.last())
        val count = reads.size
        assertEquals(PlaybackAudioSample(), sample(504, false, false))
        assertEquals(count, reads.size)
    }

    @Test fun unavailableAndInvalidRatesDoNotBecomeStaleValuesAcrossEpochs() {
        val cache = PlaybackAudioSampleCache()
        val owner = Any()
        var reads = 0
        fun sample(now: Long, generation: Int, value: Long?) =
            cache.read(owner, 1, generation, now, false, true) { _, _ ->
                reads++
                PlaybackAudioSample(bitrate = value)
            }.bitrate
        assertEquals(192000L, sample(0, 1, 192000L)!!)
        assertNull(sample(1, 2, -1))
        assertNull(sample(499, 2, 192000L))
        assertEquals(2, reads)
        assertEquals(192000L, sample(501, 2, 192000L)!!)
        cache.clear()
        assertNull(sample(502, 2, null))
        assertEquals(4, reads)
    }
}
