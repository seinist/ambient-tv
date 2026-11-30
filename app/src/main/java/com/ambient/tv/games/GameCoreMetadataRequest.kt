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

/** Consume bounded metadata on the HTTP worker and cancel the actual call on coroutine cancellation. */
internal suspend fun awaitCoreMetadata(call: Call, maxBytes: Long, optional: Boolean): ByteArray =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (!continuation.isActive) throw CancellationException()
                        if (optional && it.code == 404) throw CoreIndexNotFoundException()
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        val body = it.body
                        if (body.contentLength() > maxBytes) throw CoreMetadataLimitException()
                        val output = ByteArrayOutputStream()
                        body.byteStream().use { input ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                if (!continuation.isActive) throw CancellationException()
                                val n = input.read(buffer)
                                if (!continuation.isActive) throw CancellationException()
                                if (n < 0) break
                                if (n.toLong() > maxBytes - output.size()) throw CoreMetadataLimitException()
                                output.write(buffer, 0, n)
                            }
                        }
                        Result.success(output.toByteArray())
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
                continuation.resumeWith(result)
            }
        })
    }
