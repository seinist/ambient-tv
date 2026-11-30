package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class GameCoreArchiveTest {
    private val binary = byteArrayOf(1, 2, 3)

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                for ((name, data) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun extract(
        bytes: ByteArray,
        expanded: Long = 8,
        compressed: Long = 4096,
        entries: Int = 4096,
        checkActive: () -> Unit = {},
    ): ByteArray = ByteArrayOutputStream().apply {
        extractCoreArchive(bytes.inputStream(), this, "core", compressed, expanded, entries, checkActive)
    }.toByteArray()

    @Test fun ignoredAndSelectedEntriesShareExpandedBudget() {
        val zip = archive("readme" to ByteArray(5), "dir/core_libretro.so" to binary)
        assertArrayEquals(binary, extract(zip))
        assertTrue(runCatching { extract(zip, expanded = 7) }.exceptionOrNull() is GameCoreIncompatibleException)
    }

    @Test fun ignoredDirectoryPayloadCannotBypassExpandedBudget() {
        val zip = archive("ignored/" to ByteArray(1024 * 1024), "core_libretro.so" to binary)
        assertTrue(runCatching { extract(zip, expanded = 100) }.exceptionOrNull() is GameCoreIncompatibleException)
    }

    @Test fun entryAndCompressedLimitsApplyBeforeMatchingLibrary() {
        val zip = archive("readme" to ByteArray(5), "core_libretro.so" to binary)
        assertTrue(runCatching { extract(zip, entries = 1) }.exceptionOrNull() is GameCoreIncompatibleException)
        assertTrue(runCatching { extract(zip, compressed = 5) }.exceptionOrNull() is IOException)
    }

    @Test fun unrelatedLibraryIsNotAccepted() {
        assertTrue(runCatching { extract(archive("wrong.so" to binary)) }.exceptionOrNull() is GameCoreIncompatibleException)
    }

    @Test fun drainingIgnoredPayloadIsCancellable() {
        val zip = archive("ignored" to ByteArray(1024 * 1024), "core_libretro.so" to binary)
        var calls = 0
        assertTrue(runCatching {
            extract(zip, expanded = 2_000_000) {
                if (++calls > 10) throw CancellationException()
            }
        }.exceptionOrNull() is CancellationException)
    }
    @Test fun matchingLibraryMustBeUniqueAcrossAliasesAndPaths() {
        for (alias in listOf("another/core_libretro.so", "core_libretro_android.so")) {
            val zip = archive("core_libretro.so" to binary, alias to binary)
            assertTrue(runCatching { extract(zip) }.exceptionOrNull() is GameCoreIncompatibleException)
        }
    }

    @Test fun trailingEntriesAreAlsoBoundedAndCancellable() {
        val zip = archive("core_libretro.so" to binary, "readme" to ByteArray(5))
        assertArrayEquals(binary, extract(zip))
        assertTrue(runCatching { extract(zip, expanded = 7) }.exceptionOrNull() is GameCoreIncompatibleException)
        assertTrue(runCatching { extract(zip, entries = 1) }.exceptionOrNull() is GameCoreIncompatibleException)
        val large = archive("core_libretro.so" to binary, "ignored/" to ByteArray(1024 * 1024))
        assertTrue(runCatching { extract(large, expanded = 100) }.exceptionOrNull() is GameCoreIncompatibleException)
        var calls = 0
        assertTrue(runCatching {
            extract(large, expanded = 2_000_000) {
                if (++calls > 12) throw CancellationException()
            }
        }.exceptionOrNull() is CancellationException)
    }

    @Test fun bothLibraryNamesWorkForEveryNewCore() {
        for (id in listOf("prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv",
            "virtualjaguar", "opera", "vecx", "o2em", "gearcoleco")) {
            for (name in listOf("${id}_libretro_android.so", "folder/${id}_libretro.so")) {
                val out = ByteArrayOutputStream()
                extractCoreArchive(archive(name to binary).inputStream(), out, id, 4096, 8)
                assertArrayEquals(binary, out.toByteArray())
            }
            assertTrue(runCatching {
                extractCoreArchive(archive("wrong_libretro_android.so" to binary).inputStream(),
                    ByteArrayOutputStream(), id, 4096, 8)
            }.exceptionOrNull() is GameCoreIncompatibleException)
        }
    }

    @Test fun invalidCompressedReadsNeverReachInflater() {
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            var reads = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Expected bulk read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    check(++reads == 1) { "Invalid compressed read was retried" }
                    return invalid
                }
            }
            val output = ByteArrayOutputStream()
            assertThrows(IOException::class.java) {
                extractCoreArchive(stream, output, "core", 100, 100)
            }
            assertEquals(1, reads)
            assertEquals(0, output.size())
        }
    }

    @Test fun compressedReadsRespectBudgetAndCancellation() {
        val bytes = archive("ignored" to ByteArray(5), "core_libretro.so" to binary)
        for (chunk in listOf(1, 7, 257, 16384)) {
            for (limit in listOf(0L, 5L, bytes.size.toLong())) {
                var offset = 0
                val stream = object : java.io.InputStream() {
                    override fun read(): Int = error("Expected bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len > 0 && len.toLong() <= limit - offset + 1)
                        if (offset >= bytes.size) return -1
                        val n = minOf(chunk, len, bytes.size - offset)
                        bytes.copyInto(b, off, offset, offset + n)
                        offset += n
                        return n
                    }
                }
                val output = ByteArrayOutputStream()
                if (limit == bytes.size.toLong()) {
                    extractCoreArchive(stream, output, "core", limit, 8)
                    assertArrayEquals(binary, output.toByteArray())
                } else {
                    assertThrows(IOException::class.java) {
                        extractCoreArchive(stream, output, "core", limit, 8)
                    }
                    assertEquals(limit + 1, offset.toLong())
                    assertEquals(0, output.size())
                }
            }
        }
        var cancelled = false
        val stream = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { cancelled = true }
        }
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            extractCoreArchive(stream, output, "core", bytes.size.toLong(), 8) {
                if (cancelled) throw CancellationException()
            }
        }
        assertEquals(0, output.size())
    }

}
