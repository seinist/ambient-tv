package com.ambient.tv.ui.games

import android.util.Log
import java.util.concurrent.ScheduledThreadPoolExecutor

/**
 * Captured bytes survive leaving the player. One process-wide writer preserves checkpoint
 * order across rapid Home/resume/exit and across two sessions of the same game.
 * It never owns a core or a Surface: all native capture finishes on the render thread first.
 */
internal object GameCheckpointIo {
    private val queue = GameCheckpointQueue(
        writer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "GameCheckpointIO").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true },
        onFailure = { Log.w("GameCheckpointIO", "Could not persist game checkpoint", it) },
    )

    fun <T> reserve(
        targets: Set<GameCheckpointTarget>,
        select: (T) -> Set<GameCheckpointTarget>,
        captureFailure: (T) -> Throwable?,
        write: (T, Set<GameCheckpointTarget>) -> Unit,
    ): GameCheckpointTicket<T> = queue.reserve(targets, select, captureFailure, write)

    fun execute(target: GameCheckpointTarget, write: () -> Unit) = queue.execute(target, write)

    /** Called only from the prepare-game IO dispatcher before reading a previous session. */
    fun awaitPendingWrites(targets: Set<GameCheckpointTarget>? = null) = queue.awaitPendingWrites(targets)
}
