package com.ambient.tv.games.metadata

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class GameNameDatabaseDownloadTest {
    @Test fun onlyFullHttp200ResponsesAreAccepted() {
        for (status in 100..599) for (range in listOf(false, true)) {
            if (status == 200 && !range) validateNameDatabaseResponse(status, range)
            else assertEquals(GameMetadataFailure.INVALID_RESPONSE,
                assertThrows(GameMetadataProviderException::class.java) {
                    validateNameDatabaseResponse(status, range)
                }.kind)
        }
    }

    @Test fun exactLengthAndUnknownLengthAreBoundedBeforeWriting() {
        val content = ByteArray(97) { it.toByte() }
        for (limit in 1..100) for (length in listOf(-1L, 0L, 96L, 97L, 98L, 101L)) {
            val out = ByteArrayOutputStream()
            val source = object : InputStream() {
                var consumed = 0
                override fun read(): Int =
                    if (consumed == content.size) -1 else content[consumed++].toInt() and 255
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val remaining = (if (length < 0) limit.toLong() else length) - consumed
                    assertTrue(len.toLong() <= remaining + 1)
                    if (consumed == content.size) return -1
                    val count = minOf(len, 7, content.size - consumed)
                    content.copyInto(b, off, consumed, consumed + count)
                    consumed += count
                    return count
                }
            }
            if (limit >= content.size && (length == -1L || length == content.size.toLong())) {
                assertEquals(97L, copyCompleteNameDatabase(source, out, length, limit.toLong()))
                assertArrayEquals(content, out.toByteArray())
            } else {
                assertEquals(GameMetadataFailure.INVALID_RESPONSE,
                    assertThrows(GameMetadataProviderException::class.java) {
                        copyCompleteNameDatabase(source, out, length, limit.toLong())
                    }.kind)
                assertTrue(out.size() <= limit)
            }
        }
        for (result in listOf(-2, 0, Int.MAX_VALUE)) {
            val broken = object : InputStream() {
                override fun read(): Int = result
                override fun read(b: ByteArray, off: Int, len: Int): Int = result
            }
            assertThrows(GameMetadataProviderException::class.java) {
                copyCompleteNameDatabase(broken, ByteArrayOutputStream(), -1, 128)
            }
        }
    }

    @Test fun stagingPreservesPreviousFileUntilFullClosedDownloadSucceeds() = runBlocking {
        val directory = Files.createTempDirectory("game-dat-download").toFile()
        try {
            val target = File(directory, "catalog.dat").apply { writeText("old") }
            val failure = runCatching {
                stageNameDatabase(target) { output ->
                    output.write("partial".toByteArray())
                    assertEquals("old", target.readText())
                    throw IOException("network disconnected")
                }
            }
            assertTrue(failure.isFailure)
            assertEquals("old", target.readText())
            assertEquals(listOf("catalog.dat"), directory.list()!!.toList())
            assertTrue(stageNameDatabase(target) { output ->
                output.write("complete".toByteArray())
                assertEquals("old", target.readText())
                true
            })
            assertEquals("complete", target.readText())
            assertEquals(listOf("catalog.dat"), directory.list()!!.toList())
            assertFalse(stageNameDatabase(target) { false })
            assertFalse(target.exists())
            assertTrue(directory.list()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun cancelledDownloadCannotRecreateStagingFileFromRetainedOutput() = runBlocking {
        val directory = Files.createTempDirectory("game-dat-cancel").toFile()
        try {
            val target = File(directory, "catalog.dat").apply { writeText("old") }
            val entered = CompletableDeferred<OutputStream>()
            val job = launch {
                stageNameDatabase(target) { output ->
                    output.write("partial".toByteArray())
                    entered.complete(output)
                    awaitCancellation()
                }
            }
            val output = withTimeout(5_000) { entered.await() }
            withTimeout(5_000) { job.cancelAndJoin() }
            assertThrows(IOException::class.java) { output.write(1) }
            assertEquals("old", target.readText())
            assertEquals(listOf("catalog.dat"), directory.list()!!.toList())
        } finally { directory.deleteRecursively() }
    }
}
