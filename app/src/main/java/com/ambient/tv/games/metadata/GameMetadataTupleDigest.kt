package com.ambient.tv.games.metadata

import java.security.MessageDigest

/** Domain-separated, length-framed UTF-16 code units. No delimiter aliases, lossy Unicode
 * replacement or null/empty conflation. Stream large fields through a fixed-size buffer.
 * Do not use this for existing persistent directory names, which retain their legacy digest.
 */
internal fun gameMetadataTupleDigest(domain: String, vararg fields: String?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(4096)
    fun integer(value: Int) {
        buffer[0] = (value ushr 24).toByte()
        buffer[1] = (value ushr 16).toByte()
        buffer[2] = (value ushr 8).toByte()
        buffer[3] = value.toByte()
        digest.update(buffer, 0, 4)
    }
    fun field(value: String?) {
        integer(value?.length ?: -1)
        if (value == null) return
        var offset = 0
        while (offset < value.length) {
            val count = minOf(buffer.size / 2, value.length - offset)
            for (i in 0 until count) {
                val code = value[offset + i].code
                buffer[i * 2] = (code ushr 8).toByte()
                buffer[i * 2 + 1] = code.toByte()
            }
            digest.update(buffer, 0, count * 2)
            offset += count
        }
    }
    field(domain)
    integer(fields.size)
    fields.forEach(::field)
    val bytes = digest.digest()
    val hex = "0123456789abcdef"
    return String(CharArray(bytes.size * 2) { i ->
        val value = bytes[i / 2].toInt() and 0xff
        hex[if (i % 2 == 0) value ushr 4 else value and 15]
    })
}
