package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class GameCoreLocalMetadataTest {
    private fun withDirectory(run: (File) -> Unit) {
        val root = Files.createTempDirectory("core-metadata-test").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }

    @Test fun byteBudgetAndFailurePreservePreviousSnapshot() = withDirectory { root ->
        val file = File(root, "options.json")
        val original = "é".repeat(4097)
        writeCoreLocalMetadata(file, original, 8194)
        assertEquals(original, readCoreLocalMetadata(file, 8194))
        assertTrue(runCatching { readCoreLocalMetadata(file, 8193) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { writeCoreLocalMetadata(file, original + "x", 8194) }.exceptionOrNull() is IOException)
        assertEquals(original, readCoreLocalMetadata(file, 8194))
        assertEquals(listOf(file), root.listFiles()!!.toList())
        val blocked = File(root, "blocked").apply { mkdir(); File(this, "keep").writeText("keep") }
        assertTrue(runCatching { writeCoreLocalMetadata(blocked, "new", 10) }.isFailure)
        assertEquals("keep", File(blocked, "keep").readText())
        assertFalse(root.listFiles()!!.any { it.name.startsWith("core-metadata-") })
    }

    @Test fun concurrentReadersSeeOnlyCompleteSnapshots() = withDirectory { root ->
        val file = File(root, "options.json")
        val a = "a".repeat(8193)
        val b = "é".repeat(8193)
        writeCoreLocalMetadata(file, a, 20000)
        val failure = AtomicReference<Throwable?>()
        val writer = thread {
            try { repeat(100) { writeCoreLocalMetadata(file, if (it % 2 == 0) b else a, 20000) } }
            catch (error: Throwable) { failure.set(error) }
        }
        try {
            repeat(200) {
                val value = readCoreLocalMetadata(file, 20000)
                assertTrue(value == a || value == b)
            }
        } finally { writer.join() }
        assertNull(failure.get())
        assertEquals(listOf(file), root.listFiles()!!.toList())
    }

    @Test fun stagedOriginUsesUtf8ByteBudget() {
        for (text in listOf("a", "é", "☃", "😀", "")) {
            val expected = text.toByteArray(Charsets.UTF_8)
            for (limit in 1..8) {
                val result = runCatching { encodeCoreLocalMetadata(text, limit) }
                if (expected.size <= limit) assertArrayEquals(expected, result.getOrThrow())
                else assertTrue(result.exceptionOrNull() is IOException)
            }
        }
    }

    @Test fun malformedUnicodeIsRejectedWithoutReplacingThePreviousSnapshot() = withDirectory { root ->
        val file = File(root, "options.json")
        val valid = "é☃😀\uFFFD"
        writeCoreLocalMetadata(file, valid, 64)
        for (invalid in listOf("\uD800", "\uDC00", "x\uDFFF", "\uD800x")) {
            assertThrows(IOException::class.java) { encodeCoreLocalMetadata(invalid, 64) }
            assertThrows(IOException::class.java) { writeCoreLocalMetadata(file, invalid, 64) }
            assertEquals(valid, readCoreLocalMetadata(file, 64))
        }
        for (bytes in listOf(
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xC0.toByte(), 0xAF.toByte()),
            byteArrayOf(0xE2.toByte(), 0x82.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
        )) {
            file.writeBytes(bytes)
            assertThrows(IOException::class.java) { readCoreLocalMetadata(file, 64) }
        }
        writeCoreLocalMetadata(file, valid, 64)
        assertEquals(valid, readCoreLocalMetadata(file, 64))
        assertEquals(listOf(file), root.listFiles()!!.toList())
    }

    @Test fun interruptedOperationsPreservePreviousSnapshot() = withDirectory { root ->
        val file = File(root, "options.json")
        val original = "é".repeat(8193)
        writeCoreLocalMetadata(file, original, 20000)
        fun interrupted(action: () -> Unit) {
            Thread.currentThread().interrupt()
            try {
                assertThrows(java.io.InterruptedIOException::class.java) { action() }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        interrupted { readCoreLocalMetadata(file, 20000) }
        interrupted { encodeCoreLocalMetadata(original, 20000) }
        interrupted { writeCoreLocalMetadata(file, "changed", 20000) }
        assertEquals(original, readCoreLocalMetadata(file, 20000))
        assertEquals(listOf(file), root.listFiles()!!.toList())
        val missing = File(root, "absent/new.json")
        interrupted { writeCoreLocalMetadata(missing, "new", 64) }
        assertFalse(missing.parentFile!!.exists())
    }

    @Test fun observedFileSizeBoundsActualReads() {
        for (size in 0..64) for (actual in 0..66) for (chunk in listOf(1, 7, 8192)) {
            val bytes = ByteArray(actual) { it.toByte() }
            var consumed = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Unexpected single-byte read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    assertTrue(len in 1..(size - consumed + 1))
                    if (consumed == actual) return -1
                    val n = minOf(len, chunk, actual - consumed)
                    bytes.copyInto(b, off, consumed, consumed + n)
                    consumed += n
                    return n
                }
            }
            if (size == actual) assertArrayEquals(bytes, readCoreLocalMetadataBytes(stream, size))
            else assertThrows(IOException::class.java) { readCoreLocalMetadataBytes(stream, size) }
            assertEquals(minOf(actual, size + 1), consumed)
        }
    }

    @Test fun symbolicLinkIsNotReadAsLocalMetadata() = withDirectory { root ->
        val target = File(root, "target").apply { writeText("data") }
        val link = File(root, "link")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertTrue(runCatching { readCoreLocalMetadata(link, 64) }.exceptionOrNull() is IOException)
    }

    @Test fun stageVerificationHandlesShortReadsAndRejectsChangedBytesOrLength() {
        for (size in listOf(0, 1, 7, 8191, 8192, 8193, 65536)) {
            val expected = ByteArray(size) { (it * 31).toByte() }
            for (chunk in listOf(1, 3, 8192)) {
                fun stream(bytes: ByteArray) = object : java.io.ByteArrayInputStream(bytes) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        check(len in 1..8192)
                        return super.read(b, off, minOf(chunk, len))
                    }
                }
                verifyCoreLocalMetadataBytes(stream(expected), expected)
                assertThrows(IOException::class.java) {
                    verifyCoreLocalMetadataBytes(stream(expected + byteArrayOf(0)), expected)
                }
                if (size > 0) {
                    assertThrows(IOException::class.java) {
                        verifyCoreLocalMetadataBytes(stream(expected.copyOf(size - 1)), expected)
                    }
                    for (index in setOf(0, size / 2, size - 1)) {
                        val changed = expected.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
                        assertThrows(IOException::class.java) {
                            verifyCoreLocalMetadataBytes(stream(changed), expected)
                        }
                    }
                }
            }
        }
    }

    @Test fun stageVerificationRejectsInvalidCountsAndPropagatesInterruptAfterRead() {
        for (count in listOf(-2, 0, 2)) {
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("unexpected")
                override fun read(b: ByteArray, off: Int, len: Int) = count
            }
            assertThrows(IOException::class.java) { verifyCoreLocalMetadataBytes(stream, byteArrayOf(1)) }
        }
        for (expected in listOf(byteArrayOf(), byteArrayOf(1))) {
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("unexpected")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    Thread.currentThread().interrupt()
                    return -1
                }
            }
            try {
                assertThrows(java.io.InterruptedIOException::class.java) {
                    verifyCoreLocalMetadataBytes(stream, expected)
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
    }

    @Test fun metadataWriterRejectsNonregularTargetAndDirectParentAlias() = withDirectory { root ->
        val real = File(root, "real").apply { mkdir() }
        val external = File(real, "external.json").apply { writeText("original") }
        val link = File(real, "link.json")
        Files.createSymbolicLink(link.toPath(), external.toPath())
        assertThrows(IOException::class.java) { writeCoreLocalMetadata(link, "changed", 64) }
        assertTrue(Files.isSymbolicLink(link.toPath()))
        val parentAlias = File(root, "alias")
        Files.createSymbolicLink(parentAlias.toPath(), real.toPath())
        assertThrows(IOException::class.java) { writeCoreLocalMetadata(File(parentAlias, external.name), "changed", 64) }
        assertThrows(IOException::class.java) { readCoreLocalMetadata(File(parentAlias, external.name), 64) }
        assertEquals("original", external.readText())
        assertFalse(real.listFiles()!!.any { it.name.startsWith("core-metadata-") })
    }

    @Test fun concurrentWritersKeepCompleteSnapshotsAndDoNotLeakStages() = withDirectory { root ->
        val target = File(root, "options.json")
        val values = (0..5).map { n -> "$n:" + "é☃😀".repeat(8193) }
        writeCoreLocalMetadata(target, values[0], 128 * 1024)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val writers = values.drop(1).map { value ->
            thread {
                try { repeat(16) { writeCoreLocalMetadata(target, value, 128 * 1024) } }
                catch (error: Throwable) { failures.add(error) }
            }
        }
        try {
            repeat(200) { assertTrue(readCoreLocalMetadata(target, 128 * 1024) in values) }
        } finally { writers.forEach { it.join() } }
        assertTrue(failures.isEmpty())
        assertTrue(readCoreLocalMetadata(target, 128 * 1024) in values)
        assertEquals(listOf(target), root.listFiles()!!.toList())
    }
}
