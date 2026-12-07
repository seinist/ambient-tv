package com.ambient.tv.ui.player.backend

/** Ordered demands: each broader sample includes the narrower fields. */
internal enum class VlcCounterDemand { VIDEO, PICTURE, DROPS, OVERLAY }

/** Only primitive copies leave the retained media/statistics read. */
internal data class VlcCounterSnapshot(
    val decodedVideo: Int?,
    val displayedPictures: Int?,
    val decodedAudio: Int? = null,
    val playedAudioBuffers: Int? = null,
    val readBytes: Long? = null,
    val demuxReadBytes: Long? = null,
    val demuxCorrupted: Int? = null,
    val demuxDiscontinuity: Int? = null,
    val lostPictures: Int? = null,
    val lostAudioBuffers: Int? = null,
) {
    fun hasAnyValue(): Boolean = decodedVideo != null || displayedPictures != null ||
        decodedAudio != null || playedAudioBuffers != null || readBytes != null || demuxReadBytes != null ||
        demuxCorrupted != null || demuxDiscontinuity != null || lostPictures != null || lostAudioBuffers != null

    /** A broader read with only unrelated fields must not mask a narrower failed read. */
    fun usableFor(demand: VlcCounterDemand): Boolean = when (demand) {
        VlcCounterDemand.VIDEO -> decodedVideo != null && decodedVideo >= 0 &&
            displayedPictures != null && displayedPictures >= 0
        VlcCounterDemand.PICTURE -> decodedVideo != null || displayedPictures != null ||
            decodedAudio != null || playedAudioBuffers != null
        VlcCounterDemand.DROPS -> lostPictures != null && (displayedPictures != null || decodedVideo != null)
        VlcCounterDemand.OVERLAY -> hasAnyValue()
    }

    /** Direct-render VLC can keep displayedPictures at zero; preserve the decoded fallback. */
    fun renderedFramesForUi(): Long? =
        (displayedPictures?.takeIf { it > 0 } ?: decodedVideo)?.toLong()

    companion object {
        fun capture(stats: Any, demand: VlcCounterDemand): VlcCounterSnapshot {
            fun int(name: String) = VlcMediaCounterReader.int(stats, name)
            fun long(name: String) = (ReflectiveMembers.value(stats, name) as? Number)?.toLong()
            val picture = demand >= VlcCounterDemand.PICTURE
            val overlay = demand == VlcCounterDemand.OVERLAY
            return VlcCounterSnapshot(
                decodedVideo = int("decodedVideo"),
                displayedPictures = int("displayedPictures"),
                decodedAudio = if (picture) int("decodedAudio") else null,
                playedAudioBuffers = if (picture) int("playedAbuffers") else null,
                readBytes = if (overlay) long("readBytes") else null,
                demuxReadBytes = if (overlay) long("demuxReadBytes") else null,
                demuxCorrupted = if (overlay) int("demuxCorrupted") else null,
                demuxDiscontinuity = if (overlay) int("demuxDiscontinuity") else null,
                lostPictures = if (demand >= VlcCounterDemand.DROPS) int("lostPictures") else null,
                lostAudioBuffers = if (overlay) int("lostAbuffers") else null,
            )
        }
    }
}

internal class VlcCounterEpoch(private val owner: Any, private val playback: Int, private val geometry: Long) {
    fun matches(other: VlcCounterEpoch?): Boolean =
        other != null && owner === other.owner && playback == other.playback && geometry == other.geometry
}

/** A fresh native diagnostic read must still belong to the same player and generation. */
internal inline fun <T> readVlcCounterInEpoch(epoch: () -> VlcCounterEpoch?, load: () -> T?): T? {
    val before = epoch() ?: return null
    val result = load()
    return result?.takeIf { before.matches(epoch()) }
}

/** One synchronous sampling turn; no global or cross-poll cache. Missing reads are retried.
 * The age guard also avoids sharing across an unexpectedly slow intervening native call. */
internal class VlcCounterBatch(private val planned: VlcCounterDemand) {
    private var cachedEpoch: VlcCounterEpoch? = null
    private var cachedDemand = VlcCounterDemand.VIDEO
    private var cached: VlcCounterSnapshot? = null
    private var sampledAt = 0L

    fun read(
        demand: VlcCounterDemand,
        epoch: () -> VlcCounterEpoch?,
        now: () -> Long,
        load: (VlcCounterDemand) -> VlcCounterSnapshot?,
    ): VlcCounterSnapshot? {
        val before = epoch()
        if (before == null) {
            cached = null
            return null
        }
        val age = now() - sampledAt
        val previous = cached
        if (previous != null && before.matches(cachedEpoch) && cachedDemand >= demand &&
            previous.usableFor(demand) && age in 0L..MAX_REUSE_MS) {
            if (before.matches(epoch())) return previous
            cached = null
            return null
        }
        val fields = maxOf(planned, demand)
        val result = load(fields)
        // In-flight retirement/seek/surface changes cannot publish old counter evidence.
        if (!before.matches(epoch())) {
            cached = null
            return null
        }
        cachedEpoch = before
        cachedDemand = fields
        cached = result?.takeIf { it.hasAnyValue() }
        sampledAt = now()
        return result
    }

    companion object {
        const val MAX_REUSE_MS = 100L
    }
}
