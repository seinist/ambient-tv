package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameEngineCopyIntegrationTest {
    private class Source(
        val bytes: ByteArray, override val size: Long, val chunk: Int,
        val failClose: Boolean = false,
    ) : SeekableMedia {
        var closed = false
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            check(!closed)
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() {
            closed = true
            if (failClose) throw IOException("source close failed")
        }
    }

    private suspend fun stage(source: Source, expected: Long, budget: Long, target: File,
                              active: () -> Unit = {}): Long =
        publishGameCopy(target, active) { output ->
            source.use { copyGameMedia(it, expected, budget, true, output, active, {}) }
        }

    @Test fun exactCompanionsConsumeTheRemainingBudgetWithoutPublishingAnOversizedAsset() {
        runBlocking {
            val root = Files.createTempDirectory("engine-copy-budget").toFile()
            try {
                for (chunk in 1..16) {
                    val budget = 63L
                    var copied = 0L
                    for ((index, size) in listOf(0, 17, 46).withIndex()) {
                        val bytes = ByteArray(size) { (it + index).toByte() }
                        val source = Source(bytes, size.toLong(), chunk)
                        val target = File(root, "asset$index.pak")
                        copied += stage(source, size.toLong(), budget - copied, target)
                        assertTrue(source.closed)
                        assertArrayEquals(bytes, target.readBytes())
                        assertTrue(copied <= budget)
                    }
                    assertEquals(budget, copied)
                    val extra = File(root, "extra.pak")
                    val source = Source(byteArrayOf(1), 1, chunk)
                    assertTrue(runCatching { stage(source, 1, budget - copied, extra) }.exceptionOrNull() is IOException)
                    assertTrue(source.closed)
                    assertFalse(extra.exists())
                    assertEquals(3, root.listFiles()!!.size)
                }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun aChangedOrAbortedLaterCompanionNeverReplacesThePreviousCopy() {
        runBlocking {
            val root = Files.createTempDirectory("engine-copy-abort").toFile()
            try {
                val first = File(root, "pak0.pak")
                val second = File(root, "pak1.pak")
                val original = byteArrayOf(9, 8, 7)
                val bytes = ByteArray(32) { it.toByte() }
                assertEquals(32L, stage(Source(bytes, 32, 8), 32, 64, first))
                for (chunk in 1..16) for (fault in 0..5) {
                    second.writeBytes(original)
                    val source = when (fault) {
                        0 -> Source(bytes + byteArrayOf(1), 32, chunk)
                        1 -> Source(bytes.copyOf(31), 32, chunk)
                        2 -> Source(bytes, 33, chunk)
                        3 -> Source(bytes, 32, chunk, failClose = true)
                        else -> Source(bytes, 32, chunk)
                    }
                    var checks = 0
                    val result = runCatching {
                        stage(source, 32, if (fault == 4) 31 else 32, second) {
                            if (fault == 5 && ++checks == 3) throw CancellationException("cancelled")
                        }
                    }
                    assertTrue(if (fault == 5) result.exceptionOrNull() is CancellationException
                        else result.exceptionOrNull() is IOException)
                    assertTrue(source.closed)
                    assertArrayEquals(original, second.readBytes())
                    assertArrayEquals(bytes, first.readBytes())
                    assertEquals(setOf(first, second), root.listFiles()!!.toSet())
                }
            } finally { root.deleteRecursively() }
        }
    }
}
