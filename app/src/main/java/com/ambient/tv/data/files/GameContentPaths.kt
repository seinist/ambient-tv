package com.ambient.tv.data.files

import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Resolve the trusted Android filesDir alias once, but never follow links beneath it. */
internal fun resolveGameContentPath(filesDir: File, relative: String): File {
    require(relative.isNotEmpty() && relative.length <= 8192)
    val parts = relative.split('/')
    require(parts.none { it.isEmpty() || it == "." || it == ".." ||
        it.any { c -> c == '\\' || c == ':' || c.isISOControl() } })
    val base = filesDir.canonicalFile
    if (!base.isDirectory) throw IOException("Missing app content directory")
    var current = base
    parts.forEachIndexed { index, part ->
        val child = File(current, part)
        if (Files.isSymbolicLink(child.toPath()) || child.canonicalFile != child ||
            (index != parts.lastIndex && child.exists() && !child.isDirectory))
            throw IOException("Unsafe managed content path")
        current = child
    }
    return current
}
