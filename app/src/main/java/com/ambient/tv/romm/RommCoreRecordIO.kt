package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal const val MAX_ROMM_CORE_RECORD_BYTES = 16 * 1024 * 1024

internal fun rommCoreSaveKey(value: String): String {
    if (value.length != 40 || value.any { it !in '0'..'9' && it !in 'a'..'f' })
        throw IOException("Invalid core data save identity")
    return value
}

/** Missing is not corrupt. A malformed record must never become an empty ownership inventory. */
internal fun readRommCoreRecord(file: File, maxBytes: Int = MAX_ROMM_CORE_RECORD_BYTES,
    check: () -> Unit = ::checkRommDataInterrupted,
): String? {
    check()
    val path = file.toPath()
    val before = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        check()
        return null
    }
    if (!before.isRegularFile || before.size() !in 1L..maxBytes.toLong())
        throw IOException("Invalid core data record")
    val bytes = ByteArray(before.size().toInt())
    Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
        var offset = 0
        while (offset < bytes.size) {
            check()
            val count = input.read(bytes, offset, minOf(8192, bytes.size - offset))
            check()
            if (count <= 0) throw IOException("Truncated core data record")
            offset += count
        }
        if (input.read() != -1) throw IOException("Core data record grew during read")
    }
    check()
    val after = rommDataAttributes(path)
    if (after.size() != before.size() || after.lastModifiedTime() != before.lastModifiedTime() ||
        (before.fileKey() != null && after.fileKey() != before.fileKey()))
        throw IOException("Core data record changed during read")
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true) }
        catch (error: CharacterCodingException) { throw IOException("Invalid UTF-8 core data record", error) }
    check()
    return text
}

/** Publish an ownership record only after the entire new record is durable in a unique sibling. */
internal fun writeRommCoreRecord(file: File, bytes: ByteArray,
    check: () -> Unit = ::checkRommDataInterrupted,
) {
    check()
    if (bytes.isEmpty() || bytes.size > MAX_ROMM_CORE_RECORD_BYTES)
        throw IOException("Core data record exceeds budget")
    val parent = file.parentFile ?: throw IOException("Missing core data record directory")
    Files.createDirectories(parent.toPath())
    val base = rommDataRoot(parent)
    val target = rommDataPath(base, file.name)
    val stage = Files.createTempFile(base, ".romm-record-", ".partial")
    try {
        java.nio.channels.FileChannel.open(stage, java.nio.file.StandardOpenOption.WRITE, NOFOLLOW_LINKS).use { channel ->
            val buffer = java.nio.ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                check()
                if (channel.write(buffer) <= 0) throw IOException("Cannot write core data record")
            }
            channel.force(true)
        }
        check()
        rommDataPath(base, file.name)
        Files.move(stage, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(stage)
    }
}
