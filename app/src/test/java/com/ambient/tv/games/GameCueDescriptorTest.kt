package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class GameCueDescriptorTest {
    @Test fun malformedFileDirectivesAreNotSilentlyDropped() {
        for (whitespace in listOf(" ", "\t", "  ", " \t ")) for (newline in listOf("\n", "\r\n", "\r")) {
            val valid = "REM FILE example" + newline + "fIlE" + whitespace +
                "\"Game (Track 1).bin\"" + whitespace + "BINARY" + newline + "FILE track2.bin WAVE"
            assertEquals(listOf("Game (Track 1).bin", "track2.bin"), parseCueTrackNames(valid))
            assertEquals(listOf("Game (Track 1).bin"), parseCueTrackNames("FILE Game (Track 1).bin BINARY"))
            for (bad in listOf("FILE", "FILE \"bad.bin", "FILE \"bad.bin\"", "FILE \"bad.bin\"BINARY",
                "FILE \"bad.bin\" BINARY extra", "FILE bad.bin", "FILE \"\" BINARY", "FILE bad\"name BINARY")) {
                assertThrows(IOException::class.java) { parseCueTrackNames(valid + newline + bad) }
            }
        }
        assertEquals(listOf("a.bin", "b.bin"), parseCueTrackNames("\uFEFFFILE a.bin BINARY\nFILE b.bin BINARY"))
        assertThrows(IOException::class.java) { parseCueTrackNames("REM nothing") }
        assertThrows(IOException::class.java) {
            parseCueTrackNames((1..513).joinToString("\n") { "FILE $it.bin BINARY" })
        }
    }

    @Test fun descriptorRejectsLateSizeChangesAndPrioritizesCancellation() {
        val file = Files.createTempFile("cue-stat-test", ".cue").toFile()
        class StatFile(val change: Long = 0, val interruptAt: Int = 0) : java.io.File(file.path) {
            var calls = 0
            override fun length(): Long {
                calls++
                if (calls == interruptAt) Thread.currentThread().interrupt()
                return super.length() + if (calls > 1) change else 0
            }
        }
        try {
            for (size in listOf(1, 8191, 8192, 8193, 262144)) {
                val text = "x".repeat(size)
                file.writeText(text)
                val normal = StatFile()
                assertEquals(text, readDiscDescriptorText(normal))
                assertEquals(2, normal.calls)
                for (delta in listOf(-1L, 1L)) {
                    val changed = StatFile(change = delta)
                    assertThrows(IOException::class.java) { readDiscDescriptorText(changed) }
                    assertEquals(2, changed.calls)
                }
                for (at in 1..2) {
                    val cancelled = StatFile(interruptAt = at)
                    assertThrows(java.io.InterruptedIOException::class.java) { readDiscDescriptorText(cancelled) }
                    assertTrue(Thread.interrupted())
                    assertEquals(at, cancelled.calls)
                }
                val preCancelled = StatFile()
                Thread.currentThread().interrupt()
                assertThrows(java.io.InterruptedIOException::class.java) { readDiscDescriptorText(preCancelled) }
                assertTrue(Thread.interrupted())
                assertEquals(0, preCancelled.calls)
            }
        } finally {
            Thread.interrupted()
            file.delete()
        }
    }

    @Test fun deleteControlCharacterIsNotAcceptedInFileNameOrType() {
        for (directive in listOf("FILE \"x\u007fy.bin\" BINARY", "FILE x\u007fy.bin BINARY", "FILE good.bin BI\u007fNARY")) {
            assertThrows(IOException::class.java) { parseCueTrackNames(directive) }
        }
        assertEquals(listOf("ä.bin", "Game (Track 2).bin"),
            parseCueTrackNames("FILE ä.bin BINARY\nFILE \"Game (Track 2).bin\" BINARY"))
    }

    @Test fun descriptorReadsAreBoundedStrictAndInterruptible() {
        val file = Files.createTempFile("cue-test", ".cue").toFile()
        try {
            for (size in listOf(1, 255, 4096, 262144)) {
                file.writeText("x".repeat(size))
                assertEquals(size, readDiscDescriptorText(file).length)
            }
            file.writeText("")
            assertThrows(IOException::class.java) { readDiscDescriptorText(file) }
            file.writeText("x".repeat(262145))
            assertThrows(IOException::class.java) { readDiscDescriptorText(file) }
            file.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
            assertThrows(IOException::class.java) { readDiscDescriptorText(file) }
            file.writeText("FILE \"x\u0000y\" BINARY")
            assertThrows(IOException::class.java) { readDiscDescriptorText(file) }
            file.writeText("FILE \"ä.bin\" BINARY")
            assertEquals(listOf("ä.bin"), parseCueTrackNames(readDiscDescriptorText(file)))
            try {
                Thread.currentThread().interrupt()
                assertThrows(java.io.InterruptedIOException::class.java) { readDiscDescriptorText(file) }
            } finally { Thread.interrupted() }
        } finally { file.delete() }
    }
}
