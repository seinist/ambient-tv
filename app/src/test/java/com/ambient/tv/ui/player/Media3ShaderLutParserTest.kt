package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Media3ShaderLutParserTest {
    private val payload = "000000800000803f000020c000000000"
    private fun block(name: String, data: String = payload, size: String = "1 1") =
        "//!TEXTURE $name\n//!SIZE $size\n//!FORMAT rgba32f\n//!FILTER NEAREST\n$data\n"

    @Test fun preservesFloatBitsAcrossWrappedLinesAndMultipleBlocks() {
        val expected = listOf(Int.MIN_VALUE, 1f.toRawBits(), (-2.5f).toRawBits(), 0)
        for (separator in listOf("\n", "\r\n", "\r")) {
            for (wrap in 1..32) {
                val wrapped = payload.chunked(wrap).joinToString("\n") { "  $it  " }
                val shader = (block("a", wrapped) + block("b", payload.uppercase())).replace("\n", separator)
                val tables = media3RavuLuts(shader)!!
                assertEquals(listOf("a", "b"), tables.keys.toList())
                for (lut in tables.values) {
                    assertEquals(1, lut.width)
                    assertEquals(1, lut.height)
                    assertEquals(expected, lut.values.map { it.toRawBits() })
                }
            }
        }
        assertEquals(emptyMap<String, Media3RavuLut>(), media3RavuLuts("no textures"))
    }

    @Test fun rejectsMalformedPayloadsBeforeUnsafeAllocation() {
        for (size in listOf("0 1", "1 0", "2 1", "2147483647 2147483647", "99999999999999999999 1")) {
            assertNull(size, media3RavuLuts(block("a", size = size)))
        }
        for (data in listOf(payload.dropLast(1), payload + "0", payload.replaceRange(0, 1, "x"),
            "0000807f" + payload.drop(8), "0000c07f" + payload.drop(8))) {
            assertNull(data, media3RavuLuts(block("a", data)))
        }
        assertNull(media3RavuLuts(block("a") + block("b", "0")))
    }
}
