package com.ambient.tv.ui.common

/**
 * The presets a visualizer showed before the current one, so "previous" can step back through
 * a shuffled rotation. Shared by projectM and Shadertoy; keys are preset paths or ids.
 */
internal class VisualizerPresetHistory(private val limit: Int = 50) {
    private val entries = ArrayDeque<String>()

    /** [previous] was replaced by another preset. */
    fun push(previous: String?) {
        if (previous == null || entries.lastOrNull() == previous) return
        entries.addLast(previous)
        while (entries.size > limit) entries.removeFirst()
    }

    /**
     * The most recent earlier preset that is still [available] and not [current]. It and every
     * skipped (filtered, deleted, failed) entry leave the history, so repeated presses go further back.
     */
    fun pop(current: String?, available: (String) -> Boolean): String? {
        while (entries.isNotEmpty()) {
            val key = entries.removeLast()
            if (key != current && available(key)) return key
        }
        return null
    }

    fun clear() = entries.clear()
}

/**
 * The entry before [current] in list order, wrapping at the start; the last entry when [current]
 * is not in the list. Null when the list holds nothing but the current preset.
 */
internal fun <T> previousVisualizerPresetInList(list: List<T>, current: String?, key: (T) -> String): T? {
    if (list.isEmpty()) return null
    val index = list.indexOfFirst { key(it) == current }
    val previous = if (index < 0) list.last() else list[(index - 1 + list.size) % list.size]
    return previous.takeIf { key(it) != current }
}
