package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class GameDoomPlaylistTest {
    @Test fun scannerUsesRawUtf8AndSeparatesFormatErrorsFromTransportFailures() {
        val raw = "# comment\r\nbase.wad\nmod.pk3".toByteArray()
        class Source(val bytes: ByteArray, val chunk: Int, override val size: Long = bytes.size.toLong()) : SeekableMedia {
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                if (position >= bytes.size) return -1
                val n = minOf(chunk, count, bytes.size - position.toInt())
                bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                return n
            }
            override fun close() = Unit
        }
        for (chunk in 1..raw.size) {
            assertEquals(listOf("base.wad", "mod.pk3"), readDoomPlaylistReferences(Source(raw, chunk)))
        }
        for (bad in listOf("\uFEFFbase.wad".toByteArray(), "mod.pk3".toByteArray(),
            "base.wad\n../bad.wad".toByteArray(), byteArrayOf(0xc3.toByte(), 0x28))) {
            assertThrows(DoomPlaylistFormatException::class.java) {
                readDoomPlaylistReferences(Source(bad, 2))
            }
        }
        assertThrows(DoomPlaylistFormatException::class.java) {
            readDoomPlaylistReferences(Source(raw, 2, 256L * 1024 + 1))
        }
        val error = assertThrows(IOException::class.java) {
            readDoomPlaylistReferences(Source(raw, 2, raw.size.toLong() + 1))
        }
        assertFalse(error is DoomPlaylistFormatException)
        val stall = assertThrows(IOException::class.java) {
            readDoomPlaylistReferences(Source(raw, 0))
        }
        assertFalse(stall is DoomPlaylistFormatException)
    }

    @Test fun scannerRejectsInterruptedLastReadAndObservedSizeChanges() {
        val raw = "base.wad\nmod.pk3".toByteArray()
        class Source(val chunk: Int, val interruptAt: Int = -1, val resize: Long = 0,
                     val interruptOnSize: Boolean = false) : SeekableMedia {
            var reads = 0
            override val size: Long
                get() {
                    if (reads > 0 && interruptOnSize) Thread.currentThread().interrupt()
                    return raw.size.toLong() + if (reads > 0) resize else 0L
                }
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                reads++
                val n = minOf(chunk, count, raw.size - position.toInt())
                raw.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                if (reads == interruptAt) Thread.currentThread().interrupt()
                return n
            }
            override fun close() = Unit
        }
        try {
            for (chunk in 1..raw.size) {
                val lastRead = (raw.size + chunk - 1) / chunk
                assertEquals(listOf("base.wad", "mod.pk3"), readDoomPlaylistReferences(Source(chunk)))
                for (at in 1..lastRead) {
                    assertThrows(java.io.InterruptedIOException::class.java) {
                        readDoomPlaylistReferences(Source(chunk, interruptAt = at))
                    }
                    assertTrue(Thread.interrupted())
                }
                for (resize in listOf(-1L, 1L)) {
                    val error = assertThrows(IOException::class.java) {
                        readDoomPlaylistReferences(Source(chunk, resize = resize))
                    }
                    assertFalse(error is DoomPlaylistFormatException)
                }
                assertThrows(java.io.InterruptedIOException::class.java) {
                    readDoomPlaylistReferences(Source(chunk, interruptOnSize = true))
                }
                assertTrue(Thread.interrupted())
            }
            val source = Source(raw.size)
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) { readDoomPlaylistReferences(source) }
            assertTrue(Thread.interrupted())
            assertEquals(0, source.reads)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun scannerPrioritizesInterruptFromInitialSizeEvenIfSizeIsInvalid() {
        try {
            for (reported in listOf(-1L, 0L, 1L, 256L * 1024 + 1, Long.MAX_VALUE)) {
                val media = object : SeekableMedia {
                    override val size: Long
                        get() {
                            Thread.currentThread().interrupt()
                            return reported
                        }
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int =
                        error("Read must not start after interrupted size query")
                    override fun close() = Unit
                }
                assertThrows(java.io.InterruptedIOException::class.java) {
                    readDoomPlaylistReferences(media)
                }
                assertTrue(Thread.interrupted())
            }
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun localAndRawValidationRejectPreexistingInterruptEvenForTinyOrInvalidInput() {
        val root = Files.createTempDirectory("ambient-doom-interrupt").toFile()
        try {
            val wad = File(root, "base.wad")
            wad.writeBytes(ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .put("IWAD".toByteArray()).putInt(1).putInt(12).putInt(0).putInt(0)
                .put("MAP01".toByteArray().copyOf(8)).array())
            File(root, "patch.deh").writeText("patch")
            val playlist = File(root, "game.m3u")
            for (text in listOf("base.wad", "base.wad\npatch.deh", "", "missing.wad")) {
                playlist.writeText(text)
                val operations: List<() -> Unit> = listOf(
                    { val _ = doomPlaylistReferences(text.toByteArray()) },
                    { val _ = doomPlaylistReferences(playlist) },
                    { requireDoomPlaylist(playlist) },
                )
                for (operation in operations) {
                    Thread.currentThread().interrupt()
                    assertThrows(java.io.InterruptedIOException::class.java) { operation() }
                    assertTrue(Thread.interrupted())
                }
            }
            playlist.writeText("base.wad\npatch.deh")
            requireDoomPlaylist(playlist)
            assertEquals(listOf("base.wad", "patch.deh"), doomPlaylistReferences(playlist))
        } finally {
            Thread.interrupted()
            root.deleteRecursively()
        }
    }

    @Test fun rejectsLinesThatNativeParserWouldInterpretDifferently() {
        val root = Files.createTempDirectory("ambient-doom-lines").toFile()
        try {
            val file = File(root, "game.m3u")
            for (bad in listOf("#" + "x".repeat(1024) + "\nbase.wad",
                "base.wad\u0000\nmod.wad", "\uFEFFbase.wad", "base.wad\rmod.wad",
                "base.wad\n#" + "ä".repeat(512))) {
                file.writeText(bad)
                assertThrows(IOException::class.java) { doomPlaylistReferences(file) }
            }
            file.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
            assertThrows(IOException::class.java) { doomPlaylistReferences(file) }
            file.writeText("#" + "x".repeat(1023) + "\r\n base.wad\t\r\nmod.wad")
            assertEquals(listOf("base.wad", "mod.wad"), doomPlaylistReferences(file))
        } finally { root.deleteRecursively() }
    }

    @Test fun validatesLumpsAcrossBlockBoundariesIncludingAfterPlaypal() {
        val root = Files.createTempDirectory("ambient-doom-blocks").toFile()
        try {
            val file = File(root, "base.wad")
            val playlist = File(root, "game.m3u").apply { writeText("base.wad\nbase.wad") }
            for (count in listOf(1, 4095, 4096, 4097, 8193)) {
                val data = ByteBuffer.allocate(12 + count * 16).order(ByteOrder.LITTLE_ENDIAN)
                data.put("PWAD".toByteArray()).putInt(count).putInt(12)
                for (i in 0 until count) {
                    data.putInt(0).putInt(0).put((if (i == count - 1) "PLAYPAL" else "MAP01").toByteArray().copyOf(8))
                }
                file.writeBytes(data.array())
                requireDoomPlaylist(playlist)
                data.putInt(12 + (count - 1) * 16 + 4, -1)
                file.writeBytes(data.array())
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun validatesPinnedPrBoomPlaylistContract() {
        val root = Files.createTempDirectory("ambient-doom-playlist").toFile()
        try {
            fun wad(name: String, type: String, lump: String) {
                File(root, name).writeBytes(ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                    .put(type.toByteArray()).putInt(1).putInt(12).putInt(0).putInt(0)
                    .put(lump.toByteArray().copyOf(8)).array())
            }
            wad("base.wad", "IWAD", "MAP01")
            wad("mod.wad", "PWAD", "MAP01")
            wad("free.wad", "PWAD", "PLAYPAL")
            java.util.zip.ZipOutputStream(File(root, "mod.pk3").outputStream()).use {
                it.putNextEntry(java.util.zip.ZipEntry("mod.txt"))
                it.write(1)
                it.closeEntry()
            }
            File(root, "patch.deh").writeText("patch")
            val playlist = File(root, "game.m3u")
            for (base in listOf("base.wad", "free.wad")) for (n in 1..32) {
                playlist.writeText((listOf(base) + List(n - 1) { "mod.wad" }).joinToString("\n"))
                requireDoomPlaylist(playlist)
                assertEquals(n, doomPlaylistReferences(playlist).size)
            }
            playlist.writeText("# comment\r\n base.wad \r\nmod.pk3\npatch.deh\n")
            requireDoomPlaylist(playlist)
            assertEquals(listOf("base.wad", "mod.pk3", "patch.deh"), doomPlaylistReferences(playlist))
            for (bad in listOf("../mod.wad", "/mod.wad", "C:/mod.wad", "x\\mod.wad", "x.m3u",
                "mod.ipk3", "game.exe", ".hidden.wad", "x//mod.wad", "missing.wad")) {
                playlist.writeText("base.wad\n$bad")
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
            for (bad in listOf("mod.wad", "mod.pk3\npatch.deh", "# empty",
                List(33) { "base.wad" }.joinToString("\n"))) {
                playlist.writeText(bad)
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
            File(root, "bad.wad").writeBytes("IWAD".toByteArray())
            playlist.writeText("base.wad\nbad.wad")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.wad").writeBytes(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .put("PWAD".toByteArray()).putInt(Int.MAX_VALUE).putInt(12).array())
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.pk3").writeText("not a zip")
            playlist.writeText("base.wad\nbad.pk3")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.pk3").writeBytes(byteArrayOf(0x50, 0x4b, 3, 4))
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            val badWad = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .put("IWAD".toByteArray()).putInt(1).putInt(12).putInt(100).putInt(1)
                .put("MAP01".toByteArray().copyOf(8)).array()
            File(root, "bad.wad").writeBytes(badWad)
            playlist.writeText("base.wad\nbad.wad")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            ByteBuffer.wrap(badWad).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 12).putInt(16, -1)
            File(root, "bad.wad").writeBytes(badWad)
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
        } finally { root.deleteRecursively() }
    }

    @Test fun localDoomPlaylistRejectsLateSizeChangesAndPrioritizesInterrupt() {
        val file = Files.createTempFile("doom-stat", ".m3u").toFile()
        class StatFile(val delta: Long = 0, val interrupt: Boolean = false) : File(file.path) {
            var queries = 0
            override fun length(): Long {
                val n = super.length()
                if (++queries == 2) {
                    if (interrupt) Thread.currentThread().interrupt()
                    return n + delta
                }
                return n
            }
        }
        try {
            file.writeText("base.wad\nmod.pk3")
            assertEquals(listOf("base.wad", "mod.pk3"), doomPlaylistReferences(StatFile()))
            for (delta in listOf(-1L, 1L)) {
                val error = assertThrows(IOException::class.java) {
                    doomPlaylistReferences(StatFile(delta))
                }
                assertFalse(error is DoomPlaylistFormatException)
                try {
                    assertThrows(java.io.InterruptedIOException::class.java) {
                        doomPlaylistReferences(StatFile(delta, true))
                    }
                    assertTrue(Thread.interrupted())
                } finally { Thread.interrupted() }
            }
        } finally { file.delete(); Thread.interrupted() }
    }

    @Test fun remoteDoomRechecksSizeAfterParsingBeforeReturningNames() {
        val raw = "base.wad\nmod.pk3".toByteArray()
        for (cancel in listOf(false, true)) {
            val media = object : SeekableMedia {
                var observations = 0
                override val size: Long
                    get() {
                        if (++observations == 3) {
                            if (cancel) Thread.currentThread().interrupt()
                            return raw.size.toLong() + 1
                        }
                        return raw.size.toLong()
                    }
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    raw.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                    return count
                }
                override fun close() = Unit
            }
            try {
                val error = assertThrows(IOException::class.java) { readDoomPlaylistReferences(media) }
                assertFalse(error is DoomPlaylistFormatException)
                assertEquals(cancel, error is java.io.InterruptedIOException)
                assertEquals(cancel, Thread.interrupted())
            } finally { Thread.interrupted() }
        }
    }

    @Test fun malformedRemotePlaylistIsNotAFormatErrorWhenSizeDrifts() {
        for (raw in listOf(ByteArray(0), "invalid.pk3".toByteArray(), byteArrayOf(0xc3.toByte(), 0x28))) {
            for (changed in listOf(false, true)) {
                val media = object : SeekableMedia {
                    var observations = 0
                    override val size: Long
                        get() {
                            val final = if (raw.isEmpty()) 2 else 3
                            return raw.size.toLong() + if (++observations == final && changed) 1 else 0
                        }
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        raw.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                        return count
                    }
                    override fun close() = Unit
                }
                val error = assertThrows(IOException::class.java) { readDoomPlaylistReferences(media) }
                assertEquals(!changed, error is DoomPlaylistFormatException)
                if (changed) assertTrue(error.suppressed.single() is DoomPlaylistFormatException)
            }
        }
    }

    @Test fun largeCommentAndBlankLinePlaylistsKeepExistingEntrySemantics() {
        val expected = listOf("base.wad", "mod.pk3", "mod.pk3")
        for (prefix in listOf("\n".repeat(250000), "# comment\r\n".repeat(20000), " \t\n".repeat(80000))) {
            assertEquals(expected, doomPlaylistReferences(
                (prefix + " base.wad\t\r\nmod.pk3\nmod.pk3\n").toByteArray()))
        }
        assertEquals(32, doomPlaylistReferences(List(32) { "base.wad" }.joinToString("\n").toByteArray()).size)
        assertThrows(DoomPlaylistFormatException::class.java) {
            doomPlaylistReferences(List(33) { "base.wad" }.joinToString("\n").toByteArray())
        }
        assertThrows(DoomPlaylistFormatException::class.java) {
            doomPlaylistReferences(("base.wad\n#" + "é".repeat(512)).toByteArray())
        }
    }

    @Test fun launchRejectsLinkedAndNonregularCompanionsWithoutRejectingStableRootAlias() {
        val root = Files.createTempDirectory("doom-entry-identity").toFile()
        try {
            val actual = File(root, "actual").apply { mkdir() }
            val wad = File(actual, "base.wad").apply {
                writeBytes(ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                    .put("IWAD".toByteArray()).putInt(1).putInt(12).putInt(0).putInt(0)
                    .put("MAP01".toByteArray().copyOf(8)).array())
            }
            val playlist = File(actual, "game.m3u").apply { writeText("base.wad") }
            val alias = File(root, "alias")
            Files.createSymbolicLink(alias.toPath(), actual.toPath())
            requireDoomPlaylist(File(alias, "game.m3u"))
            val linked = File(actual, "linked.wad")
            Files.createSymbolicLink(linked.toPath(), wad.toPath())
            playlist.writeText("base.wad\nlinked.wad")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(actual, "directory.deh").mkdir()
            playlist.writeText("base.wad\ndirectory.deh")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            Files.delete(linked.toPath())
            Files.delete(alias.toPath())
        } finally { root.deleteRecursively() }
    }
}
