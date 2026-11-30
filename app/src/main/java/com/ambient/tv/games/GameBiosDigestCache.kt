package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

/** A digest is reusable only for the same stable file, not just an equal size/date XOR. */
internal class GameBiosDigestCache(private val digest: (File) -> String) {
    private data class Stamp(val size: Long, val modified: FileTime, val created: FileTime, val key: Any?)
    private val checked = ConcurrentHashMap<String, Pair<Stamp, String>>()

    fun invalidate(file: File) { checked.remove(file.absolutePath) }

    private fun stamp(file: File): Stamp? = try {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile) Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.creationTime(), attrs.fileKey()) else null
    } catch (_: NoSuchFileException) { null }

    /** null means absent; an empty digest means present but not verified. Retry one raced read. */
    fun lookup(file: File): String? {
        val path = file.absolutePath
        repeat(2) {
            val before = try { stamp(file) } catch (_: IOException) { return "" }
            if (before == null) { checked.remove(path); return null }
            if (before.size > GameFirmwareDigest.MAX_BYTES) { checked.remove(path); return "" }
            if (before.key != null)
                checked[path]?.takeIf { it.first == before }?.let { return it.second }
            val value = try { digest(file) } catch (_: IOException) { null }
            val after = try { stamp(file) } catch (_: IOException) { return "" }
            if (after == null) { checked.remove(path); return null }
            if (before == after) {
                if (value != null && before.key != null) checked[path] = before to value
                return value.orEmpty()
            }
        }
        // Continuous replacement is not evidence that the current BIOS is valid.
        checked.remove(path)
        return ""
    }
}
