package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightClipboardWireTest {
    @Test fun v1TextUsesLittleEndianLengthAndToken() {
        val frame = MoonlightClipboardWire.encode("a😀\n", 0x12345678)!!
        assertArrayEquals(byteArrayOf(1, 1, 0x78, 0x56, 0x34, 0x12, 6, 0, 0, 0), frame.copyOf(10))
        assertEquals("a😀\n", MoonlightClipboardWire.decode(frame))
    }

    @Test fun strictTextAndSizeBounds() {
        assertNull(MoonlightClipboardWire.encode("", 1))
        assertNull(MoonlightClipboardWire.encode("x\u0000", 1))
        assertNull(MoonlightClipboardWire.encode("\uD800", 1))
        assertNull(MoonlightClipboardWire.encode("ä".repeat(2049), 1))
        val max = "ä".repeat(2048)
        assertEquals(max, MoonlightClipboardWire.decode(MoonlightClipboardWire.encode(max, -1)!!))
        val frame = MoonlightClipboardWire.encode("x", 1)!!
        for (i in listOf(0, 1, 6, 9)) {
            val changed = frame.copyOf()
            changed[i] = 9
            assertNull(MoonlightClipboardWire.decode(changed))
        }
        assertNull(MoonlightClipboardWire.decode(frame + byteArrayOf(0)))
        assertNull(MoonlightClipboardWire.decode(frame.copyOf(10)))
        assertNull(MoonlightClipboardWire.decode(frame.copyOf().apply { this[10] = 0xff.toByte() }))
    }
}
