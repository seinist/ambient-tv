package com.ambient.tv.games

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException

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
        val output = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                checkActive()
                val n = input.read(buffer)
                checkActive()
                if (n < 0) break
                if (n.toLong() > maxBytes - output.size()) throw CoreMetadataLimitException()
                output.write(buffer, 0, n)
            }
        }
        output.toByteArray()
    }
