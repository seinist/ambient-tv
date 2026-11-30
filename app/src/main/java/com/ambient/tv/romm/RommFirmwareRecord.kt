package com.ambient.tv.romm

import java.io.File

/** Persisted metadata is a hint, not proof of the bytes currently at a shared filename. */
internal object RommFirmwareRecord {
    private const val MAX_BYTES = 64L * 1024 * 1024 // RommClient's firmware download limit.
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    private fun stamp(file: File): String? {
        if (!RommFirmwarePaths.isRegular(file)) return null
        val size = file.length()
        if (size !in 1..MAX_BYTES) return null
        return "$size:${file.lastModified()}"
    }

    /** Reuse a verified local copy with the server hash, or an exact previous record if the
     * server supplies no hash. A same-size/time replacement is not a cache hit by itself. */
    fun matchingDigest(file: File, recorded: String?, expectedSize: Long, expectedMd5: String?,
                       readDigest: (File) -> String?): String? {
        val before = stamp(file) ?: return null
        if (expectedSize > 0 && file.length() != expectedSize) return null
        val expected = expectedMd5 ?: run {
            if (recorded == null || recorded.substringBeforeLast(':') != before) return null
            recorded.substringAfterLast(':')
        }
        if (!expected.matches(MD5)) return null
        val actual = readDigest(file)?.takeIf { it.equals(expected, ignoreCase = true) } ?: return null
        return actual.takeIf { stamp(file) == before }
    }
}
