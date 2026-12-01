package com.ambient.tv.ui.tvheadend

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import com.ambient.tv.ui.player.backend.MpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcPlaybackSnapshot

/** Preserve all stream/diagnostic fields. Only the unused hidden transport clock is normalized. */
internal fun projectTvhMpvChrome(snapshot: MpvPlaybackSnapshot, keepClock: Boolean): MpvPlaybackSnapshot =
    if (keepClock || snapshot.positionMs == 0L) snapshot else snapshot.copy(positionMs = 0L)

internal fun projectTvhVlcChrome(snapshot: VlcPlaybackSnapshot, keepClock: Boolean): VlcPlaybackSnapshot =
    if (keepClock || snapshot.positionMs == 0L) snapshot else snapshot.copy(positionMs = 0L)

/** The raw state remains available to key actions and the retained OSD, including while fading. */
@Composable
internal fun <T> rememberTvhChromeSnapshot(
    snapshot: State<T>,
    keepClock: Boolean,
    project: (T, Boolean) -> T,
): State<T> {
    // The full snapshot already has structural equality; do not add another observer
    // or projection while the native tracks/diagnostics need its actual clock.
    if (keepClock) return snapshot
    return remember(snapshot, project) {
        derivedStateOf(structuralEqualityPolicy()) { project(snapshot.value, false) }
    }
}
