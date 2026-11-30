package com.ambient.tv.games

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

internal class CoreMetadataLimitException : IOException("Core channel metadata exceeds limit")
internal class CoreIndexNotFoundException : IOException("Core channel index not found")

/** Consume the response on the HTTP worker and cancel the actual call on coroutine cancellation. */
internal suspend fun <T> awaitCoreHttpResponse(call: Call, decode: (Response, () -> Unit) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        fun checkActive() {
            if (!continuation.isActive) throw CancellationException()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    val decoded = response.use {
                        checkActive()
                        decode(it, ::checkActive).also { checkActive() }
                    }
                    // Closing a body may perform IO or trigger cancellation. Do not
                    // publish a decoded result before its response is fully closed.
                    checkActive()
                    Result.success(decoded)
                } catch (e: Exception) {
                    Result.failure(e)
                }
                continuation.resumeWith(result)
            }
        })
    }

internal suspend fun awaitCoreMetadata(call: Call, maxBytes: Long, optional: Boolean): ByteArray =
    awaitCoreHttpResponse(call) { response, checkActive ->
        if (optional && response.code == 404 && response.header("Content-Range") == null)
            throw CoreIndexNotFoundException()
        requireCompleteCoreMetadataResponse(response.code, response.header("Content-Range"))
        val body = response.body
        val length = body.contentLength()
        if (length > maxBytes) throw CoreMetadataLimitException()
        body.byteStream().use { input -> readCoreMetadataBody(input, maxBytes, length, checkActive) }
    }

/** A partial but syntactically valid release history must never imply a core is absent. */
internal fun requireCompleteCoreMetadataResponse(code: Int, contentRange: String?) {
    if (code != 200 || contentRange != null) throw IOException("Incomplete core metadata response (HTTP $code)")
}

internal fun readCoreMetadataBody(input: InputStream, maxBytes: Long, length: Long,
                                  checkActive: () -> Unit): ByteArray {
    require(maxBytes in 0..Int.MAX_VALUE.toLong())
    checkActive()
    if (length < -1) throw IOException("Invalid core metadata length")
    if (length > maxBytes) throw CoreMetadataLimitException()
    val budget = if (length >= 0) length else maxBytes
    val bytes = try {
        readBoundedCoreMetadata(input, budget, checkActive)
    } catch (e: CoreMetadataLimitException) {
        if (budget < maxBytes) throw IOException("Core metadata exceeds declared length", e)
        throw e
    }
    checkActive()
    if (length >= 0 && bytes.size.toLong() != length)
        throw IOException("Incomplete core metadata body")
    return bytes
}

/** Read at most one byte past the budget and reject streams that cannot make progress.
 * Retain fixed-size chunks until EOF instead of repeatedly doubling a contiguous buffer.
 * In particular, never allocate the advertised Content-Length before receiving the body.
 */
internal fun readBoundedCoreMetadata(input: InputStream, maxBytes: Long, checkActive: () -> Unit): ByteArray {
    require(maxBytes in 0..Int.MAX_VALUE.toLong())
    val chunks = ArrayList<ByteArray>()
    var total = 0

    fun finish(): ByteArray {
        checkActive()
        if (total == 0) return ByteArray(0)
        if (chunks.size == 1 && chunks[0].size == total) return chunks[0]
        val result = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            checkActive()
            val count = minOf(chunk.size, total - offset)
            chunk.copyInto(result, offset, 0, count)
            offset += count
        }
        checkActive()
        return result
    }

    while (total.toLong() < maxBytes) {
        checkActive()
        val chunk = ByteArray(minOf(16L * 1024, maxBytes - total).toInt())
        var filled = 0
        while (filled < chunk.size) {
            checkActive()
            val wanted = chunk.size - filled
            val n = input.read(chunk, filled, wanted)
            checkActive()
            if (n == -1) {
                if (filled != 0) chunks.add(chunk)
                return finish()
            }
            if (n !in 1..wanted) throw IOException("Invalid or stalled core metadata read")
            filled += n
            total += n
        }
        chunks.add(chunk)
    }

    // Only the separate one-byte probe may exceed the budget.
    checkActive()
    val probe = input.read(ByteArray(1), 0, 1)
    checkActive()
    if (probe == -1) return finish()
    if (probe != 1) throw IOException("Invalid or stalled core metadata read")
    throw CoreMetadataLimitException()
}
