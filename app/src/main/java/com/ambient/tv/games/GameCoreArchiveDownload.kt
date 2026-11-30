package com.ambient.tv.games

import okhttp3.Call
import java.io.IOException
import java.io.OutputStream

internal data class CoreArchiveIntegrity(val sha256: String, val size: Long)

/** The caller owns an already-open output stream and always cleans up its temporary file. */
internal suspend fun awaitCoreArchiveDownload(
    call: Call,
    output: OutputStream,
    maxBytes: Long,
    integrity: CoreArchiveIntegrity?,
    onProgress: (Float?) -> Unit,
) {
    if (integrity != null && integrity.size !in 1..maxBytes)
        throw GameCoreSignatureException("Invalid signed core size")
    awaitCoreHttpResponse(call) { response, checkActive ->
        if (response.code != 200 || response.headers.values("Content-Range").isNotEmpty())
            throw IOException("Incomplete core archive HTTP response: ${response.code}")
        val body = response.body
        val length = body.contentLength().takeIf { it >= 0 }
        if (integrity != null && length != null && length != integrity.size)
            throw GameCoreSignatureException("Core ZIP size does not match signed manifest")
        if (length != null && length !in 1..maxBytes)
            throw IOException("Core archive exceeds download limit or is empty")
        body.byteStream().use { input ->
            if (integrity != null) {
                copyVerifiedCoreArchive(input, output, integrity.sha256, integrity.size, {
                    checkActive()
                    onProgress(it)
                }, checkActive)
            } else {
                copyUnsignedCoreArchive(input, output, maxBytes, length, onProgress, checkActive)
            }
        }
    }
}
