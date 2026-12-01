package com.ambient.tv.ui.player.backend

/** Main-thread transport intent. A negative native selection before demux is not
 * evidence of an explicit audio disable. Preserve the newest deferred request
 * independently of surface, subtitle and playback-rate restoration. */
internal class VlcAudioSelectionIntent {
    var deferred: Int? = null
        private set
    private var confirmed: Int? = null

    fun defer(id: Int) { deferred = id }

    fun restorable(pending: Int?, observed: Int?): Int? =
        deferred ?: pending ?: if (confirmed == -1) -1 else observed?.takeIf { it >= 0 } ?: confirmed

    fun remember(pending: Int?, observed: Int?) {
        deferred = restorable(pending, observed)
    }

    fun submitted() { deferred = null }

    fun acknowledge(requested: Int, actual: Int) {
        if (actual >= 0) confirmed = actual
        else if (requested < 0) confirmed = -1
    }
}
