package com.ambient.tv.ui.player.backend

import java.io.File

/** Null means the legacy clear failed and the previously recorded chain must be retained. */
internal fun mpvReplaceShaderList(
    keys: List<String>,
    files: Map<String, File?>,
    setAll: (Array<String>) -> Boolean,
    clear: () -> Boolean,
    append: (String) -> Boolean,
    rejected: (String) -> Unit,
    forceReload: Boolean = false,
): List<String>? {
    // Never submit an incomplete list as a successful atomic update. Preserve the old
    // partial-install warnings and retry policy when any materialization failed.
    // MPV coalesces identical option values. Explicit reloads must keep the
    // clear/append sequence even when every path is unchanged.
    if (!forceReload && keys.all { files[it] != null }) {
        val paths = Array(keys.size) { files.getValue(keys[it])!!.absolutePath }
        if (setAll(paths)) return keys
    }
    if (!clear()) return null
    return keys.filter { key ->
        val path = files[key]
        (path != null && append(path.absolutePath)).also { if (!it) rejected(key) }
    }
}
