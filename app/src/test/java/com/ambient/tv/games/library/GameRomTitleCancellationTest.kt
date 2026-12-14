package com.ambient.tv.games.library

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GameRomTitleCancellationTest {
    @Test fun cancellationAndInterruptionAreNeverInvalidHeaderFallbacks() {
        val formats = listOf("gb" to "game.gb", "gba" to "game.gba", "nds" to "game.nds",
            "snes" to "game.sfc", "megadrive" to "game.md", "n64" to "game.z64",
            "gamecube" to "game.iso", "wii" to "game.iso", "psp" to "game.pbp",
            "psp" to "game.iso", "psp" to "game.cso", "psp" to "game.zso")
        for ((system, filename) in formats) {
            for (failure in listOf(CancellationException("cancelled"), InterruptedException("interrupted"))) {
                var reads = 0
                val result = runCatching {
                    GameRomTitles.extract(system, filename) { _, _ -> reads++; throw failure }
                }
                assertSame(failure, result.exceptionOrNull())
                assertEquals(1, reads)
            }
            assertNull(GameRomTitles.extract(system, filename) { _, _ -> throw IOException("unreadable") })
            assertNull(GameRomTitles.extract(system, filename) { _, _ -> null })
        }
    }

    @Test fun threadInterruptionIsCheckedBeforeAndAfterReading() {
        for (interruptBeforeRead in listOf(false, true)) {
            var reads = 0
            try {
                if (interruptBeforeRead) Thread.currentThread().interrupt()
                val result = runCatching {
                    GameRomTitles.extract("megadrive", "game.md") { _, _ ->
                        reads++
                        Thread.currentThread().interrupt()
                        null
                    }
                }
                assertTrue(result.exceptionOrNull() is InterruptedException)
                assertEquals(if (interruptBeforeRead) 0 else 1, reads)
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        // A backend may fail with an ordinary IOException while the thread is interrupted.
        val failure = IOException("aborted transport")
        try {
            val result = runCatching {
                GameRomTitles.extract("gb", "game.gb") { _, _ ->
                    Thread.currentThread().interrupt()
                    throw failure
                }
            }
            assertTrue(result.exceptionOrNull() is InterruptedException)
            assertSame(failure, result.exceptionOrNull()?.cause)
        } finally { Thread.interrupted() }
    }

    @Test fun normalFallbackAndFatalErrorsRemainDistinct() {
        val title = ByteArray(16).apply { "TETRIS".toByteArray().copyInto(this) }
        assertEquals("TETRIS", GameRomTitles.extract("gb", "game.gb") { _, _ -> title })
        assertNull(GameRomTitles.extract("gb", "game.gb") { _, _ -> ByteArray(16) })
        val failure = AssertionError("unexpected failure")
        assertSame(failure, runCatching {
            GameRomTitles.extract("gb", "game.gb") { _, _ -> throw failure }
        }.exceptionOrNull())
    }
}
