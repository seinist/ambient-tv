package com.ambient.tv.ui.display

import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.HdrDiagnosticDemand
import com.ambient.tv.ui.player.hdrDiagnosticDemand
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.takeWhile

private sealed interface UiHdrDemand {
    data class Video(val owner: HdrDiagnosticDemand) : UiHdrDemand
    data class Presentation(val owner: Any) : UiHdrDemand
}

/**
 * Auto mode has no ticker while idle. Renderer status and display negotiation
 * still need a bounded fallback while a video/ambient owner is active.
 * Ambient/native presentation owners mask hidden video changes. Force does not subscribe to media.
 * Cancellation belongs to the caller's resumed lifecycle.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal suspend fun observeUiHdrWorkDemand(
    snapshots: Flow<BackgroundPlaybackSession.Snapshot>,
    presentationOwners: Flow<Any?>,
    force: Boolean,
    onIdle: () -> Unit,
    onSample: () -> Boolean,
    invalidations: Flow<Unit> = emptyFlow(),
) {
    suspend fun sample() {
        if (!onSample()) return
        // Events wake the active owner immediately, but do not restart its
        // settling interval or cancel the periodic vendor/renderer fallback.
        val fallback = flow {
            while (true) {
                delay(500)
                emit(Unit)
            }
        }
        merge(fallback, invalidations).conflate().takeWhile { onSample() }.collect()
    }
    if (force) {
        sample()
        awaitCancellation()
    }
    combine(snapshots.map { it.hdrDiagnosticDemand() }.distinctUntilChanged(), presentationOwners) { video, ambient ->
        if (ambient != null) UiHdrDemand.Presentation(ambient)
        else video?.let { UiHdrDemand.Video(it) }
    }.distinctUntilChanged().collectLatest { demand ->
        if (demand == null) onIdle() else sample()
    }
}
