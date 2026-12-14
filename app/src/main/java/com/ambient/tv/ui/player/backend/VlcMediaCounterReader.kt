package com.ambient.tv.ui.player.backend

/** Read only the counters a consumer needs, without collecting track metadata.
 * getMedia retains a media reference; release it even when stats are unavailable. */
internal object VlcMediaCounterReader {
    inline fun <T> read(player: Any, readStats: (Any) -> T): T? {
        val media = ReflectiveMembers.call(player, "getMedia") ?: return null
        try {
            val stats = ReflectiveMembers.call(media, "getStats") ?: return null
            return readStats(stats)
        } finally {
            ReflectiveMembers.call(media, "release")
        }
    }

    fun int(stats: Any, name: String): Int? = (ReflectiveMembers.value(stats, name) as? Number)?.toInt()

    fun videoFps(track: Any?): Double? {
        if (track == null) return null
        val numerator = (ReflectiveMembers.value(track, "frameRateNum") as? Number)?.toLong()
        val denominator = (ReflectiveMembers.value(track, "frameRateDen") as? Number)?.toLong()
        return if (numerator != null && denominator != null && numerator > 0L && denominator > 0L) {
            numerator.toDouble() / denominator.toDouble()
        } else null
    }
}
