package com.ambient.tv.data.browse

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class BrowsePlaybackMode {
    IDLE, AUDIO_ACTIVE, AUDIO_PAUSED, VIDEO_ACTIVE, VIDEO_PAUSED, REPLACING,
}

internal data class BrowsePlaybackActivity(
    val mode: BrowsePlaybackMode = BrowsePlaybackMode.IDLE,
    val generation: Long = 0L,
    val revision: Long = 0L,
) {
    val busy: Boolean get() = mode != BrowsePlaybackMode.IDLE
}

/**
 * Small admission projection of the service-owned playback session, independent of
 * position/progress snapshots. Preserve a revision across short start/stop transitions.
 * Paused and buffering renderers remain resource owners.
 */
internal class PlaybackBrowseDemand {
    private val mutable = MutableStateFlow(BrowsePlaybackActivity())
    val state = mutable.asStateFlow()

    fun update(generation: Long, active: Boolean, video: Boolean, playing: Boolean,
               wantsToPlay: Boolean, replacing: Boolean) {
        val mode = when {
            replacing -> BrowsePlaybackMode.REPLACING
            !active -> BrowsePlaybackMode.IDLE
            video && (playing || wantsToPlay) -> BrowsePlaybackMode.VIDEO_ACTIVE
            video -> BrowsePlaybackMode.VIDEO_PAUSED
            playing || wantsToPlay -> BrowsePlaybackMode.AUDIO_ACTIVE
            else -> BrowsePlaybackMode.AUDIO_PAUSED
        }
        val old = mutable.value
        if (old.generation != generation || old.mode != mode) {
            mutable.value = BrowsePlaybackActivity(mode, generation, old.revision + 1)
        }
    }
}
