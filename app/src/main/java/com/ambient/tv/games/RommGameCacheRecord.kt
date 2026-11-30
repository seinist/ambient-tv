package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val ROMM_RECORD_VERSION = "romm-v2"
private const val ROMM_RECORD_MAX_BYTES = 16 * 1024

private fun rommRecordStamp(stamp: String): String =
    MessageDigest.getInstance("SHA-256").digest(stamp.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

private fun safeRommCacheName(name: String): Boolean =
    GameRomPreparer.safeRelativePath(name) == name && '/' !in name

internal fun encodeRommGameCacheRecord(stamp: String, main: File): String {
    if (!safeRommCacheName(main.name) || !main.isFile || main.length() <= 0L)
        throw IOException("Invalid RomM cache record")
    return "$ROMM_RECORD_VERSION\n${rommRecordStamp(stamp)}\n${main.name}\n${main.length()}"
}

/** Keep old offline copies readable; new records bind the real downloaded byte count. */
internal fun readRommGameCacheRecord(folder: File, stamp: String, acceptCached: Boolean): File? {
    val marker = File(folder, ".complete")
    if (!marker.isFile || marker.length() !in 1L..ROMM_RECORD_MAX_BYTES.toLong()) return null
    val lines = try { marker.readLines() } catch (_: IOException) { return null }
    val versioned = lines.size == 4 && lines[0] == ROMM_RECORD_VERSION
    val legacy = lines.size == 2
    if (!versioned && !legacy) return null
    if (versioned) {
        if (!lines[1].matches(Regex("[0-9a-f]{64}")) ||
            (!acceptCached && lines[1] != rommRecordStamp(stamp))) return null
    } else if (!acceptCached && lines[0] != stamp) return null
    val name = if (versioned) lines[2] else lines[1]
    if (!safeRommCacheName(name)) return null
    val main = File(folder, name)
    val size = main.length()
    if (!main.isFile || size <= 0L || size > GameRomPreparer.CACHE_LIMIT_BYTES) return null
    if (versioned && lines[3].toLongOrNull() != size) return null
    return try {
        main.takeIf { it.canonicalFile == File(folder.canonicalFile, name) }
    } catch (_: IOException) { null }
}
