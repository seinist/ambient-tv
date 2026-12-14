package com.ambient.tv.games

import java.io.IOException

/** Validate a single native VFS filename before creating its virtual path or opening a handle. */
internal fun requireDirectGameFilename(name: String): String {
    if (name.length > 4096 || '/' in name || '\\' in name ||
        safeGameCacheRelativePath(name) != name || name.toByteArray(Charsets.UTF_8).size > 4096)
        throw IOException("Unsafe direct game filename")
    return name
}
