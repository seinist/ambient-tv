package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.PlaybackHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The UI cards need session identity and video availability, not transport position.
 * Keep generation changes even if the new renderer has identical display metadata. */
internal data class PlaybackDiagnosticsScope(
    val generation: Long,
    val active: Boolean,
    val replacingSource: Boolean,
    val hasVideo: Boolean,
) {
    val canSample: Boolean get() = active && !replacingSource

    /** Recheck immediately before a read and before publishing a potentially suspended read. */
    fun ownsRenderer(current: PlaybackDiagnosticsScope, expectedHandle: Any?, currentHandle: Any?): Boolean =
        canSample && this == current && expectedHandle != null && expectedHandle === currentHandle
}

internal fun BackgroundPlaybackSession.Snapshot.diagnosticsScope() = PlaybackDiagnosticsScope(
    generation, active, replacingSource, metadata?.hasVideo == true,
)

internal fun Flow<BackgroundPlaybackSession.Snapshot>.diagnosticsScopes(): Flow<PlaybackDiagnosticsScope> =
    map { it.diagnosticsScope() }.distinctUntilChanged()

/** The consumer uses the session identity it captured, not whatever renderer is now active. */
internal fun PlaybackDiagnosticsScope.isCurrentRenderer(handle: PlaybackHandle?): Boolean =
    ownsRenderer(BackgroundPlaybackSession.snapshot.value.diagnosticsScope(), handle, BackgroundPlaybackSession.activeHandle())

/** A single optional read may combine several native fields. Do not publish a
 * mixture of fields from a renderer that retired or reopened during that read. */
internal inline fun <T> readOwnedPlaybackSample(
    current: () -> Boolean,
    rendererGeneration: () -> Int,
    read: () -> T,
): T? {
    if (!current()) return null
    val generation = rendererGeneration()
    if (!current()) return null
    val sample = read()
    return sample.takeIf { current() && generation == rendererGeneration() && current() }
}
