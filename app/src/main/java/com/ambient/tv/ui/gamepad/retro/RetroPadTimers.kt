package com.ambient.tv.ui.gamepad.retro

/** Main-thread timers. Cancelled or superseded callbacks cannot mutate a new input session. */
internal class RetroPadTimers<K>(private val schedule: (Long, () -> Unit) -> (() -> Unit)) {
    private class Entry(var cancel: (() -> Unit)? = null)
    private val entries = mutableMapOf<K, Entry>()

    fun contains(key: K): Boolean = key in entries
    fun keys(): Set<K> = entries.keys.toSet()

    /** Re-arming a pulse extends its lifetime from the latest edge. */
    fun arm(key: K, delay: Long, action: () -> Unit) {
        cancel(key)
        val entry = Entry()
        entries[key] = entry
        val stop = try {
            schedule(delay) {
                if (entries[key] === entry) {
                    entries.remove(key)
                    action()
                }
            }
        } catch (failure: Throwable) {
            if (entries[key] === entry) entries.remove(key)
            throw failure
        }
        // Also tolerate a scheduler invoking the callback before returning.
        if (entries[key] === entry) entry.cancel = stop else stop()
    }

    fun cancel(key: K): Boolean {
        val entry = entries.remove(key) ?: return false
        entry.cancel?.invoke()
        return true
    }

    fun cancelWhere(predicate: (K) -> Boolean) {
        val removed = entries.keys.filter(predicate).mapNotNull { entries.remove(it) }
        // Invalidate all matching tokens before invoking external cancellation callbacks.
        removed.forEach { it.cancel?.invoke() }
    }

    fun clear() = cancelWhere { true }
}
