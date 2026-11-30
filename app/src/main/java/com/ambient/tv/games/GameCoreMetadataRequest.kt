package com.ambient.tv.games

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.ByteArrayOutputStream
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
                    response.use {
                        checkActive()
                        val decoded = decode(it, ::checkActive)
                        checkActive()
                        Result.success(decoded)
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
                continuation.resumeWith(result)
            }
        })
    }

internal suspend fun awaitCoreMetadata(call: Call, maxBytes: Long, optional: Boolean): ByteArray =
    awaitCoreHttpResponse(call) { response, checkActive ->
        if (optional && response.code == 404) throw CoreIndexNotFoundException()
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val body = response.body
        if (body.contentLength() > maxBytes) throw CoreMetadataLimitException()
        body.byteStream().use { input -> readBoundedCoreMetadata(input, maxBytes, checkActive) }
    }

/** Read at most one byte past the budget and reject streams that cannot make progress. */
internal fun readBoundedCoreMetadata(input: InputStream, maxBytes: Long, checkActive: () -> Unit): ByteArray {
    require(maxBytes in 0..Int.MAX_VALUE.toLong())
    val output = ByteArrayOutputStream()
    val buffer = ByteArray((minOf(maxBytes, 16L * 1024 - 1) + 1).toInt())
    while (true) {
        checkActive()
        val remaining = maxBytes - output.size()
        val wanted = minOf(buffer.size.toLong(), remaining + 1).toInt()
        val n = input.read(buffer, 0, wanted)
        checkActive()
        if (n == -1) return output.toByteArray()
        if (n !in 1..wanted) throw IOException("Invalid or stalled core metadata read")
        if (n.toLong() > remaining) throw CoreMetadataLimitException()
        output.write(buffer, 0, n)
    }
}
