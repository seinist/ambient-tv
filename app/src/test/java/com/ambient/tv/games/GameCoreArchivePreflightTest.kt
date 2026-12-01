package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test

class GameCoreArchivePreflightTest {
    @Test fun integritySyntaxIsCheckedBeforeHttpOrStreamWork() {
        val valid = "a".repeat(64)
        val invalid = listOf("", valid.dropLast(1), valid + "a", "g".repeat(64), "０".repeat(64), valid.dropLast(1) + "\n")
        for (sha in invalid) {
            check(runCatching { validatedCoreArchiveLength(-1, 1, CoreArchiveIntegrity(sha, 1)) }
                .exceptionOrNull() is GameCoreSignatureException)
        }
        for (code in 0..65535) {
            val ch = code.toChar()
            val sha = valid.dropLast(1) + ch
            val accepted = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
            check(runCatching { validatedCoreArchiveLength(-1, 1, CoreArchiveIntegrity(sha, 1)) }.isSuccess == accepted)
        }
    }

    @Test fun rejectedOrCancelledRequestsNeverExecute() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected HTTP request") }.build()
        fun call() = client.newCall(Request.Builder().url("https://example.invalid/core.zip").build())
        val invalid = CoreArchiveIntegrity("invalid", 1)
        val request = call()
        val output = ByteArrayOutputStream()
        check(runCatching {
            awaitCoreArchiveDownload(request, output, 1, invalid) { error("Unexpected progress") }
        }.exceptionOrNull() is GameCoreSignatureException)
        check(!request.isExecuted() && output.size() == 0)
        val cancelled = call()
        var observed = false
        launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineContext.cancel()
            observed = runCatching {
                awaitCoreArchiveDownload(cancelled, output, 1, invalid) { error("Unexpected progress") }
            }.exceptionOrNull() is CancellationException
        }.join()
        check(observed && !cancelled.isExecuted() && output.size() == 0)
    }
}
