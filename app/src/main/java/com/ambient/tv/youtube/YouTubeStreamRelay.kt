package com.ambient.tv.youtube

import java.util.concurrent.ConcurrentHashMap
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
    private data class ErrorKey(val videoId: String, val accountVersion: Long?, val playbackScope: Long)
    private val terminalHttpErrors = java.util.concurrent.ConcurrentHashMap<ErrorKey, Int>()

    /** Native players often report "failed to open" without retaining the relay's HTTP code. */
    fun takeTerminalHttpError(videoId: String, accountVersion: Long? = null, playbackScope: Long = 0L): Int? =
        terminalHttpErrors.remove(ErrorKey(videoId, accountVersion, playbackScope))

    /** A new player resolution starts with a clean failure marker, not every relay registration. */
    fun clearTerminalHttpError(videoId: String) { terminalHttpErrors.keys.removeAll { it.videoId == videoId } }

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
    @Volatile internal var renewer: ((videoId: String, expiredUrl: String, accountVersion: Long?) -> RelayUpstream?)? = null

    internal fun warmup() = relay.warmup()

    /** Relay URL for a googlevideo [upstream]; with [videoId] an expired link is renewed in place. */
    fun url(upstream: String, headers: Map<String, String>, videoId: String? = null, launchStartedNs: Long = 0L,
        accountVersion: Long? = null, playbackScope: Long = launchStartedNs): String {
        return relay.registerSource(
            upstream, headers,
            launchStartedNs = launchStartedNs,
            renewalScope = accountVersion,
            playbackScope = playbackScope,
            refresh = videoId?.let { id -> { failedUrl -> renewer?.invoke(id, failedUrl.url, accountVersion) } },
            onTerminalHttpStatus = { status ->
                if (videoId != null && status in setOf(403, 410)) {
                    // Failures belong to this video, never another title's renderer or resume.
                    if (terminalHttpErrors.size >= 128) terminalHttpErrors.keys.firstOrNull()?.let { terminalHttpErrors.remove(it) }
                    terminalHttpErrors[ErrorKey(videoId, accountVersion, playbackScope)] = status
                }
            },
        )
    }
}

private fun startupDiagnosticsEnabled() =
    com.ambient.tv.BuildConfig.DEBUG || com.ambient.tv.diagnostics.DiagnosticLog.enabled

/** Per actual range call, no host, address, headers, URL or certificate information is logged. */
internal class RelayStartupEventListener(
    private val trace: RelayStartupRequestTrace,
    private val now: () -> Long = System::nanoTime,
    private val emit: (String, String) -> Unit = { stage, facts ->
        com.ambient.tv.ui.player.logPlaybackStartup("youtube-relay", stage, trace.launchStartedNs, facts)
    },
) : EventListener() {
    // OkHttp fast fallback can overlap connection attempts on different threads.
    // Addresses are used only as in-memory keys and never emitted.
    private data class RouteKey(val address: InetSocketAddress, val proxy: Proxy)
    private val connecting = ConcurrentHashMap<RouteKey, Long>()
    private val tlsConnecting = ConcurrentHashMap<Thread, Long>()
    private val connected = ConcurrentHashMap.newKeySet<RouteKey>()
    private var dnsStarted = 0L
    private var headersStarted = 0L
    @Volatile private var acquiredStarted = 0L
    @Volatile private var callStarted = 0L

    private fun report(stage: String, started: Long, facts: String = "") {
        if (started == 0L) return
        // A logging failure must never propagate into OkHttp.
        try {
            emit(stage,
                "connection_ns=${trace.openedAtNs} head=${trace.headOnly} attempt=${trace.attempt} " +
                    "offset=${trace.rangeStart} stage_ms=${(now() - started) / 1_000_000} $facts")
        } catch (_: Throwable) {}
    }

    override fun callStart(call: Call) {
        callStarted = now()
        acquiredStarted = callStarted
    }
    override fun dnsStart(call: Call, domainName: String) { dnsStarted = now() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        report("cdn_dns", dnsStarted)
        dnsStarted = 0L
    }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connecting[RouteKey(inetSocketAddress, proxy)] = now()
    }
    override fun secureConnectStart(call: Call) {
        tlsConnecting[Thread.currentThread()] = now()
    }
    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        report("cdn_tls", tlsConnecting.remove(Thread.currentThread()) ?: 0L)
    }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        // Connect includes TLS; don't label a pooled acquisition as a TCP handshake.
        val key = RouteKey(inetSocketAddress, proxy)
        report("cdn_connect", connecting.remove(key) ?: 0L, "failed=false")
        tlsConnecting.remove(Thread.currentThread())
        connected.add(key)
    }
    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy,
        protocol: Protocol?, ioe: IOException) {
        val key = RouteKey(inetSocketAddress, proxy)
        report("cdn_connect", connecting.remove(key) ?: 0L, "failed=true")
        report("cdn_tls", tlsConnecting.remove(Thread.currentThread()) ?: 0L, "failed=true")
    }
    override fun connectionAcquired(call: Call, connection: Connection) {
        val route = connection.route()
        val newRoute = connected.remove(RouteKey(route.socketAddress, route.proxy))
        // In a pool race this is evidence of a matching completed route, not a
        // guarantee of the physical socket's identity.
        report("cdn_connection", acquiredStarted, "reused_inferred=${!newRoute}")
    }
    override fun connectionReleased(call: Call, connection: Connection) {
        acquiredStarted = now()
    }
    override fun requestHeadersEnd(call: Call, request: okhttp3.Request) { headersStarted = now() }
    override fun responseHeadersEnd(call: Call, response: Response) {
        // This is time through complete response headers, not exact first-byte time.
        report("cdn_response_headers", headersStarted, "status=${response.code}")
        headersStarted = 0L
    }
    override fun responseBodyEnd(call: Call, byteCount: Long) {
        report("cdn_response_body", callStarted, "upstream_bytes=$byteCount")
    }
    override fun callEnd(call: Call) {
        report("cdn_call_end", callStarted)
    }
    override fun callFailed(call: Call, ioe: IOException) {
        // No exception text: it can contain signed URLs or host information.
        report("cdn_call_failed", callStarted, "cancelled=${call.isCanceled()}")
    }
}
