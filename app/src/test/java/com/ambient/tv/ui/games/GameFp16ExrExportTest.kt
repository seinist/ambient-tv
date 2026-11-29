package com.ambient.tv.ui.games

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class GameFp16ExrExportTest {
    @Test fun exactHalfWordsAndScanlineOffsets() {
        val words = intArrayOf(0xbc00, 0x4000, 0x0001, 0x3c00,
            0x8000, 0x7bff, 0x0400, 0x3800,
            0x3555, 0xc800, 0x0000, 0x3c00,
            0x3c00, 0x4000, 0x4200, 0x4400)
        val native = ByteBuffer.allocate(8 + words.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        native.putInt(2).putInt(2)
        words.forEach { native.putShort(it.toShort()) }
        val exr = ByteArrayOutputStream().also { GameFp16ExrExport.write(native.array(), it) }.toByteArray()
        val buf = ByteBuffer.wrap(exr).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(20000630, buf.int)
        assertEquals(2, buf.int)
        fun cstr(): String = buildString {
            while (true) { val c = buf.get().toInt(); if (c == 0) break; append(c.toChar()) }
        }
        val attributes = mutableMapOf<String, ByteArray>()
        while (true) {
            val name = cstr()
            if (name.isEmpty()) break
            cstr()
            attributes[name] = ByteArray(buf.int).also { buf.get(it) }
        }
        assertEquals(80f, ByteBuffer.wrap(attributes.getValue("whiteLuminance")).order(ByteOrder.LITTLE_ENDIAN).float, 0f)
        assertArrayEquals(byteArrayOf(0), attributes.getValue("compression"))
        val offsets = longArrayOf(buf.long, buf.long)
        for (y in 0..1) {
            buf.position(offsets[y].toInt())
            assertEquals(y, buf.int); assertEquals(16, buf.int)
            for (channel in intArrayOf(3,2,1,0)) for (x in 0..1)
                assertEquals(words[(y*2+x)*4+channel], buf.short.toInt() and 65535)
        }
        assertEquals(exr.size, buf.position())
    }

    @Test fun rejectsMalformedDimensionsAndPayload() {
        for (data in listOf(ByteArray(0), ByteArray(8), ByteBuffer.allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN).putInt(Int.MAX_VALUE).putInt(Int.MAX_VALUE).array())) {
            assertThrows(IllegalArgumentException::class.java) {
                GameFp16ExrExport.write(data, ByteArrayOutputStream())
            }
        }
    }
}
