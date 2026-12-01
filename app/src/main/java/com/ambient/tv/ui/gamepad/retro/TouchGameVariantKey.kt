package com.ambient.tv.ui.gamepad.retro

import java.util.Base64

/** Persist a game identity losslessly; malformed Unicode and Base64 aliases are not identities. */
internal object TouchGameVariantKey {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(key: String): String? {
        if (key.isBlank() || key.length > 512) return null
        val bytes = key.toByteArray(Charsets.UTF_8)
        if (String(bytes, Charsets.UTF_8) != key) return null
        return encoder.encodeToString(bytes)
    }

    fun decode(token: String): String? {
        // A valid 512-code-unit UTF-16 key occupies at most 1536 UTF-8 bytes.
        if (token.isEmpty() || token.length > 2048) return null
        val bytes = try { decoder.decode(token) } catch (_: IllegalArgumentException) { return null }
        val key = String(bytes, Charsets.UTF_8)
        return key.takeIf { encode(it) == token }
    }
}
