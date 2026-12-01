package com.ambient.tv.ui.games

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Display ownership changes only at session entry/exit or source replacement, not progress ticks. */
internal fun Flow<BackgroundPlaybackSession.Snapshot>.gameDisplayOwnershipChanges(): Flow<Boolean> =
    map { it.active || it.replacingSource }.distinctUntilChanged()

@Composable
internal fun rememberGameDisplayOwnership(
    snapshots: StateFlow<BackgroundPlaybackSession.Snapshot>,
): State<Boolean> {
    val ownership = remember(snapshots) { snapshots.gameDisplayOwnershipChanges() }
    return ownership.collectAsState(initial = snapshots.value.let { it.active || it.replacingSource })
}

/** Media ownership generation for game audio focus: changes on a takeover, not on progress ticks. */
@Composable
internal fun rememberGameMediaOwnerGeneration(
    snapshots: StateFlow<BackgroundPlaybackSession.Snapshot>,
): State<Long> {
    val generations = remember(snapshots) { snapshots.map { it.generation }.distinctUntilChanged() }
    return generations.collectAsState(initial = snapshots.value.generation)
}

@Composable
internal fun rememberGameRewindAvailable(history: State<GameRewindHistory>): State<Boolean> =
    remember(history) { derivedStateOf(structuralEqualityPolicy()) { history.value.available } }

@Composable
internal fun rememberGameRewindSeconds(history: State<GameRewindHistory>): State<Float> =
    remember(history) { derivedStateOf(structuralEqualityPolicy()) { history.value.seconds } }

/** Read exact frame counts only while chrome can show the rewind endpoints. */
internal fun gameRewindFramesForChrome(history: State<GameRewindHistory>, visible: Boolean): Long =
    if (visible) history.value.historyFrames else 0L
