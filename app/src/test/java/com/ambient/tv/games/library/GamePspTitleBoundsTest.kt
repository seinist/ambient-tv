package com.ambient.tv.games.library

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class GamePspTitleBoundsTest {
    private fun sfo(): ByteArray = ByteArray(256).apply {
        val b = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        "PSF".toByteArray().copyInto(this, 1)
        b.putInt(8, 36); b.putInt(12, 64); b.putInt(16, 1)
        b.putShort(20, 0); b.putShort(22, 0x0204.toShort())
        b.putInt(24, 16); b.putInt(28, 16); b.putInt(32, 0)
        "TITLE".toByteArray().copyInto(this, 36)
        "Portable Game".toByteArray().copyInto(this, 64)
    }

    private fun title(sfo: ByteArray, start: Int = 40, end: Int = start + sfo.size,
                      returnedBytes: Int = sfo.size): String? {
        val header = ByteArray(40)
        "PBP".toByteArray().copyInto(header, 1)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(8, start); putInt(12, end)
        }
        return GameRomTitles.extract("psp", "game.pbp") { offset, count ->
            if (offset == 0L && count == 40) header
            else if (offset == start.toLong()) sfo.copyOf(returnedBytes)
            else null
        }
    }

    @Test fun pbpSectionMustFollowHeaderAndReturnExactlyTheRequestedBytes() {
        val data = sfo()
        assertEquals("Portable Game", title(data))
        for (start in 1 until 40) assertNull(title(data, start))
        assertNull(title(data, end = 40))
        assertNull(title(data, end = 39))
        assertNull(title(data, end = 40 + 1024 * 1024 + 1))
        for (length in 0..257) {
            if (length == data.size) assertEquals("Portable Game", title(data, returnedBytes = length))
            else assertNull(title(data, returnedBytes = length))
        }
    }

    @Test fun sfoTablesMustNotOverlapOrPointOutsideTheReadWindow() {
        for (keyOffset in 0..35) {
            val data = sfo()
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(8, keyOffset)
            assertNull(title(data))
        }
        for (offset in listOf(-1, 0, 20, 35, 36, 256, Int.MAX_VALUE)) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(12, offset)
            assertNull(title(data))
        }
        for (count in listOf(-1, 0, 2, 512, 513, Int.MAX_VALUE)) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(16, count)
            assertNull(title(data))
        }
    }

    @Test fun titleMustBeAStringWithConsistentLengthAndAnInBoundsKey() {
        for (format in listOf(0, 4, 0x0404, 0xffff)) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putShort(22, format.toShort())
            assertNull(title(data))
        }
        for (max in -1..15) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(28, max)
            assertNull(title(data))
        }
        for (offset in listOf(28, 29, 65535)) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putShort(20, offset.toShort())
            assertNull(title(data))
        }
        for (offset in listOf(-1, 177, 192, Int.MAX_VALUE)) {
            val data = sfo()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(32, offset)
            assertNull(title(data))
        }
    }
    @Test fun validMultiEntryAndLargeSectionsKeepTheBoundedReadContract() {
        for (count in 1..64) {
            val data = ByteArray(65536)
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            "PSF".toByteArray().copyInto(data, 1)
            val keys = 20 + count * 16
            val values = keys + 16
            b.putInt(8, keys); b.putInt(12, values); b.putInt(16, count)
            val row = 20 + (count - 1) * 16
            b.putShort(row, 0); b.putShort(row + 2, 0x0204.toShort())
            b.putInt(row + 4, 16); b.putInt(row + 8, 32); b.putInt(row + 12, 0)
            "TITLE".toByteArray().copyInto(data, keys)
            "Portable Game".toByteArray().copyInto(data, values)
            assertEquals("Portable Game", title(data, end = 40 + 1024 * 1024))
            assertNull(title(data, end = 40 + 1024 * 1024, returnedBytes = 65535))
        }
    }
}
