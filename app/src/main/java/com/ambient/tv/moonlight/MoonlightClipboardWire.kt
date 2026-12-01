package com.ambient.tv.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Foundation Sunshine 0x5508, v1, TEXT only. The transport must already have
 * negotiated the encrypted extension. This codec never reads a system clipboard.
 * Reference: qiin2333/moonlight-common-c 7f996093d20fad2d50029170da16506828b33152
 * (wire layout documented in Limelight.h; implemented independently here).
 */
internal object MoonlightClipboardWire {
    const val MAX_TEXT_BYTES = 4096
    private const val HEADER = 10

    private fun permitted(text: CharSequence): Boolean =
        text.isNotEmpty() && text.length <= MAX_TEXT_BYTES &&
            text.none { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }

    fun encode(text: CharSequence, token: Int): ByteArray? {
        if (!permitted(text)) return null
        val bytes = runCatching {
            Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text))
        }.getOrNull() ?: return null
        if (bytes.remaining() !in 1..MAX_TEXT_BYTES) return null
        return ByteBuffer.allocate(HEADER + bytes.remaining()).order(ByteOrder.LITTLE_ENDIAN)
            .put(1.toByte()).put(1.toByte()).putInt(token).putInt(bytes.remaining()).put(bytes).array()
    }

    fun decode(frame: ByteArray): String? {
        if (frame.size !in (HEADER + 1)..(HEADER + MAX_TEXT_BYTES)) return null
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.get() != 1.toByte() || buffer.get() != 1.toByte()) return null
        buffer.int // echo token: no auto-send/listener, so no feedback loop.
        if (buffer.int != buffer.remaining()) return null
        val text = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(buffer).toString()
        }.getOrNull() ?: return null
        return text.takeIf(::permitted)
    }
}
