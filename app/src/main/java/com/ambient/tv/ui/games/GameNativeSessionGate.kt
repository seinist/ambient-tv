package com.ambient.tv.ui.games

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** LibretroDroid owns one native frontend. A UI wait timeout is not proof that it was destroyed. */
internal class GameNativeSessionGate(
    private val timeoutMs: Long = 10_000,
    private val onOpen: () -> java.io.Closeable? = { null },
) {
    @Volatile private var closed: CompletableFuture<Unit>? = null

    @Synchronized fun tryOpen(): CompletableFuture<Unit>? {
        val previous = closed
        if (previous != null && (!previous.isDone || previous.isCompletedExceptionally)) return null
        val lease = onOpen()
        return CompletableFuture<Unit>().also { future ->
            closed = future
            // A timed-out/failed destroy is not evidence that native work stopped.
            // A late successful close releases only this generation's lease.
            future.whenComplete { _, error -> if (error == null) lease?.close() }
        }
    }

    /** IO-only and bounded. Late confirmed teardown naturally permits the next attempt. */
    fun awaitClosed() { closed?.get(timeoutMs, TimeUnit.MILLISECONDS) }
}

internal val gameNativeSessions = GameNativeSessionGate(onOpen = {
    com.ambient.tv.data.browse.BrowseWorkBudget.enterSession(
        com.ambient.tv.data.browse.BrowseSessionKind.LOCAL_GAME,
    )
})
