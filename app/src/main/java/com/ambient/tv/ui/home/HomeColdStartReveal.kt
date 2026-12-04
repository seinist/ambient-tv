package com.ambient.tv.ui.home

/**
 * First reveal of Home after a cold start. Every source restores its own saved shelves and used
 * to publish as soon as it was ready, so the fastest one (usually Live TV) was shown alone and
 * the others then jumped in around it (and the start focus with them). The first paint now waits
 * for the locally saved shelves: the media-server cache when a media server is configured, then
 * a short quiet period without further publications from the other sources. Reading that cache
 * is local work only (never network, a server check or a wake-up), but on a cold start it can
 * take a few seconds, so it gets a generous safety cap ([MEDIA_CAP_MS]) instead of the short one
 * ([CAP_MS]) that applies when no media server is configured. The ambient start scene is shown
 * meanwhile. Later network results update their shelves in place.
 */
internal class HomeColdStartReveal {
    var active = false
        private set
    private var waitsForMediaCache = false
    private var mediaCacheRestored = false
    private var elapsedMs = 0L
    private var lastPublicationMs = -1L
    private var mediaRestoredMs = -1L

    /** Why the held rows were shown; for the diagnostic log. */
    var reason: String = ""
        private set

    fun begin(mediaConfigured: Boolean) {
        active = true
        waitsForMediaCache = mediaConfigured
        mediaCacheRestored = false
        elapsedMs = 0L
        lastPublicationMs = -1L
        mediaRestoredMs = -1L
        reason = ""
    }

    /** A source has handed over rows while the reveal is held. */
    fun published() {
        if (active) lastPublicationMs = elapsedMs
    }

    /** The media cache was read (rows or none); only then is its absence known. */
    fun mediaCacheRestored() {
        if (!mediaCacheRestored && active) mediaRestoredMs = elapsedMs
        mediaCacheRestored = true
    }

    val elapsed: Long get() = elapsedMs

    /** Advances the clock; true once the held rows should be shown. */
    fun advance(stepMs: Long): Boolean {
        if (!active) return false
        elapsedMs += stepMs
        return ready()
    }

    private fun ready(): Boolean {
        if (waitsForMediaCache && !mediaCacheRestored) {
            if (elapsedMs < MEDIA_CAP_MS) return false
            reason = "media cache not read within cap"
            return true
        }
        // The quiet period runs from the last publication, or from reading an empty media cache.
        val lastEvent = maxOf(lastPublicationMs, mediaRestoredMs)
        if (lastEvent >= 0L && elapsedMs - lastEvent >= QUIET_MS) {
            reason = "saved shelves together"
            return true
        }
        // Nothing was published yet (or a source is still adding): bounded by the cap after the
        // media cache, so a source that never answers cannot hold Home.
        if (elapsedMs >= (if (waitsForMediaCache) MEDIA_CAP_MS else CAP_MS)) {
            reason = "cap"
            return true
        }
        return false
    }

    fun end() {
        active = false
    }

    companion object {
        const val STEP_MS = 25L
        const val QUIET_MS = 250L
        const val CAP_MS = 1_500L
        const val MEDIA_CAP_MS = 8_000L
    }
}
