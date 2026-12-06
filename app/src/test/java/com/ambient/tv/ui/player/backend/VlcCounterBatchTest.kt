package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcCounterBatchTest {
    class Stats {
        var videoReads = 0
        var pictureReads = 0
        var overlayReads = 0
        fun getDecodedVideo(): Int { videoReads++; return 7 }
        fun getDisplayedPictures(): Int { videoReads++; return 6 }
        fun getDecodedAudio(): Int { pictureReads++; return 5 }
        fun getPlayedAbuffers(): Int { pictureReads++; return 4 }
        fun getReadBytes(): Long { overlayReads++; return 9L }
        fun getDemuxReadBytes(): Long { overlayReads++; return 8L }
        fun getDemuxCorrupted(): Int { overlayReads++; return 3 }
        fun getDemuxDiscontinuity(): Int { overlayReads++; return 2 }
        fun getLostPictures(): Int { overlayReads++; return 1 }
        fun getLostAbuffers(): Int { overlayReads++; return 0 }
    }

    @Test fun sharedSnapshotReadsUnionOnceWithoutRetainingNativeObject() {
        val stats = Stats()
        val owner = Any()
        val batch = VlcCounterBatch(VlcCounterDemand.OVERLAY)
        var reads = 0
        val load: (VlcCounterDemand) -> VlcCounterSnapshot = { reads++; VlcCounterSnapshot.capture(stats, it) }
        val first = batch.read(VlcCounterDemand.VIDEO, { VlcCounterEpoch(owner, 0, 0) }, { 10 }, load)
        val second = batch.read(VlcCounterDemand.PICTURE, { VlcCounterEpoch(owner, 0, 0) }, { 11 }, load)
        val third = batch.read(VlcCounterDemand.OVERLAY, { VlcCounterEpoch(owner, 0, 0) }, { 12 }, load)
        assertSame(first, second)
        assertSame(first, third)
        assertEquals(1, reads)
        assertEquals(2, stats.videoReads)
        assertEquals(2, stats.pictureReads)
        assertEquals(6, stats.overlayReads)
        val observed = requireNotNull(third)
        assertEquals(9L, observed.readBytes)
        assertEquals(6, observed.displayedPictures)
    }

    @Test fun hiddenOverlayDoesNotReadUnrequestedFields() {
        val stats = Stats()
        val counters = VlcCounterSnapshot.capture(stats, VlcCounterDemand.VIDEO)
        assertEquals(2, stats.videoReads)
        assertEquals(0, stats.pictureReads)
        assertEquals(0, stats.overlayReads)
        assertNull(counters.readBytes)
        VlcCounterSnapshot.capture(stats, VlcCounterDemand.PICTURE)
        assertEquals(2, stats.pictureReads)
        assertEquals(0, stats.overlayReads)
    }

    @Test fun dropDemandReadsLossWithoutNetworkOrAudioOutputTelemetry() {
        val stats = Stats()
        val counters = VlcCounterSnapshot.capture(stats, VlcCounterDemand.DROPS)
        assertEquals(2, stats.videoReads)
        assertEquals(2, stats.pictureReads)
        assertEquals(1, stats.overlayReads)
        assertEquals(1, counters.lostPictures)
        assertNull(counters.readBytes)
        assertNull(counters.lostAudioBuffers)
        assertEquals(6L, counters.renderedFramesForUi())
        assertEquals(7L, VlcCounterSnapshot(7, 0).renderedFramesForUi())
        assertEquals(0L, VlcCounterSnapshot(0, null).renderedFramesForUi())
        assertNull(VlcCounterSnapshot(null, null).renderedFramesForUi())
    }

    @Test fun ownerGenerationGeometryAndAgeRequireFreshRead() {
        val batch = VlcCounterBatch(VlcCounterDemand.PICTURE)
        var owner = Any()
        var playback = 0
        var geometry = 0L
        var now = 0L
        var reads = 0
        fun read() = batch.read(VlcCounterDemand.VIDEO, { VlcCounterEpoch(owner, playback, geometry) }, { now }) {
            VlcCounterSnapshot(++reads, 1)
        }!!.decodedVideo
        assertEquals(1, read())
        assertEquals(1, read())
        playback++
        assertEquals(2, read())
        geometry++
        assertEquals(3, read())
        owner = Any()
        assertEquals(4, read())
        now += VlcCounterBatch.MAX_REUSE_MS + 1
        assertEquals(5, read())
        now = -1
        assertEquals(6, read())
    }

    @Test fun partialOverlayReadCannotMaskMissingWatchdogEvidence() {
        val batch = VlcCounterBatch(VlcCounterDemand.OVERLAY)
        val owner = Any()
        var reads = 0
        fun read(demand: VlcCounterDemand) = batch.read(demand, { VlcCounterEpoch(owner, 0, 0) }, { 0 }) {
            if (++reads == 1) VlcCounterSnapshot(null, null, readBytes = 10L)
            else VlcCounterSnapshot(2, 1, readBytes = 20L)
        }
        assertNull(read(VlcCounterDemand.VIDEO)!!.decodedVideo)
        assertEquals(2, read(VlcCounterDemand.PICTURE)!!.decodedVideo)
        assertEquals(20L, read(VlcCounterDemand.OVERLAY)!!.readBytes)
        assertEquals(2, reads)
    }

    @Test fun independentReadRejectsGenerationChangeAndNativeRetirement() {
        var owner = Any()
        var playback = 0
        var geometry = 0L
        var allowed = true
        var reads = 0
        fun epoch() = if (allowed) VlcCounterEpoch(owner, playback, geometry) else null
        fun sample(change: () -> Unit = {}) = readVlcCounterInEpoch(::epoch) {
            reads++
            change()
            7
        }
        assertEquals(7, sample())
        assertNull(sample { owner = Any() })
        assertNull(sample { playback++ })
        assertNull(sample { geometry++ })
        assertNull(sample { allowed = false })
        assertEquals(5, reads)
        assertNull(sample())
        assertEquals(5, reads)
        allowed = true
        assertNull(readVlcCounterInEpoch<Int>(::epoch) { null })
        assertEquals(7, sample())
        assertEquals(6, reads)
    }

    @Test fun inFlightChangeRetirementAndUnavailableSamplesDoNotBecomeEvidence() {
        val batch = VlcCounterBatch(VlcCounterDemand.VIDEO)
        val owner = Any()
        var generation = 0
        var allowed = true
        var reads = 0
        fun epoch() = if (allowed) VlcCounterEpoch(owner, generation, 0) else null
        assertNull(batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) {
            generation++
            VlcCounterSnapshot(1, 1)
        })
        assertNull(batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) { null })
        assertEquals(VlcCounterSnapshot(null, null), batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) {
            VlcCounterSnapshot(null, null)
        })
        assertEquals(2, batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) {
            reads++
            VlcCounterSnapshot(2, 1)
        }!!.decodedVideo)
        allowed = false
        assertNull(batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) {
            reads++
            VlcCounterSnapshot(3, 1)
        })
        assertEquals(1, reads)
        allowed = true
        assertEquals(3, batch.read(VlcCounterDemand.VIDEO, ::epoch, { 0 }) {
            reads++
            VlcCounterSnapshot(3, 1)
        }!!.decodedVideo)
        assertEquals(2, reads)
    }
}
