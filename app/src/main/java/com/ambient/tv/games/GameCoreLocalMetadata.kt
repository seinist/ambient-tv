package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ

/** Bound app-private JSON even when a file is malformed, replaced or unexpectedly large. */
internal fun readCoreLocalMetadata(file: File, maxBytes: Int): String {
    require(maxBytes > 0)
    val path = file.toPath()
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > maxBytes)
        throw IOException("Invalid core metadata file")
    return Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
        val buffer = ByteArray(minOf(8192, maxBytes))
        val output = ByteArrayOutputStream(buffer.size)
        while (true) {
            val remaining = maxBytes - output.size()
            val requested = if (remaining < buffer.size) remaining + 1 else buffer.size
            val n = input.read(buffer, 0, requested)
            if (n == -1) break
            if (n !in 1..requested || n > remaining) throw IOException("Invalid or oversized core metadata")
            output.write(buffer, 0, n)
        }
        output.toString(Charsets.UTF_8.name())
    }
}

/** The staged origin and the options cache use the same byte-budget contract as readers. */
internal fun encodeCoreLocalMetadata(text: String, maxBytes: Int): ByteArray {
    require(maxBytes > 0)
    if (text.length > maxBytes) throw IOException("Core metadata exceeds size limit")
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size > maxBytes) throw IOException("Core metadata exceeds size limit")
    return bytes
}

/** A failed options-cache update must not truncate the last readable snapshot. */
internal fun writeCoreLocalMetadata(file: File, text: String, maxBytes: Int) {
    val bytes = encodeCoreLocalMetadata(text, maxBytes)
    val parent = file.absoluteFile.parentFile ?: throw IOException("Missing core metadata directory")
    Files.createDirectories(parent.toPath())
    val temporary = Files.createTempFile(parent.toPath(), "core-metadata-", ".tmp")
    try {
        Files.write(temporary, bytes)
        Files.move(temporary, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
