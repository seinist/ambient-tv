package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GameDiscDescriptorSnapshotTest {
    private class Source(val bytes: ByteArray, val chunk: Int, val invalid: Int? = null,
                         val interrupt: Boolean = false) : SeekableMedia {
        override val size get() = bytes.size.toLong()
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            assertTrue(count in 1..8192 && position >= 0 && position + count <= bytes.size)
            if (interrupt) Thread.currentThread().interrupt()
            if (invalid != null) return invalid
            val n = minOf(count, chunk)
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }

    @Test fun exactBoundedReadsAndMalformedCounts() {
        for (size in listOf(1, 31, 8191, 8192, 8193, 65537, 262144)) {
            val bytes = ByteArray(size) { (it * 31).toByte() }
            for (chunk in listOf(1, 31, 4096, 8192, 65536)) {
                assertArrayEquals(bytes, readSeekableDiscSnapshot(Source(bytes, chunk), size))
            }
            for (invalid in listOf(-2, -1, 0, 8193, Int.MAX_VALUE)) {
                assertThrows(IOException::class.java) {
                    readSeekableDiscSnapshot(Source(bytes, 8192, invalid), size)
                }
                try {
                    assertThrows(InterruptedIOException::class.java) {
                        readSeekableDiscSnapshot(Source(bytes, 8192, invalid, true), size)
                    }
                    assertTrue(Thread.interrupted())
                } finally { Thread.interrupted() }
            }
        }
    }

    @Test fun everyCooperativeCheckpointCanCancel() {
        val raw = ByteArray(33)
        var steps = 0
        readSeekableDiscSnapshot(Source(raw, 3), raw.size) { steps++ }
        for (cancelAt in 1..steps) {
            var calls = 0
            assertThrows(CancellationException::class.java) {
                readSeekableDiscSnapshot(Source(raw, 3), raw.size) {
                    if (++calls == cancelAt) throw CancellationException()
                }
            }
        }
    }

    @Test fun localSnapshotChecksSizeAfterParserAndPreservesCancellation() {
        val file = Files.createTempFile("disc-snapshot", ".cue").toFile()
        fun size(n: Long): Int {
            if (n !in 1..262144) throw IOException("Invalid test descriptor size")
            return n.toInt()
        }
        try {
            for (n in listOf(1, 8191, 8192, 8193, 262144)) {
                val raw = ByteArray(n) { (it * 17).toByte() }
                file.writeBytes(raw)
                assertArrayEquals(raw, readLocalDiscSnapshot(file, ::size) { it })
                assertThrows(IOException::class.java) {
                    readLocalDiscSnapshot(file, ::size) { file.appendBytes(byteArrayOf(1)) }
                }
                file.writeBytes(raw)
                assertThrows(InterruptedIOException::class.java) {
                    readLocalDiscSnapshot(file, ::size) { Thread.currentThread().interrupt() }
                }
                assertTrue(Thread.interrupted())
                for (delta in listOf(-1L, 1L)) {
                    val stat = object : File(file.path) {
                        var calls = 0
                        override fun length(): Long = super.length() + if (++calls == 2) delta else 0
                    }
                    assertThrows(IOException::class.java) {
                        readLocalDiscSnapshot(stat, ::size) { Unit }
                    }
                }
            }
        } finally { file.delete(); Thread.interrupted() }
    }

    @Test fun localSnapshotRejectsObservedSameLengthMutationAndAcceptsStableAlias() {
        val root = Files.createTempDirectory("disc-identity").toFile()
        val file = File(root, "game.cue").apply { writeText("track1") }
        val link = File(root, "alias.cue")
        try {
            Files.createSymbolicLink(link.toPath(), file.toPath())
            assertEquals("track1", readLocalDiscSnapshot(link, { it.toInt() }) { String(it) })
            val oldTime = Files.getLastModifiedTime(file.toPath())
            assertThrows(IOException::class.java) {
                readLocalDiscSnapshot(file, { it.toInt() }) {
                    file.writeText("track2")
                    Files.setLastModifiedTime(file.toPath(),
                        java.nio.file.attribute.FileTime.fromMillis(oldTime.toMillis() - 10_000))
                }
            }
            val replacement = File(root, "replacement").apply { writeText("track3") }
            Files.setLastModifiedTime(replacement.toPath(), Files.getLastModifiedTime(file.toPath()))
            val attrs = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
            val replacementAttrs = Files.readAttributes(replacement.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
            if (attrs.fileKey() != null && replacementAttrs.fileKey() != null) {
                assertThrows(IOException::class.java) {
                    readLocalDiscSnapshot(link, { it.toInt() }) {
                        Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun parserFailureIsAuthoritativeOnlyForUnchangedLocalSource() {
        val file = Files.createTempFile("disc-parse-failure", ".m3u").toFile()
        val invalid = DoomPlaylistFormatException("bad playlist")
        try {
            file.writeText("bad")
            assertSame(invalid, assertThrows(DoomPlaylistFormatException::class.java) {
                readLocalDiscSnapshot(file, { it.toInt() }) { throw invalid }
            })
            val error = assertThrows(IOException::class.java) {
                readLocalDiscSnapshot(file, { it.toInt() }) {
                    file.appendText("!")
                    throw invalid
                }
            }
            assertFalse(error is DoomPlaylistFormatException)
            assertTrue(error.suppressed.contains(invalid))
            file.delete()
            assertFalse(assertThrows(IOException::class.java) {
                doomPlaylistReferences(file)
            } is DoomPlaylistFormatException)
        } finally { file.delete() }
    }

    @Test fun wrappedBackendCancellationNeverRevalidatesOrPublishes() {
        for (stage in listOf("size", "read", "parse")) {
            var queries = 0
            val wrapped = IOException("wrapped", java.nio.channels.ClosedByInterruptException())
            val source = object : SeekableMedia {
                override val size: Long
                    get() {
                        queries++
                        if (stage == "size") throw wrapped
                        return 1L
                    }
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    if (stage == "read") throw wrapped
                    return 1
                }
                override fun close() = Unit
            }
            try {
                assertThrows(InterruptedIOException::class.java) {
                    if (stage == "parse") {
                        parseObservedDiscSnapshot({ queries++ }) { throw wrapped }
                    } else {
                        val size = observeDiscDescriptorSize(source)
                        readSeekableDiscSnapshot(source, size.toInt())
                    }
                }
                assertTrue(Thread.interrupted())
                assertEquals(if (stage == "parse") 0 else 1, queries)
            } finally { Thread.interrupted() }
        }
        val timeout = java.net.SocketTimeoutException("ordinary timeout")
        assertSame(timeout, assertThrows(java.net.SocketTimeoutException::class.java) {
            discDescriptorIo { throw timeout }
        })
    }
}
