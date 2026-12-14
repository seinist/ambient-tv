package com.ambient.tv.ui.player.backend

import kotlinx.coroutines.Job

/** Owner-thread confined. Dispatch must enqueue on that same owner thread.
 * Cancellation is not retirement: wait for all non-cancellable finally blocks.
 * Retain the newest action per kind (seek, reopen, configuration). */
internal class HdrTransitionBarrier(
    private val dispatch: (() -> Unit) -> Unit,
    private val canRun: () -> Boolean,
    private val onIdle: () -> Unit,
) {
    private var retiring: Job? = null
    private val actions = linkedMapOf<String,() -> Unit>()
    val waiting: Boolean get() = retiring != null
    fun retire(job: Job?) {
        if (job == null || job.isCompleted || retiring === job) return
        check(retiring == null)
        retiring = job
        job.invokeOnCompletion {
            dispatch {
                if (retiring === job) {
                    retiring = null
                    // An explicit seek wins over a previously queued decoder
                    // reopen. Reapply the target after configuration/attach.
                    val seek = actions.remove("seek")
                    val work = actions.values.toList() + listOfNotNull(seek)
                    actions.clear()
                    if (canRun()) {
                        if (work.isEmpty()) onIdle()
                        else work.forEach { if (canRun()) it() }
                    }
                }
            }
        }
        job.cancel()
    }
    fun defer(key: String, action: () -> Unit): Boolean {
        if (!waiting) return false
        actions[key] = action
        return true
    }
}
