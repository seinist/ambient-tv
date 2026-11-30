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
        if (response.code != 200) throw IOException("HTTP ${response.code}")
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
                val buffer = ByteArray(256 * 1024)
                var count = 0L
                while (true) {
                    checkActive()
                    val n = input.read(buffer)
                    checkActive()
                    if (n < 0) break
                    if (n == 0) continue
                    if (n.toLong() > maxBytes - count || (length != null && n.toLong() > length - count))
                        throw IOException("Core archive exceeds download limit or advertised size")
                    output.write(buffer, 0, n)
                    count += n
                    checkActive()
                    onProgress(length?.let { (count.toDouble() / it).toFloat() })
                }
                if (count == 0L || (length != null && count != length))
                    throw IOException("Incomplete core archive")
            }
        }
    }
}
