package com.ambient.tv.games.metadata

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import org.junit.Test

class GameArtworkDownloadTest {
    @Test fun completeResponseAndBoundedCopy() {
        fun invalid(f: () -> Unit) { check(runCatching(f).exceptionOrNull() is GameMetadataProviderException) }
        for (status in listOf(200, 201, 204, 206)) for (range in listOf(false, true)) for (image in listOf(false, true)) {
            if (status == 200 && !range && image) validateArtworkResponse(status, range, image)
            else invalid { validateArtworkResponse(status, range, image) }
        }
        val rng = Random(594)
        repeat(2000) {
            val size = rng.nextInt(0, 512)
            val body = rng.nextBytes(size)
            val limit = rng.nextInt(1, 512).toLong()
            val declared = listOf(-1L, size.toLong(), (size + 1).toLong(), (size - 1).toLong(), -2L).random(rng)
            val output = ByteArrayOutputStream()
            var read = 0
            val input = object : ByteArrayInputStream(body) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, minOf(len, rng.nextInt(1, 20)))
                    if (n > 0) read += n
                    return n
                }
            }
            val result = runCatching { copyCompleteArtwork(input, output, declared, limit) {} }
            val valid = size > 0 && size <= limit && (declared == -1L || declared == size.toLong())
            check(result.isSuccess == valid)
            if (valid) {
                check(result.getOrThrow() == size.toLong())
                check(output.toByteArray().contentEquals(body))
            }
            if (declared in 1..limit || declared == -1L)
                check(read <= (if (declared == -1L) limit else declared) + 1)
        }
        for (n in listOf(0, -2, 100)) invalid {
            copyCompleteArtwork(object : InputStream() {
                override fun read() = n
                override fun read(b: ByteArray, off: Int, len: Int) = n
            }, ByteArrayOutputStream(), -1, 4) {}
        }
    }

    @Test fun cancellationWinsAfterReadWriteAndEof() {
        for (where in listOf("read", "write", "eof")) {
            var cancelled = false
            val input = object : ByteArrayInputStream(byteArrayOf(1)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (where == "read" && n > 0 || where == "eof" && n == -1) cancelled = true
                    return n
                }
            }
            val output = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    super.write(b, off, len)
                    if (where == "write") cancelled = true
                }
            }
            check(runCatching { copyCompleteArtwork(input, output, 1, 4) {
                if (cancelled) throw kotlinx.coroutines.CancellationException("cancelled")
            } }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            if (where == "read") check(output.size() == 0)
        }
    }

    @Test fun stagedDownloadLifecycle() = runBlocking {
        val dir = Files.createTempDirectory("art-download-test").toFile()
        try {
            val dest = File(dir, "art").apply { writeText("old") }
            val target = GameArtworkDownloadTarget(dest, 16)
            check(!target.download { out, _ -> out.write(1); false })
            check(dest.readText() == "old")
            check(target.download { out, _ -> out.write("new".toByteArray()); true })
            check(dest.readText() == "new")
            target.discardDestination()
            check(dest.readText() == "new")
            val fail = GameArtworkDownloadTarget(dest, 16)
            check(!fail.download { _, _ -> false })
            fail.discardDestination()
            check(!dest.exists())
            val cancel = GameArtworkDownloadTarget(dest, 16)
            val started = CompletableDeferred<OutputStream>()
            val job = launch { cancel.download { out, _ -> started.complete(out); awaitCancellation() } }
            val stream = started.await()
            job.cancelAndJoin()
            check(runCatching { stream.write(1) }.isFailure)
            check(!dest.exists())
            check(dir.listFiles()!!.isEmpty())
            val oversized = GameArtworkDownloadTarget(dest, 2)
            check(runCatching { oversized.download { out, _ -> out.write(ByteArray(3)); true } }.isFailure)
            check(!dest.exists())
            check(dir.listFiles()!!.isEmpty())
            val changed = GameArtworkDownloadTarget(dest, 16)
            dest.writeText("replacement")
            check(runCatching { changed.download { _, _ -> true } }.isFailure)
            changed.discardDestination()
            check(dest.readText() == "replacement")
            val link = File(dir, "link")
            Files.createSymbolicLink(link.toPath(), dest.toPath())
            check(runCatching { GameArtworkDownloadTarget(link, 16) }.isFailure)
            val nested = File(dir, "nested").apply { mkdir() }
            val moved = File(dir, "moved")
            val p = File(nested, "art")
            val rename = GameArtworkDownloadTarget(p, 16)
            check(runCatching {
                rename.download { out, _ ->
                    out.write(1)
                    check(nested.renameTo(moved))
                    nested.mkdir()
                    File(nested, "art").writeText("replacement")
                    true
                }
            }.isFailure)
            rename.discardDestination()
            check(File(nested, "art").readText() == "replacement")
        } finally { dir.deleteRecursively() }
    }
}
