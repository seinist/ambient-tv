package com.ambient.tv.data.browse

/**
 * One disk worker owns mutation; lifecycle callers may observe [pending] to flush.
 * A completed publication and its optional maintenance are separate work items.
 */
internal class BrowseDiskMaintenance {
    @Volatile var pending: Boolean = false
        private set

    private var opened = false

    /** First successful read in this process may discover a previous incomplete prune. */
    fun onFirstRead(): Boolean {
        if (opened) return false
        opened = true
        pending = true
        return true
    }

    fun onCommit() {
        opened = true
        pending = true
    }

    /** If admission or I/O throws, the caller decides whether to retry. */
    fun runIfPending(prune: () -> Unit) {
        if (!pending) return
        prune()
        pending = false
    }

    /** Persistent errors must not schedule an unbounded immediate retry. */
    fun discardFailedAttempt() {
        pending = false
    }
}
