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

    @Test fun buildbotMissionPackArchivesKeepTheirHyphenatedName() {
        val core = GameSystems.coreForFile("vitaquake2-rogue_libretro_android.so.zip")!!
        assertEquals("vitaquake2_rogue", core.id)
        for (name in listOf("vitaquake2-rogue_libretro_android.so", "vitaquake2_rogue_libretro_android.so")) {
            val out = ByteArrayOutputStream()
            extractCoreArchiveNamed(archive(name to binary).inputStream(), out, setOf(core.id, core.buildbotId), 4096, 8)
            assertArrayEquals(binary, out.toByteArray())
        }
        // The signed Ambient path still accepts only the catalog name.
        assertTrue(runCatching {
            extractCoreArchive(archive("vitaquake2-rogue_libretro_android.so" to binary).inputStream(),
                ByteArrayOutputStream(), core.id, 4096, 8)
        }.exceptionOrNull() is GameCoreIncompatibleException)
        assertTrue(runCatching {
            extractCoreArchiveNamed(archive("vitaquake2-rogue_libretro_android.so" to binary,
                "vitaquake2_rogue_libretro_android.so" to binary).inputStream(), ByteArrayOutputStream(),
                setOf(core.id, core.buildbotId), 4096, 8)
        }.exceptionOrNull() is GameCoreIncompatibleException)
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


    private fun integrity(bytes: ByteArray): CoreArchiveIntegrity = CoreArchiveIntegrity(
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) },
        bytes.size.toLong(),
    )

    @Test fun physicalZipSuffixCountsTowardsCompressedBudget() {
        val zip = archive("core_libretro.so" to binary)
        val extended = zip + ByteArray(32768) { (it % 251).toByte() }
        for (chunk in listOf(1, 7, 512, 8192)) {
            for (limit in listOf(zip.size.toLong(), extended.size.toLong() - 1, extended.size.toLong())) {
                var offset = 0
                val stream = object : java.io.InputStream() {
                    override fun read(): Int = error("Expected bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        check(len.toLong() in 1..limit - offset + 1)
                        if (offset == extended.size) return -1
                        val n = minOf(chunk, len, extended.size - offset)
                        extended.copyInto(b, off, offset, offset + n)
                        offset += n
                        return n
                    }
                }
                val out = ByteArrayOutputStream()
                if (limit == extended.size.toLong()) {
                    extractCoreArchive(stream, out, "core", limit, 8)
                    assertArrayEquals(binary, out.toByteArray())
                    assertEquals(extended.size, offset)
                } else {
                    assertThrows(IOException::class.java) {
                        extractCoreArchive(stream, out, "core", limit, 8)
                    }
                    assertEquals(limit + 1, offset.toLong())
                }
            }
        }
    }

    @Test fun signedExtractionBindsAllPhysicalBytesIncludingCentralDirectoryAndSuffix() {
        val zip = archive("core_libretro.so" to binary) + ByteArray(4096) { it.toByte() }
        val signed = integrity(zip)
        for (chunk in listOf(1, 7, 512, 8192)) {
            fun stream(bytes: ByteArray) = object : java.io.ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, chunk))
            }
            val out = ByteArrayOutputStream()
            extractVerifiedCoreArchive(stream(zip), out, "core", zip.size.toLong(), 8, signed)
            assertArrayEquals(binary, out.toByteArray())
            for (invalid in listOf(zip.copyOf(zip.size - 1), zip + byteArrayOf(1),
                zip.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })) {
                assertThrows(GameCoreSignatureException::class.java) {
                    extractVerifiedCoreArchive(stream(invalid), ByteArrayOutputStream(), "core",
                        zip.size.toLong() + 1, 8, signed)
                }
            }
        }
        // A valid but different library with a different signed digest must not be accepted.
        val changed = archive("core_libretro.so" to byteArrayOf(4, 5, 6)) + ByteArray(4096) { it.toByte() }
        assertThrows(GameCoreSignatureException::class.java) {
            extractVerifiedCoreArchive(changed.inputStream(), ByteArrayOutputStream(), "core",
                maxOf(zip.size, changed.size).toLong(), 8, signed)
        }
    }

    @Test fun suffixReadCancellationAndInvalidCountsRemainTerminal() {
        val prefix = archive("core_libretro.so" to binary)
        val extended = prefix + ByteArray(16384)
        val signed = integrity(extended)
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            var offset = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Expected bulk read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (offset >= prefix.size) return invalid
                    val n = minOf(len, prefix.size - offset)
                    prefix.copyInto(b, off, offset, offset + n)
                    offset += n
                    return n
                }
            }
            assertThrows(GameCoreSignatureException::class.java) {
                extractVerifiedCoreArchive(stream, ByteArrayOutputStream(), "core", signed.size, 8, signed)
            }
        }
        var cancelled = false
        val stream = object : java.io.ByteArrayInputStream(extended) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, minOf(len, 7))
                if (pos > prefix.size + 100) cancelled = true
                return n
            }
        }
        assertThrows(CancellationException::class.java) {
            extractVerifiedCoreArchive(stream, ByteArrayOutputStream(), "core", signed.size, 8, signed) {
                if (cancelled) throw CancellationException()
            }
        }
        assertTrue(cancelled)
    }

    @Test fun signedPreflightRejectsInvalidManifestIdentityBeforeReading() {
        val zip = archive("core_libretro.so" to binary)
        val valid = integrity(zip)
        for (invalid in listOf(valid.copy(size = 0), valid.copy(size = zip.size.toLong() + 1),
            valid.copy(sha256 = "x".repeat(64)), valid.copy(sha256 = "a"))) {
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Unexpected read")
                override fun read(b: ByteArray, off: Int, len: Int): Int = error("Unexpected read")
            }
            assertThrows(GameCoreSignatureException::class.java) {
                extractVerifiedCoreArchive(stream, ByteArrayOutputStream(), "core", zip.size.toLong(), 8, invalid)
            }
        }
    }
}
