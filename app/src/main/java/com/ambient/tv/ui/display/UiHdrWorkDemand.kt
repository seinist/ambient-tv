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
internal suspend fun observeUiHdrWorkDemand(
    snapshots: Flow<BackgroundPlaybackSession.Snapshot>,
    presentationOwners: Flow<Any?>,
    force: Boolean,
    onIdle: () -> Unit,
    onSample: () -> Boolean,
) {
    suspend fun sample() {
        while (onSample()) delay(500)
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
