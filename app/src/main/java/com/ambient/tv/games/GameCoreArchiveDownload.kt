package com.ambient.tv.games

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    currentCoroutineContext().ensureActive()
    validateCoreArchiveBudget(maxBytes, integrity)
    awaitCoreHttpResponse(call) { response, checkActive ->
        if (response.code != 200 || response.headers.values("Content-Range").isNotEmpty())
            throw IOException("Incomplete core archive HTTP response: ${response.code}")
        val body = response.body
        val length = validatedCoreArchiveLength(body.contentLength(), maxBytes, integrity)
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

/** Only -1 represents an unknown HTTP body length. Reject inconsistent metadata before opening the stream. */
internal fun validatedCoreArchiveLength(
    reportedLength: Long,
    maxBytes: Long,
    integrity: CoreArchiveIntegrity?,
): Long? {
    validateCoreArchiveBudget(maxBytes, integrity)
    if (reportedLength < -1) throw IOException("Invalid core archive content length")
    val length = reportedLength.takeIf { it >= 0 }
    if (integrity != null && length != null && length != integrity.size)
        throw GameCoreSignatureException("Core ZIP size does not match signed manifest")
    if (length != null && length !in 1..maxBytes)
        throw IOException("Core archive exceeds download limit or is empty")
    return length
}

private fun validateCoreArchiveBudget(maxBytes: Long, integrity: CoreArchiveIntegrity?) {
    if (integrity != null) {
        validateSignedCoreArchiveIdentity(integrity.sha256, integrity.size)
        if (integrity.size > maxBytes) throw GameCoreSignatureException("Invalid signed core size")
    }
    if (maxBytes <= 0) throw IOException("Invalid core archive download limit")
}
