package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcMediaCounterReaderTest {
    class Counters {
        var decodedReads = 0
        var displayedReads = 0
        var unrelatedReads = 0
        fun getDecodedVideo(): Int { decodedReads++; return 12 }
        fun getDisplayedPictures(): Int { displayedReads++; return 10 }
        fun getLostPictures(): Long { unrelatedReads++; return 2L }
    }
    class Media(@JvmField var stats: Counters?) {
        var queries = 0
        var releases = 0
        fun getStats(): Counters? { queries++; return stats }
        fun release() { releases++ }
    }
    class Player(@JvmField var media: Media?) {
        var retains = 0
        var trackQueries = 0
        fun getMedia(): Media? { retains++; return media }
        fun getSelectedTrack(): Any? { trackQueries++; return null }
    }
    class Track(@JvmField val frameRateNum: Long, @JvmField val frameRateDen: Long)

    @Test fun targetedReadOnlyReadsRequestedFieldsAndReleasesMedia() {
        val stats = Counters()
        val media = Media(stats)
        val player = Player(media)
        assertEquals(12 to 10, VlcMediaCounterReader.read(player) {
            VlcMediaCounterReader.int(it, "decodedVideo") to VlcMediaCounterReader.int(it, "displayedPictures")
        })
        assertEquals(1, player.retains)
        assertEquals(1, media.queries)
        assertEquals(1, media.releases)
        assertEquals(1, stats.decodedReads)
        assertEquals(1, stats.displayedReads)
        assertEquals(0, stats.unrelatedReads)
        assertEquals(0, player.trackQueries)
        assertEquals(2, VlcMediaCounterReader.read(player) { VlcMediaCounterReader.int(it, "lostPictures") })
        assertEquals(1, stats.unrelatedReads)
        assertEquals(2, media.releases)
    }

    @Test fun missingStatsAndReaderFailureStillReleaseExactlyOnce() {
        val media = Media(null)
        val player = Player(media)
        assertNull(VlcMediaCounterReader.read<Int>(player) { error("No stats available") })
        assertEquals(1, media.releases)
        media.stats = Counters()
        val failure = IllegalStateException("read failed")
        assertSame(failure, runCatching { VlcMediaCounterReader.read<Int>(player) { throw failure } }.exceptionOrNull())
        assertEquals(2, media.releases)
        assertNull(VlcMediaCounterReader.read(player) { VlcMediaCounterReader.int(it, "missing") })
        assertEquals(3, media.releases)
        player.media = null
        assertNull(VlcMediaCounterReader.read<Int>(player) { error("No media available") })
        assertEquals(3, media.releases)
    }

    @Test fun fpsPreservesFractionalRatesAndRejectsMissingOrInvalidValues() {
        assertEquals(24000.0 / 1001.0, VlcMediaCounterReader.videoFps(Track(24000, 1001))!!, 0.0)
        assertNull(VlcMediaCounterReader.videoFps(Track(0, 1001)))
        assertNull(VlcMediaCounterReader.videoFps(Track(24000, 0)))
        assertNull(VlcMediaCounterReader.videoFps(null))
        assertNull(VlcMediaCounterReader.videoFps(Any()))
    }
}
