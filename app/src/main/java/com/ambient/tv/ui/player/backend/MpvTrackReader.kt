package com.ambient.tv.ui.player.backend

internal val MPV_TRACK_SELECTION_PROPERTIES = arrayOf(
    "vid", "aid", "sid", "secondary-sid",
    "current-tracks/video/id", "current-tracks/audio/id", "current-tracks/sub/id",
)

/** Owner-thread scratch. Selection and track fields are always read live. */
internal class MpvTrackReader(
    private val nativeSelection: (Array<String?>) -> Boolean,
    private val nativeEntry: (Int, Array<String?>, DoubleArray) -> Boolean,
    private val readText: (String) -> String?,
    private val readDouble: (String, Double) -> Double,
) {
    private var selectionAvailable = true
    private var entryAvailable = true
    private val text = arrayOfNulls<String>(6)
    private val numbers = DoubleArray(2)

    fun readSelection(out: Array<String?>) {
        require(out.size == MPV_TRACK_SELECTION_PROPERTIES.size)
        if (selectionAvailable) {
            try {
                if (nativeSelection(out)) return
            } catch (_: UnsatisfiedLinkError) { selectionAvailable = false }
        }
        for (i in out.indices) out[i] = readText(MPV_TRACK_SELECTION_PROPERTIES[i])
    }

    fun readEntry(index: Int): MpvTrack? {
        if (entryAvailable) {
            try {
                if (nativeEntry(index, text, numbers)) return makeTrack()
            } catch (_: UnsatisfiedLinkError) { entryAvailable = false }
        }
        val prefix = "track-list/$index/"
        text[0] = readText(prefix + "type") ?: return null
        numbers[0] = readDouble(prefix + "id", -1.0)
        if (numbers[0].toInt() < 0) return null
        text[1] = readText(prefix + "title")
        numbers[1] = readDouble(prefix + "demux-channel-count", 0.0)
        text[2] = readText(prefix + "codec")
        text[3] = readText(prefix + "lang")
        text[4] = readText(prefix + "selected")
        text[5] = readText(prefix + "forced")
        return makeTrack()
    }

    private fun makeTrack(): MpvTrack? {
        val type = text[0] ?: return null
        val id = numbers[0].toInt()
        if (id < 0) return null
        val title = text[1]
        return MpvTrack(id = id, type = type, title = title, language = text[3],
            selected = text[4] == "yes", forced = text[5] == "yes" || title?.contains("forced", ignoreCase = true) == true,
            channels = numbers[1].toInt(), codec = text[2])
    }
}
