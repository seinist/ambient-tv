package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class CoreChannelUtf8Test {
    @Test fun validUnicodeRoundTripsWithoutRewritingSignedBytes() {
        for (text in listOf("", "{}", "é", "☃", "😀", "\uFFFD", "\u0000", "\uFEFF")) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            assertEquals(text, decodeCoreChannelUtf8(bytes))
            assertArrayEquals(bytes, decodeCoreChannelUtf8(bytes).toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun rejectsEveryInvalidTwoByteSequence() {
        for (a in 0..255) for (b in 0..255) {
            val bytes = byteArrayOf(a.toByte(), b.toByte())
            val valid = (a < 128 && b < 128) || (a in 194..223 && b in 128..191)
            if (valid) assertArrayEquals(bytes, decodeCoreChannelUtf8(bytes).toByteArray(Charsets.UTF_8))
            else assertThrows(GameCoreSignatureException::class.java) { decodeCoreChannelUtf8(bytes) }
        }
    }

    @Test fun rejectsTruncatedSurrogateAndOutOfRangeSequences() {
        for (bytes in listOf(
            byteArrayOf(0xE2.toByte(), 0x82.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
        )) {
            assertThrows(GameCoreSignatureException::class.java) { decodeCoreChannelUtf8(bytes) }
        }
    }
}
