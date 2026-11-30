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
