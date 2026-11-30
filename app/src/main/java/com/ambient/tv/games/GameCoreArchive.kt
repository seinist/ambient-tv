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
    val boundedInput = object : FilterInputStream(input) {
        private var bytes = 0L
        private fun count(n: Int) {
            if (n <= 0) return
            if (n.toLong() > maxCompressedBytes - bytes) throw IOException("Core ZIP exceeds download limit")
            bytes += n
        }
        override fun read(): Int {
            checkActive()
            return super.read().also { if (it >= 0) count(1) }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkActive()
            return super.read(b, off, len).also(::count)
        }
    }
    val expected = setOf("${coreId}_libretro_android.so", "${coreId}_libretro.so")
    val buffer = ByteArray(64 * 1024)
    var expanded = 0L
    var entries = 0
    var found = false
    ZipInputStream(boundedInput).use { zip ->
        while (true) {
            checkActive()
            val entry = zip.nextEntry ?: break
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
                val n = zip.read(buffer)
                if (n < 0) break
                if (n.toLong() > maxExpandedBytes - expanded)
                    throw GameCoreIncompatibleException("Core ZIP exceeds expanded size limit")
                expanded += n
                if (wanted) output.write(buffer, 0, n)
            }
            if (wanted) found = true
        }
    }
    if (!found) throw GameCoreIncompatibleException("No matching $coreId library in archive")
    checkActive()
}
