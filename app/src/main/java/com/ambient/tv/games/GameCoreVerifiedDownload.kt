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
    require(expectedSize > 0)
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var count = 0L
    while (true) {
        checkActive()
        val read = input.read(buffer)
        checkActive()
        if (read < 0) break
        if (read == 0) continue
        if (read.toLong() > expectedSize - count)
            throw GameCoreSignatureException("Core ZIP exceeds signed size")
        output.write(buffer, 0, read)
        digest.update(buffer, 0, read)
        count += read
        onProgress((count.toDouble() / expectedSize).toFloat())
    }
    if (count != expectedSize) throw GameCoreSignatureException("Core ZIP size does not match signed manifest")
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    if (!actual.equals(expectedSha, ignoreCase = true))
        throw GameCoreSignatureException("Core ZIP checksum does not match signed manifest")
    checkActive()
}
