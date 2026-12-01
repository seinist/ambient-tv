package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class GameArchiveOutputFailureTest {
    @Test fun partialOutputFailurePermanentlyInvalidatesEntry() {
        for (size in listOf(-1L, 1L, 8L)) {
            for (singleByte in listOf(false, true)) {
                for (crc in listOf(null, 0L)) {
                    val budget = GameArchiveExtractionBudget(16)
                    budget.beginEntry("broken", size, crc)
                    val written = ByteArrayOutputStream()
                    val broken = object : OutputStream() {
                        override fun write(value: Int) {
                            written.write(value)
                            throw IOException("partial write")
                        }
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            write(bytes[offset].toInt())
                        }
                    }
                    val bytes = byteArrayOf(42)
                    assertThrows(IOException::class.java) {
                        if (singleByte) budget.writeByte(broken, 42)
                        else budget.write(broken, bytes, 0, bytes.size)
                    }
                    assertArrayEquals(bytes, written.toByteArray())
                    assertThrows(GameArchiveException::class.java) { budget.writeByte(written, 42) }
                    assertThrows(GameArchiveException::class.java) { budget.write(written, bytes, 0, 1) }
                    assertThrows(GameArchiveException::class.java) { budget.finishEntry() }
                    assertArrayEquals(bytes, written.toByteArray())
                }
            }
        }
    }

    @Test fun rejectedPreflightWriteDoesNotPoisonValidOutput() {
        val budget = GameArchiveExtractionBudget(2)
        val bytes = byteArrayOf(1, 2)
        val crc = CRC32().apply { update(bytes) }.value
        val out = ByteArrayOutputStream()
        budget.beginEntry("valid", 2, crc)
        assertThrows(GameArchiveException::class.java) {
            budget.write(out, ByteArray(3), 0, 3)
        }
        budget.writeByte(out, 1)
        budget.write(out, bytes, 1, 1)
        budget.finishEntry()
        assertArrayEquals(bytes, out.toByteArray())
        budget.beginEntry("empty", 0, 0)
        budget.finishEntry()
    }
}
