package com.ambient.tv.ui.player.backend

/** Immutable publication of one MPV track-list read, with reusable per-type views. */
internal class MpvTrackSnapshot(private val all: List<MpvTrack>) {
    private val video = byType("video")
    private val audio = byType("audio")
    private val subtitles = byType("sub")

    private fun byType(type: String): List<MpvTrack> = buildList {
        for (track in all) if (track.type == type) add(track)
    }

    fun tracks(type: String): List<MpvTrack> = when (type) {
        "video" -> video
        "audio" -> audio
        "sub" -> subtitles
        else -> byType(type)
    }
}

/** Owned by the engine's existing synchronized track-read/invalidation methods. */
internal class MpvTrackSnapshotCache(private val selectionProperties: Array<String>) {
    private val cachedSelection = arrayOfNulls<String>(selectionProperties.size)
    private val currentSelection = arrayOfNulls<String>(selectionProperties.size)
    private var cachedCount = -1
    private var snapshot: MpvTrackSnapshot? = null

    inline fun refresh(count: Int, read: (String) -> String?, load: () -> List<MpvTrack>): MpvTrackSnapshot =
        refreshBatch(count, { out -> for (i in out.indices) out[i] = read(selectionProperties[i]) }, load)

    inline fun refreshBatch(count: Int, read: (Array<String?>) -> Unit, load: () -> List<MpvTrack>): MpvTrackSnapshot {
        val previous = snapshot
        var unchanged = previous != null && count == cachedCount
        // Read every property, including when another property already changed. No stale key
        // or delimiter/string-null collision; selection checks remain live on every access.
        read(currentSelection)
        for (i in selectionProperties.indices) {
            if (currentSelection[i] != cachedSelection[i]) unchanged = false
        }
        if (unchanged && previous != null) return previous
        val next = MpvTrackSnapshot(load())
        // Publish only after a successful complete load. Old views remain valid for callers.
        currentSelection.copyInto(cachedSelection)
        cachedCount = count
        snapshot = next
        return next
    }

    fun invalidate() {
        snapshot = null
        cachedCount = -1
        cachedSelection.fill(null)
        currentSelection.fill(null)
    }
}
