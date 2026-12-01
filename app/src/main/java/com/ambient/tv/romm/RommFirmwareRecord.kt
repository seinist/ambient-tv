package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Persisted metadata is a hint, not proof of the bytes currently at a shared filename. */
internal object RommFirmwareRecord {
    private const val MAX_BYTES = 64L * 1024 * 1024 // RommClient's firmware download limit.
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    private data class Stamp(val size: Long, val modified: FileTime, val created: FileTime, val fileKey: Any?) {
        val legacy: String get() = "$size:${modified.toMillis()}"
    }

    private fun stamp(file: File): Stamp? = try {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile && attrs.size() in 1..MAX_BYTES)
            Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.creationTime(), attrs.fileKey()) else null
    } catch (_: IOException) { null }

    /** Reuse a verified local copy with the server hash, or an exact previous record if the
     * server supplies no hash. A same-size/time replacement is not a cache hit by itself. */
    fun matchingDigest(file: File, recorded: String?, expectedSize: Long, expectedMd5: String?,
                       readDigest: (File) -> String?): String? {
        val before = stamp(file) ?: return null
        if (expectedSize > 0 && before.size != expectedSize) return null
        val expected = expectedMd5 ?: run {
            if (recorded == null || recorded.substringBeforeLast(':') != before.legacy) return null
            recorded.substringAfterLast(':')
        }
        if (!expected.matches(MD5)) return null
        val actual = readDigest(file)?.takeIf { it.equals(expected, ignoreCase = true) } ?: return null
        return actual.takeIf { stamp(file) == before }
    }
}
