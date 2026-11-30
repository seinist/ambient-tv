package com.ambient.tv.games

import java.nio.charset.CharacterCodingException

/** Never repair malformed bytes in authenticated or release-discovery metadata. */
internal fun decodeCoreChannelUtf8(bytes: ByteArray): String = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    throw GameCoreSignatureException("Invalid UTF-8 in core channel metadata")
}
