package com.ambient.tv.games

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Verify the signed length and digest while streaming, with cooperative cancellation. */
internal fun copyVerifiedCoreArchive(
    input: InputStream,
    output: OutputStream,
    expectedSha: String,
    expectedSize: Long,
    onProgress: (Float) -> Unit,
    checkActive: () -> Unit = {},
) {
    checkActive()
    validateSignedCoreArchiveIdentity(expectedSha, expectedSize)
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(minOf(256L * 1024, expectedSize).toInt())
    var count = 0L
    while (true) {
        checkActive()
        // Request at most one extra byte to detect trailing unsigned content.
        val remaining = expectedSize - count
        val wanted = if (remaining < buffer.size) (remaining + 1).toInt() else buffer.size
        val read = input.read(buffer, 0, wanted)
        checkActive()
        if (read == -1) break
        if (read !in 1..wanted)
            throw GameCoreSignatureException("Invalid or stalled core ZIP read")
        if (read.toLong() > remaining)
            throw GameCoreSignatureException("Core ZIP exceeds signed size")
        output.write(buffer, 0, read)
        digest.update(buffer, 0, read)
        count += read
        checkActive()
        onProgress((count.toDouble() / expectedSize).toFloat())
    }
    if (count != expectedSize) throw GameCoreSignatureException("Core ZIP size does not match signed manifest")
    val raw = digest.digest()
    val hex = "0123456789abcdef"
    val actual = CharArray(raw.size * 2).also { chars ->
        raw.forEachIndexed { index, byte ->
            val value = byte.toInt() and 255
            chars[index * 2] = hex[value ushr 4]
            chars[index * 2 + 1] = hex[value and 15]
        }
    }.concatToString()
    if (!actual.equals(expectedSha, ignoreCase = true))
        throw GameCoreSignatureException("Core ZIP checksum does not match signed manifest")
    checkActive()
}

/** Shared preflight for HTTP and direct stream callers. */
internal fun validateSignedCoreArchiveIdentity(expectedSha: String, expectedSize: Long) {
    if (expectedSize <= 0 || expectedSha.length != 64 ||
        expectedSha.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' })
        throw GameCoreSignatureException("Invalid signed core ZIP size or SHA-256")
}
