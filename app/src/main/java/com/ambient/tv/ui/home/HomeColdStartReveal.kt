package com.ambient.tv.ui.home

/**
 * First reveal of Home after a cold start. Every source restores its own saved shelves and used
 * to publish as soon as it was ready, so the fastest one (usually Live TV) was shown alone and
 * the others then jumped in around it. The first paint now waits for the locally saved shelves:
 * the media-server cache when a media server is configured, and a short quiet period without
 * further publications from the other sources. It never waits for the network, a server check
 * or a wake-up, and [CAP_MS] bounds it. Later network results update their shelves in place.
 */
internal class HomeColdStartReveal {
    var active = false
        private set
    private var waitsForMediaCache = false
    private var mediaCacheRestored = false
    private var elapsedMs = 0L
    private var lastPublicationMs = -1L

    fun begin(mediaConfigured: Boolean) {
        active = true
        waitsForMediaCache = mediaConfigured
        mediaCacheRestored = false
        elapsedMs = 0L
        lastPublicationMs = -1L
    }

    /** A source has handed over rows while the reveal is held. */
    fun published() {
        if (active) lastPublicationMs = elapsedMs
    }

    /** The media cache was read (rows or none); only then is its absence known. */
    fun mediaCacheRestored() {
        mediaCacheRestored = true
    }

    /** Advances the clock; true once the held rows should be shown. */
    fun advance(stepMs: Long): Boolean {
        if (!active) return false
        elapsedMs += stepMs
        return ready()
    }

    private fun ready(): Boolean {
        if (elapsedMs >= CAP_MS) return true
        if (waitsForMediaCache && !mediaCacheRestored) return false
        // Nothing was published yet: keep the loading rows until a source has something.
        return lastPublicationMs >= 0L && elapsedMs - lastPublicationMs >= QUIET_MS
    }

    fun end() {
        active = false
    }

    companion object {
        const val STEP_MS = 25L
        const val QUIET_MS = 250L
        const val CAP_MS = 1_500L
    }
}
