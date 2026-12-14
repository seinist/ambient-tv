package com.ambient.tv.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * A cancelled startup wake can change several services at once. Resolve image access away
 * from the UI thread, and only send an image's actual offline/recovery transitions to Compose.
 * Keep at most one pending result without dropping recovery transitions.
 */
internal fun artworkNetworkAccessChanges(changes: Flow<*>, blocked: () -> Boolean): Flow<Boolean> =
    changes.map { blocked() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .buffer(0)

/** Share the latest source-state signal, not health decisions. The original inputs are
 * conflating StateFlows; keep that contract so a suspended tile cannot stall other tiles.
 * Each consumer reads its current account/host state, and its distinct Boolean results
 * still use the rendezvous channel above (no result dropping).
 * Null means no upstream observation; reset it after the last subscriber leaves.
 */
internal fun <T : Any> shareArtworkNetworkChanges(changes: Flow<T>, scope: CoroutineScope): StateFlow<T?> =
    changes.stateIn(scope, SharingStarted.WhileSubscribed(
        stopTimeoutMillis = 0L, replayExpirationMillis = 0L,
    ), initialValue = null)
