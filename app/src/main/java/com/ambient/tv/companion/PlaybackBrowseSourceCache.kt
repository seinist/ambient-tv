package com.ambient.tv.companion

import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.EmbyServerProfile

internal const val BROWSE_LIBRARY = 1
internal const val BROWSE_FILES = 2
internal const val BROWSE_DLNA = 4
internal const val BROWSE_LIVE = 8

internal fun playbackBrowseDemand(indicators: List<PlaybackIndicator>): Int {
    var demand = 0
    for (indicator in indicators) {
        demand = demand or when (indicator.media.kind) {
            "library" -> BROWSE_LIBRARY
            "file" -> BROWSE_FILES
            "dlna" -> BROWSE_DLNA
            "live:channel", "live:recording" -> BROWSE_LIVE
            else -> 0
        }
    }
    return demand
}

/** Single-entry read-through memo. A caller reads the current key before each lookup. */
internal class BrowseSourceMemo<K> {
    private var key: K? = null
    private var value: Map<String, String>? = null

    fun resolve(current: K, retain: (K) -> K = { it }, build: (K) -> Map<String, String>): Map<String, String> {
        val previous = value
        if (previous != null && key == current) return previous
        val snapshot = retain(current)
        val next = build(snapshot)
        key = snapshot
        value = next
        return next
    }

    fun clear() {
        key = null
        value = null
    }
}

internal data class LibraryBrowseInputs(
    val plex: ServerProfile?,
    val jellyfin: JellyfinServerProfile?,
    val emby: EmbyServerProfile?,
)

internal data class TvhBrowseInput(val historyScope: String, val host: String, val port: Int)

internal data class LiveBrowseInputs(
    val plex: List<ServerProfile>,
    val jellyfin: List<JellyfinServerProfile>,
    val emby: List<EmbyServerProfile>,
    val tvh: TvhBrowseInput?,
) {
    fun retained() = copy(plex = plex.toList(), jellyfin = jellyfin.toList(), emby = emby.toList())
}

/** Owned by one presentation composition, never used to authorize remote commands. */
internal class PlaybackBrowseSourceCache {
    val library = BrowseSourceMemo<LibraryBrowseInputs>()
    val files = BrowseSourceMemo<List<com.ambient.tv.data.files.FileSource>>()
    val dlna = BrowseSourceMemo<List<com.ambient.tv.data.dlna.DlnaServer>>()
    val live = BrowseSourceMemo<LiveBrowseInputs>()
    private var last = PlaybackBrowseSources()

    fun publish(
        library: Map<String, String>, files: Map<String, String>,
        dlna: Map<String, String>, live: Map<String, String>,
    ): PlaybackBrowseSources {
        val previous = last
        if (previous.library === library && previous.files === files &&
            previous.dlna === dlna && previous.live === live) return previous
        return PlaybackBrowseSources(library, files, dlna, live).also { last = it }
    }

    fun retainDemand(demand: Int) {
        if (demand and BROWSE_LIBRARY == 0) library.clear()
        if (demand and BROWSE_FILES == 0) files.clear()
        if (demand and BROWSE_DLNA == 0) dlna.clear()
        if (demand and BROWSE_LIVE == 0) live.clear()
    }
}
