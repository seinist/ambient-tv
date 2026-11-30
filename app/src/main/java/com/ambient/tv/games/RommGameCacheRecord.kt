package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest

private const val ROMM_RECORD_VERSION = "romm-v2"
private const val ROMM_RECORD_MAX_BYTES = 16 * 1024
private val rommDigestPattern = Regex("[0-9a-f]{64}")

private fun rommRecordStamp(stamp: String): String =
    MessageDigest.getInstance("SHA-256").digest(stamp.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

private fun safeRommCacheName(name: String): Boolean =
    GameRomPreparer.safeRelativePath(name) == name && '/' !in name

private fun regularRommFile(file: File): Boolean =
    Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

internal fun encodeRommGameCacheRecord(stamp: String, main: File): String {
    if (!safeRommCacheName(main.name) || !regularRommFile(main) ||
        main.length() !in 1L..GameRomPreparer.CACHE_LIMIT_BYTES)
        throw IOException("Invalid RomM cache record")
    return "$ROMM_RECORD_VERSION\n${rommRecordStamp(stamp)}\n${main.name}\n${main.length()}"
}

private fun readRommMarker(marker: File): List<String>? {
    fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("RomM cache read interrupted")
    }
    checkInterrupted()
    return try {
        val path = marker.toPath()
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val text = FileChannel.open(path, READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            if (size !in 1L..ROMM_RECORD_MAX_BYTES.toLong()) return null
            val bytes = ByteBuffer.allocate(size.toInt())
            while (bytes.hasRemaining()) {
                checkInterrupted()
                if (channel.read(bytes) <= 0) return null
            }
            checkInterrupted()
            if (channel.read(ByteBuffer.allocate(1)) != -1) return null
            checkInterrupted()
            bytes.flip()
            Charsets.UTF_8.newDecoder().decode(bytes).toString()
        }
        text.reader().buffered().use { it.readLines() }
    } catch (error: InterruptedIOException) {
        throw error
    } catch (_: IOException) {
        checkInterrupted()
        null
    } catch (_: SecurityException) {
        null
    }
}

/** Publish a complete marker atomically after the downloaded content has been validated. */
internal fun publishRommGameCacheRecord(folder: File, stamp: String, main: File) {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    val root = folder.absoluteFile
    if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) ||
        main.absoluteFile.parentFile != root) throw IOException("Unsafe RomM cache directory")
    val bytes = encodeRommGameCacheRecord(stamp, main).toByteArray(Charsets.UTF_8)
    if (bytes.size > ROMM_RECORD_MAX_BYTES) throw IOException("RomM cache marker too large")
    val marker = File(root, ".complete").toPath()
    if (Files.isSymbolicLink(marker)) throw IOException("Unsafe RomM cache marker")
    val temporary = Files.createTempFile(root.toPath(), ".romm-record-", ".partial")
    try {
        Files.write(temporary, bytes)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { Files.deleteIfExists(temporary) }
}

/** Keep old offline copies readable; new records bind the real downloaded byte count. */
internal fun readRommGameCacheRecord(folder: File, stamp: String, acceptCached: Boolean): File? {
    if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
    val lines = readRommMarker(File(folder, ".complete")) ?: return null
    val versioned = lines.size == 4 && lines[0] == ROMM_RECORD_VERSION
    val legacy = lines.size == 2
    if (!versioned && !legacy) return null
    if (versioned) {
        if (!rommDigestPattern.matches(lines[1]) ||
            (!acceptCached && lines[1] != rommRecordStamp(stamp))) return null
    } else if (!acceptCached && lines[0] != stamp) return null
    val name = if (versioned) lines[2] else lines[1]
    if (!safeRommCacheName(name)) return null
    val main = File(folder, name)
    val size = main.length()
    if (!regularRommFile(main) || size <= 0L || size > GameRomPreparer.CACHE_LIMIT_BYTES) return null
    if (versioned && lines[3].toLongOrNull() != size) return null
    return try {
        main.takeIf { it.canonicalFile == File(folder.canonicalFile, name) }
    } catch (_: IOException) { null }
}
