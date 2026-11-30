package com.ambient.tv.games.metadata

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Never resume the request or schedule its redirect until the old response has closed. */
internal fun <R : Closeable, T> consumeClosedGameProviderResponse(
    response: R, checkActive: () -> Unit, consume: (R) -> T,
): T {
    val result = response.use {
        checkActive()
        consume(it)
    }
    checkActive()
    return result
}

internal sealed interface GameProviderResponseStep<out T, out U> {
    data class Value<T>(val value: T) : GameProviderResponseStep<T, Nothing>
    data class Redirect<U>(val target: U) : GameProviderResponseStep<Nothing, U>
}

/** Known decoded length must agree with the bytes actually delivered. */
internal fun validateGameProviderJsonLength(declared: Long, actual: Long, maxBytes: Long) {
    require(maxBytes > 0)
    if (declared < -1 || declared > maxBytes || actual !in 0..maxBytes ||
        declared >= 0 && declared != actual)
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
}

/** Strict UTF-8 and a bounded structural depth before invoking the recursive JSON parser.
 * Syntax (including bracket pairing and escapes) is still checked by the JSON parser.
 */
internal fun decodeGameProviderJson(bytes: ByteArray, checkActive: () -> Unit): String? {
    checkActive()
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        checkActive()
        return null
    }
    checkActive()
    var depth = 0
    var quoted = false
    var escaped = false
    for (i in text.indices) {
        if (i % 4096 == 0) checkActive()
        val c = text[i]
        if (quoted) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 128) return null
            '}', ']' -> if (--depth < 0) return null
        }
    }
    checkActive()
    return if (depth == 0 && !quoted) text else null
}
