package com.ambient.tv.games

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Extract a unique requested library, bounding all ZIP entry work, including ignored entries. */
internal fun extractCoreArchive(
    input: InputStream,
    output: OutputStream,
    coreId: String,
    maxCompressedBytes: Long,
    maxExpandedBytes: Long,
    maxEntries: Int = 4096,
    checkActive: () -> Unit = {},
) {
    checkActive()
    require(maxCompressedBytes >= 0L && maxExpandedBytes >= 0L && maxEntries >= 0)
    val boundedInput = object : FilterInputStream(input) {
        private var bytes = 0L
        private fun count(n: Int) {
            if (n.toLong() > maxCompressedBytes - bytes) throw IOException("Core ZIP exceeds download limit")
            bytes += n
        }
        override fun read(): Int {
            checkActive()
            val value = super.read()
            checkActive()
            if (value !in -1..255) throw IOException("Invalid core ZIP byte")
            if (value >= 0) count(1)
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkActive()
            if (len == 0) return 0
            val remaining = maxCompressedBytes - bytes
            val wanted = if (remaining < len) (remaining + 1).toInt() else len
            val n = super.read(b, off, wanted)
            checkActive()
            if (n == -1) return -1
            if (n !in 1..wanted) throw IOException("Invalid or stalled core ZIP read")
            count(n)
            return n
        }
    }
    val expected = setOf("${coreId}_libretro_android.so", "${coreId}_libretro.so")
    val buffer = ByteArray(minOf(64L * 1024, maxOf(1L, maxExpandedBytes)).toInt())
    var expanded = 0L
    var entries = 0
    var found = false
    ZipInputStream(boundedInput).use { zip ->
        while (true) {
            checkActive()
            val entry = zip.nextEntry
            checkActive()
            if (entry == null) break
            if (++entries > maxEntries) throw GameCoreIncompatibleException("Too many core ZIP entries")
            val name = entry.name.replace('\\', '/').substringAfterLast('/')
            val wanted = !entry.isDirectory && name in expected
            if (wanted && found) throw GameCoreIncompatibleException("Multiple matching $coreId libraries in archive")
            if (entry.size > maxExpandedBytes - expanded)
                throw GameCoreIncompatibleException("Core ZIP exceeds expanded size limit")
            // Drain explicitly: nextEntry would otherwise inflate skipped entries internally,
            // bypassing the expanded-size budget and per-chunk cancellation checks.
            while (true) {
                checkActive()
                val remaining = maxExpandedBytes - expanded
                val requested = if (remaining < buffer.size) (remaining + 1).toInt() else buffer.size
                val n = zip.read(buffer, 0, requested)
                checkActive()
                if (n == -1) break
                if (n !in 1..requested) throw IOException("Invalid or stalled decoded core ZIP read")
                if (n.toLong() > remaining)
                    throw GameCoreIncompatibleException("Core ZIP exceeds expanded size limit")
                expanded += n
                if (wanted) output.write(buffer, 0, n)
                checkActive()
            }
            if (wanted) found = true
        }
    }
    checkActive()
    if (!found) throw GameCoreIncompatibleException("No matching $coreId library in archive")
}
