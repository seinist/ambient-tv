package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Test

class GameRomCopyConsistencyTest {
    private class Source(val initial: Long, val final: Long, val bytes: Int = 17) : SeekableMedia {
        var stats = 0
        var reads = 0
        var end = 0L
        var onFinal: () -> Unit = {}
        override val size: Long get() = if (++stats == 1) initial else { onFinal(); final }
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            reads++
            end = maxOf(end, position + count)
            if (position >= bytes) return -1
            return minOf(count, 3, bytes - position.toInt()).also { n ->
                repeat(n) { buffer[it] = (position + it).toByte() }
            }
        }
        override fun close() = Unit
    }

    @Test fun finalObservedSizeMustAgreeWithoutExtraKnownRomRead() {
        for (exact in listOf(false, true)) for (initial in listOf(-1L, 0L, 17L)) {
            if (exact && initial == 0L) continue
            for (final in listOf(-1L, 0L, 16L, 17L, 18L)) {
                val source = Source(initial, final)
                val out = ByteArrayOutputStream()
                val accepted = if (initial > 0) final == 17L else final <= 0L || final == 17L
                val run = { copyGameMedia(source, 17, 17, exact, out, {}, {}) }
                if (accepted) assertEquals(17L, run()) else assertThrows(IOException::class.java) { val _ = run() }
                assertEquals(2, source.stats)
                assertArrayEquals(ByteArray(17) { it.toByte() }, out.toByteArray())
                assertEquals(if (!exact && initial > 0) 17L else 18L, source.end)
                assertEquals(if (!exact && initial > 0) 6 else 7, source.reads)
            }
        }
    }

    @Test fun finalSizeCancellationWinsOverMismatch() {
        val source = Source(17, 18).apply { onFinal = { Thread.currentThread().interrupt() } }
        try {
            assertThrows(InterruptedIOException::class.java) {
                copyGameMedia(source, 17, 17, false, ByteArrayOutputStream(), {}, {})
            }
        } finally { Thread.interrupted() }
    }

    @Test fun stageRequiresSuccessfulOutputCloseAndCannotBeReused() {
        val root = Files.createTempDirectory("rom-stage-lifecycle").toFile()
        try {
            val target = File(root, "game.bin")
            GameRomStageDestination(target, ".test-").use { stage ->
                assertThrows(IllegalStateException::class.java) { stage.seal(0) }
                val output = stage.openOutput()
                assertThrows(IllegalStateException::class.java) { stage.openOutput() }
                assertThrows(IllegalStateException::class.java) { stage.seal(0) }
                output.write(byteArrayOf(1, 2, 3))
                output.close()
                output.close()
                assertThrows(IllegalStateException::class.java) { output.write(4) }
                stage.seal(3)
                stage.publish()
                assertThrows(IllegalStateException::class.java) { stage.publish() }
                assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
            }
            val stage = GameRomStageDestination(target, ".test-")
            val output = stage.openOutput()
            output.write(7)
            stage.close()
            stage.close()
            assertThrows(IllegalStateException::class.java) { output.write(8) }
            assertThrows(IllegalStateException::class.java) { stage.openOutput() }
            assertEquals(listOf(target), root.listFiles()!!.toList())
        } finally { root.deleteRecursively() }
    }

    @Test fun destinationChangesNeverOverwriteNewerFile() {
        for (existing in listOf(false, true)) for (beforeSeal in listOf(false, true)) {
            val root = Files.createTempDirectory("rom-target-change").toFile()
            try {
                val target = File(root, "game.bin")
                if (existing) target.writeBytes(byteArrayOf(1))
                GameRomStageDestination(target, ".test-").use { stage ->
                    stage.openOutput().use { it.write(2) }
                    if (!beforeSeal) stage.seal(1)
                    val original = if (existing) Files.getLastModifiedTime(target.toPath()).toMillis() else 0L
                    target.writeBytes(byteArrayOf(3, 4))
                    Files.setLastModifiedTime(target.toPath(), FileTime.fromMillis(original + 10000))
                    assertThrows(IOException::class.java) { if (beforeSeal) stage.seal(1) else stage.publish() }
                    assertThrows(IllegalStateException::class.java) { stage.publish() }
                }
                assertArrayEquals(byteArrayOf(3, 4), target.readBytes())
                assertEquals(listOf(target), root.listFiles()!!.toList())
            } finally { root.deleteRecursively() }
        }
    }
}
