package com.ambient.tv.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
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

/** Share signals, not health decisions: every consumer still reads its own current scope.
 * Suspend rather than discard pending signals. Drop replay when the last observer leaves
 * so the next observation starts with the upstream StateFlows' current values.
 */
internal fun <T> shareArtworkNetworkChanges(changes: Flow<T>, scope: CoroutineScope): SharedFlow<T> =
    changes.buffer(0).shareIn(scope, SharingStarted.WhileSubscribed(
        stopTimeoutMillis = 0L, replayExpirationMillis = 0L,
    ), replay = 1)
