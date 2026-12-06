package com.ambient.tv.youtube

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/** The process-wide [ChunkedStreamRelay] VLC and MPV fetch googlevideo through. */
object YouTubeStreamRelay {
    private val terminalHttpErrors = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Native players often report "failed to open" without retaining the relay's HTTP code. */
    fun takeTerminalHttpError(videoId: String): Int? = terminalHttpErrors.remove(videoId)

    /** A new player resolution starts with a clean failure marker, not every relay registration. */
    fun clearTerminalHttpError(videoId: String) { terminalHttpErrors.remove(videoId) }

    private val relay by lazy {
        ChunkedStreamRelay(
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .eventListenerFactory { call ->
                    val trace = call.request().tag(RelayStartupRequestTrace::class.java)
                    if (trace == null || !startupDiagnosticsEnabled()) EventListener.NONE
                    else RelayStartupEventListener(trace)
                }
                .build(),
            onUpstreamStatus = { code ->
                // Status only: stream URLs carry signatures and are never logged.
                com.ambient.tv.diagnostics.DiagnosticLog.warn("youtube-relay", "googlevideo answered HTTP $code")
            },
            onTransferTiming = { timing ->
                if (com.ambient.tv.BuildConfig.DEBUG || com.ambient.tv.diagnostics.DiagnosticLog.enabled) {
                    val trace = timing.launchStartedNs.takeIf { it != 0L } ?: timing.openedAtNs
                    com.ambient.tv.ui.player.logPlaybackStartup("youtube-relay", timing.stage, trace,
                        "connection_ns=${timing.openedAtNs} offset=${timing.rangeStart} head=${timing.headOnly} requests=${timing.upstreamRequests} " +
                            "sent=${timing.sentBytes} headers_ms=${timing.headersMs} first_body_ms=${timing.firstBodyMs}")
                }
            },
        )
    }

    /**
     * Resolves a fresh URL for [videoId]'s stream that the expired URL belonged to; set by the
     * engine. Called on a relay thread and may block for a network round trip.
     */
    @Volatile var renewer: ((videoId: String, expiredUrl: String) -> String?)? = null

    internal fun warmup() = relay.warmup()

    /** Relay URL for a googlevideo [upstream]; with [videoId] an expired link is renewed in place. */
    fun url(upstream: String, headers: Map<String, String>, videoId: String? = null, launchStartedNs: Long = 0L): String {
        return relay.register(
            upstream, headers,
            launchStartedNs = launchStartedNs,
            refresh = videoId?.let { id -> { failedUrl -> renewer?.invoke(id, failedUrl) } },
            onTerminalHttpStatus = { status ->
                if (videoId != null && status in setOf(403, 410)) {
                    // Failures belong to this video, never another title's renderer or resume.
                    terminalHttpErrors[videoId] = status
                }
            },
        )
    }
}

private fun startupDiagnosticsEnabled() =
    com.ambient.tv.BuildConfig.DEBUG || com.ambient.tv.diagnostics.DiagnosticLog.enabled

/** Per actual range call, no host, address, headers, URL or certificate information is logged. */
private class RelayStartupEventListener(private val trace: RelayStartupRequestTrace) : EventListener() {
    private var dnsStarted = 0L
    private var connectStarted = 0L
    private var tlsStarted = 0L
    private var headersStarted = 0L
    private var acquiredStarted = 0L
    private var callStarted = 0L
    private var freshConnection = false

    private fun report(stage: String, started: Long, facts: String = "") {
        if (started == 0L) return
        // A logging failure must never propagate into OkHttp.
        runCatching { com.ambient.tv.ui.player.logPlaybackStartup("youtube-relay", stage, trace.launchStartedNs,
            "connection_ns=${trace.openedAtNs} head=${trace.headOnly} attempt=${trace.attempt} " +
                "offset=${trace.rangeStart} stage_ms=${(System.nanoTime() - started) / 1_000_000} $facts") }
    }

    override fun callStart(call: Call) {
        callStarted = System.nanoTime()
        acquiredStarted = callStarted
    }
    override fun dnsStart(call: Call, domainName: String) { dnsStarted = System.nanoTime() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        report("cdn_dns", dnsStarted)
        dnsStarted = 0L
    }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connectStarted = System.nanoTime()
    }
    override fun secureConnectStart(call: Call) { tlsStarted = System.nanoTime() }
    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        report("cdn_tls", tlsStarted)
        tlsStarted = 0L
    }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        // Connect includes TLS; don't label a pooled acquisition as a TCP handshake.
        report("cdn_connect", connectStarted, "failed=false")
        connectStarted = 0L
        tlsStarted = 0L
        freshConnection = true
    }
    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy,
        protocol: Protocol?, ioe: IOException) {
        report("cdn_connect", connectStarted, "failed=true")
        report("cdn_tls", tlsStarted, "failed=true")
        connectStarted = 0L
        tlsStarted = 0L
        freshConnection = false
    }
    override fun connectionAcquired(call: Call, connection: Connection) {
        report("cdn_connection", acquiredStarted, "reused=${!freshConnection}")
        freshConnection = false
    }
    override fun connectionReleased(call: Call, connection: Connection) {
        acquiredStarted = System.nanoTime()
    }
    override fun requestHeadersEnd(call: Call, request: okhttp3.Request) { headersStarted = System.nanoTime() }
    override fun responseHeadersEnd(call: Call, response: Response) {
        // This is time through complete response headers, not exact first-byte time.
        report("cdn_response_headers", headersStarted, "status=${response.code}")
        headersStarted = 0L
    }
    override fun callFailed(call: Call, ioe: IOException) {
        // No exception text: it can contain signed URLs or host information.
        report("cdn_call_failed", callStarted, "cancelled=${call.isCanceled()}")
    }
}
