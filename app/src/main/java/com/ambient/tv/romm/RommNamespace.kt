package com.ambient.tv.romm

import java.security.MessageDigest
import java.util.Locale

/** New identities are exact and versioned by their length. A single known legacy
 * owner can keep its existing IDs, preferences and save directory without moving data. */
internal object RommNamespace {
    private val validKey = Regex("(?:[0-9a-f]{12}|[0-9a-f]{64})")

    fun valid(key: String): Boolean = validKey.matches(key)

    fun exact(endpoint: String, username: String): String {
        val base = endpoint.trimEnd('/')
        val identity = "romm-v2:${base.length}:$base${username.length}:$username"
        return hash("SHA-256", identity)
    }

    fun legacy(endpoint: String, username: String): String =
        hash("SHA-1", endpoint.trimEnd('/').lowercase(Locale.ROOT) + "|" + username.lowercase(Locale.ROOT)).take(12)

    fun select(endpoint: String, username: String, legacyOwner: String): String {
        val exact = exact(endpoint, username)
        return if (exact == legacyOwner) legacy(endpoint, username) else exact
    }

    private fun hash(algorithm: String, value: String): String {
        val bytes = MessageDigest.getInstance(algorithm).digest(value.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val n = byte.toInt() and 255
                append(hex[n ushr 4]); append(hex[n and 15])
            }
        }
    }
}
