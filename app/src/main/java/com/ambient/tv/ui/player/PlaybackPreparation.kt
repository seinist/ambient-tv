package com.ambient.tv.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Visible stage of an optional analysis that runs before the actual playback starts. */
enum class PlaybackPreparationPhase { COPY, SCAN, CAPTURE }

/** [fraction] is 0..1, or null while the stage cannot estimate its progress. */
data class PlaybackPreparation(val phase: PlaybackPreparationPhase, val fraction: Float? = null)

/**
 * Snapshot state shared by an analysis worker and the player UI. Workers may report from
 * any thread; values are rounded to whole percent so a hot loop does not recompose per frame.
 */
internal class PlaybackPreparationState {
    var current by mutableStateOf<PlaybackPreparation?>(null)
        private set

    fun report(phase: PlaybackPreparationPhase, fraction: Float? = null) {
        val rounded = fraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)?.let { (it * 100f).toInt() / 100f }
        val next = PlaybackPreparation(phase, rounded)
        if (current != next) current = next
    }

    /** Progress callback for one stage; reports nothing once [clear] has run. */
    fun reporter(phase: PlaybackPreparationPhase): (Float?) -> Unit = { fraction ->
        if (current != null) report(phase, fraction)
    }

    fun clear() { if (current != null) current = null }
}
