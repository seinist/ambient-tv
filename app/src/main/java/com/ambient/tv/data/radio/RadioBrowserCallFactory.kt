package com.ambient.tv.data.radio

import java.io.IOException
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun radioBrowserReplayable(request: Request): Boolean =
    radioBrowserReplayable(request.method, request.url.pathSegments)

/** Keep the same dispatcher and connection pool; only transport replay differs. */
internal fun radioBrowserCallFactory(client: OkHttpClient): Call.Factory {
    val oneAttempt = client.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            when (response.code) {
                // OkHttp's 503 Retry-After: 0 follow-up is independent of
                // retryOnConnectionFailure, including alternate zero spellings.
                503 -> if (response.header("Retry-After")?.let { it.isNotEmpty() && it.all { c -> c == '0' } } == true)
                    response.newBuilder().removeHeader("Retry-After").build() else response
                // A coalesced HTTP/2 connection's 421 can also cause a follow-up.
                // This request cannot safely be replayed on another connection.
                421 -> {
                    response.close()
                    throw IOException("Misdirected non-replayable Radio Browser request")
                }
                else -> response
            }
        }
        .build()
    return Call.Factory { request ->
        (if (radioBrowserReplayable(request)) client else oneAttempt).newCall(request)
    }
}
