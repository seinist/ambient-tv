package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.BackgroundPlaybackSession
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
}

internal fun BackgroundPlaybackSession.Snapshot.diagnosticsScope() = PlaybackDiagnosticsScope(
    generation, active, replacingSource, metadata?.hasVideo == true,
)

internal fun Flow<BackgroundPlaybackSession.Snapshot>.diagnosticsScopes(): Flow<PlaybackDiagnosticsScope> =
    map { it.diagnosticsScope() }.distinctUntilChanged()
