package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.util.zip.CRC32

class GameArchiveExtractionBudgetTest {
    @Test fun validatesEachEntryBeforeWritingAndPreservesCumulativeBudget() {
        val budget = GameArchiveExtractionBudget(6)
        val out = ByteArrayOutputStream()
        val bytes = byteArrayOf(1, 2, 3)
        val crc = CRC32().apply { update(bytes) }.value
        budget.beginEntry("first", 3, crc)
        budget.write(out, bytes, 0, 2)
        assertThrows(GameArchiveException::class.java) { budget.write(out, bytes, 0, 2) }
        assertEquals(2, out.size())
        budget.writeByte(out, 3)
        budget.finishEntry()
        budget.beginEntry("empty", 0, 0)
        budget.finishEntry()
        assertThrows(GameArchiveException::class.java) { budget.beginEntry("oversized", 4, null) }
        budget.beginEntry("unknown", -1, crc)
        budget.write(out, bytes, 0, 3)
        assertThrows(GameArchiveException::class.java) { budget.writeByte(out, 0) }
        budget.finishEntry()
        assertArrayEquals(bytes + bytes, out.toByteArray())
    }

    @Test fun rejectsShortCorruptAndInterruptedEntries() {
        val out = ByteArrayOutputStream()
        val short = GameArchiveExtractionBudget(10)
        short.beginEntry("short", 2, null)
        short.writeByte(out, 1)
        assertThrows(GameArchiveException::class.java) { short.finishEntry() }
        val corrupt = GameArchiveExtractionBudget(10)
        corrupt.beginEntry("corrupt", 1, 0)
        corrupt.writeByte(out, 1)
        assertThrows(GameArchiveException::class.java) { corrupt.finishEntry() }
        val cancelled = GameArchiveExtractionBudget(10)
        cancelled.beginEntry("cancelled", 1, null)
        assertThrows(InterruptedIOException::class.java) {
            try {
                Thread.currentThread().interrupt()
                cancelled.writeByte(out, 1)
            } finally { Thread.interrupted() }
        }
        cancelled.writeByte(out, 1)
        cancelled.finishEntry()
    }

    @Test fun invalidCrcAndCancellationDuringWritePreserveAccounting() {
        val budget = GameArchiveExtractionBudget(2)
        for (invalid in listOf(Long.MIN_VALUE, -1L, 0x100000000L, Long.MAX_VALUE)) {
            assertThrows(GameArchiveException::class.java) { budget.beginEntry("invalid", 1, invalid) }
        }
        val bytes = byteArrayOf(1, 2)
        val crc = CRC32().apply { update(bytes) }.value
        budget.beginEntry("valid", 2, crc)
        val out = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                super.write(b, off, len)
                Thread.currentThread().interrupt()
            }
            override fun write(b: Int) {
                super.write(b)
                Thread.currentThread().interrupt()
            }
        }
        try {
            assertThrows(InterruptedIOException::class.java) { budget.write(out, bytes, 0, 1) }
        } finally { Thread.interrupted() }
        try {
            assertThrows(InterruptedIOException::class.java) { budget.writeByte(out, 2) }
        } finally { Thread.interrupted() }
        budget.finishEntry()
        assertArrayEquals(bytes, out.toByteArray())
        assertThrows(GameArchiveException::class.java) { budget.beginEntry("extra", 1, null) }
    }

}
