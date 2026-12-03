package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException
import java.nio.ByteBuffer

class GameArchiveMediaReadTest {
    private class Source(var length: Long = 8) : SeekableMedia {
        var calls = 0
        var response = 2
        var onSize: () -> Unit = {}
        var onRead: () -> Unit = {}
        override val size: Long get() { onSize(); return length }
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            buffer.fill(42)
            onRead()
            return response
        }
        override fun close() = Unit
    }

    @Test fun observedLengthChangeNeverBecomesEofOrPublishedBytes() {
        for (replacement in listOf(0L, 7L, 9L, Long.MAX_VALUE)) {
            val source = Source()
            val channel = GameArchives.MediaChannel(source)
            val buffer = ByteBuffer.allocate(4)
            source.onRead = { source.length = replacement }
            assertThrows(GameArchiveException::class.java) { channel.read(buffer) }
            assertEquals(0, buffer.position())
            assertEquals(0L, channel.position())
            assertThrows(GameArchiveException::class.java) { channel.size() }
            val gzipSource = Source()
            val gzip = GameArchives.BoundedMediaInput(gzipSource, 8)
            gzipSource.length = replacement
            assertThrows(GameArchiveException::class.java) { gzip.read() }
            assertThrows(GameArchiveException::class.java) { gzip.available() }
            assertEquals(0, gzipSource.calls)
        }
    }

    @Test fun cancellationWinsOverAllDecoderCountsAndSizeChanges() {
        for (result in listOf(-1, 0, 1, 2, 5, Int.MAX_VALUE)) {
            val source = Source().apply { response = result; onRead = { Thread.currentThread().interrupt() } }
            val channel = GameArchives.MediaChannel(source)
            val target = ByteBuffer.allocate(4)
            try {
                assertThrows(InterruptedIOException::class.java) { channel.read(target) }
                assertEquals(0, target.position())
                assertEquals(0L, channel.position())
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
            val input = GameArchives.BoundedMediaInput(source, 8)
            val bytes = ByteArray(4)
            try {
                assertThrows(InterruptedIOException::class.java) { input.read(bytes) }
                assertArrayEquals(ByteArray(4), bytes)
            } finally { Thread.interrupted() }
            try {
                assertThrows(InterruptedIOException::class.java) { GameArchives.readExactField(source, 0, 4) }
            } finally { Thread.interrupted() }
        }
        val source = Source()
        val channel = GameArchives.MediaChannel(source)
        source.onSize = { Thread.currentThread().interrupt() }
        try {
            assertThrows(InterruptedIOException::class.java) { channel.read(ByteBuffer.allocate(1)) }
            assertEquals(0, source.calls)
        } finally { Thread.interrupted() }
    }

    @Test fun validShortReadsCursorEofAndBoundsRemainSupported() {
        val source = Source()
        val channel = GameArchives.MediaChannel(source)
        val buffer = ByteBuffer.allocate(4)
        assertEquals(2, channel.read(buffer))
        assertEquals(2L, channel.position())
        assertEquals(2, buffer.position())
        channel.position(8)
        assertEquals(-1, channel.read(buffer))
        channel.position(Long.MAX_VALUE)
        assertEquals(-1, channel.read(buffer))
        assertArrayEquals(ByteArray(4) { 42 }, GameArchives.readExactField(source, 0, 4))
        source.response = -1
        assertNull(GameArchives.readExactField(source, 0, 4))
        assertThrows(GameArchiveException::class.java) { GameArchives.MediaChannel(source).read(ByteBuffer.allocate(4)) }
        val bounded = GameArchives.BoundedMediaInput(Source(), 2)
        assertEquals(2, bounded.read(ByteArray(4)))
        assertEquals(1, bounded.available())
        assertThrows(GameArchiveException::class.java) { bounded.read() }
        assertThrows(GameArchiveException::class.java) { GameArchiveMediaSnapshot(Source(-1)) }
    }

    @Test fun oneSnapshotSurvivesAllReadersAndRejectsRecoveredLength() {
        val media = Source()
        assertThrows(GameArchiveException::class.java) {
            val _ = withArchiveMediaSnapshot(media) { source ->
                val channel = GameArchives.MediaChannel(source)
                media.onRead = { media.length = 9 }
                assertThrows(GameArchiveException::class.java) { channel.read(ByteBuffer.allocate(4)) }
                media.length = 8
                assertThrows(GameArchiveException::class.java) { GameArchives.BoundedMediaInput(source, 8).available() }
                channel.close()
                "cached metadata must not escape"
            }
        }
        assertThrows(GameArchiveException::class.java) {
            val _ = withArchiveMediaSnapshot(media) {
                media.length = 9
                "buffered result"
            }
        }
    }


    @Test fun realArchiveStagesDoNotPublishAfterSourceLengthChangesInProgressCallback() {
        val root = java.nio.file.Files.createTempDirectory("stage-source-length").toFile()
        val payload = ByteArray(4096) { it.toByte() }
        val zipBytes = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("game.gba"))
                zip.write(payload)
                zip.closeEntry()
            }
        }.toByteArray()
        val gzipBytes = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(payload) }
        }.toByteArray()
        val sevenFile = java.io.File(root, "fixture.7z")
        try {
            org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(sevenFile).use { seven ->
                seven.putArchiveEntry(org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry().apply {
                    name = "game.gba"
                    size = payload.size.toLong()
                })
                seven.write(payload)
                seven.closeArchiveEntry()
            }
            val archives = listOf("game.zip" to zipBytes, "game.gba.gz" to gzipBytes,
                "game.7z" to sevenFile.readBytes())
            for ((name, bytes) in archives) for (change in listOf(false, true)) {
                val content = java.io.File(root, "$name-$change")
                val media = object : SeekableMedia {
                    var reported = bytes.size.toLong()
                    override val size: Long get() = reported
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        if (position >= bytes.size) return -1
                        val n = minOf(count, bytes.size - position.toInt())
                        bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                        return n
                    }
                    override fun close() = Unit
                }
                val run = {
                    GameArchives.stageSingle(name, media, content, payload.size.toLong()) {
                        if (change) media.reported = bytes.size + 1L
                    }
                }
                if (change) {
                    assertThrows(java.io.IOException::class.java) { val _ = run() }
                    assertFalse(content.walkTopDown().any { it.isFile })
                } else {
                    val result = checkNotNull(run())
                    assertArrayEquals(payload, result.readBytes())
                    assertEquals(listOf(result), content.walkTopDown().filter { it.isFile }.toList())
                }
            }
        } finally { root.deleteRecursively() }
    }

}
