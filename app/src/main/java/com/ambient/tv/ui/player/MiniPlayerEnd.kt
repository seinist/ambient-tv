package com.ambient.tv.ui.player

/**
 * End of a video that plays on in the mini player. The end handling (Next Up, autoplay, stop)
 * belongs to the player page, which is not composed while minimized, so without this the mini
 * player stayed on the last frame of a finished video.
 */
internal object MiniPlayerEnd {
    enum class Action {
        /** Still playing, not a minimized video, or not finished. */
        NONE,
        /** Finished and nothing follows automatically: end the session like the player page does. */
        STOP,
        /** Finished and autoplay has a next title: the player page takes over and starts it. */
        ADVANCE,
    }

    fun action(
        snapshot: BackgroundPlaybackSession.Snapshot,
        sleepAtEndOfItem: Boolean,
        confirmNextUp: (Int) -> Boolean = BackgroundPlaybackSession::shouldConfirmNextUp,
    ): Action {
        val metadata = snapshot.metadata ?: return Action.NONE
        if (!metadata.hasVideo || metadata.isLive || snapshot.replacingSource) return Action.NONE
        if (!snapshot.status.ended || snapshot.status.error != null) return Action.NONE
        val config = metadata.nextUpConfig
        val autoplay = metadata.nextUp != null && config.enabled && config.autoplay && !sleepAtEndOfItem &&
            // "Are you still watching?" is a question on the player page, not an automatic start.
            !confirmNextUp(config.stillWatchingEvery)
        return if (autoplay) Action.ADVANCE else Action.STOP
    }

    /**
     * After an [Action.ADVANCE] the player page started the next title: back to the mini player
     * once that title is the session's own and plays (a new generation, no hand-off pending).
     */
    fun nextStarted(snapshot: BackgroundPlaybackSession.Snapshot, advancedFrom: Long): Boolean =
        snapshot.active && snapshot.generation != advancedFrom && !snapshot.replacingSource &&
            snapshot.metadata != null && snapshot.status.playing && !snapshot.status.ended

    /** How long the page may take to start the next title before it simply stays open. */
    const val ADVANCE_TIMEOUT_MS = 30_000L
}
