package com.ambient.tv.ui.player

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Tool actions require the exact current metadata, but never the moving position. */
internal fun Flow<BackgroundPlaybackSession.Snapshot>.playbackToolMetadata(): Flow<PlaybackMetadata?> =
    map { it.metadata }.distinctUntilChanged()

/** Subtitle-search ownership is tied to session generation, not status or metadata edits. */
internal fun Flow<BackgroundPlaybackSession.Snapshot>.playbackUiGenerations(): Flow<Long> =
    map { it.generation }.distinctUntilChanged()

/** Playback tool callbacks must follow renderer ownership even when metadata is identical. */
internal data class PlaybackToolOwner(
    val generation: Long,
    val active: Boolean,
    val replacingSource: Boolean,
    val metadata: PlaybackMetadata?,
) {
    val canAct: Boolean get() = active && !replacingSource
}

internal fun BackgroundPlaybackSession.Snapshot.playbackToolOwner() =
    PlaybackToolOwner(generation, active, replacingSource, metadata)

internal fun Flow<BackgroundPlaybackSession.Snapshot>.playbackToolOwners(): Flow<PlaybackToolOwner> =
    map { it.playbackToolOwner() }.distinctUntilChanged()
