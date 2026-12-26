package com.ambient.tv.youtube

import com.ambient.tv.util.runBestEffort
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** URL and the original format client's request headers must change together. */
internal data class RelayUpstream(val url: String, val headers: Map<String, String>)

/** Per-connection timings; no URL, headers, title or account data. */
data class RelayTransferTiming(
    val stage: String,
    val openedAtNs: Long,
    val rangeStart: Long,
    val headOnly: Boolean,
    val upstreamRequests: Int,
    val sentBytes: Long,
    val headersMs: Long?,
    val firstBodyMs: Long?,
    /** Zero for unrelated, expired or ambiguous registration associations. */
    val launchStartedNs: Long = 0L,
)

internal data class RelayStartupRequestTrace(
    val launchStartedNs: Long,
    val openedAtNs: Long,
    val headOnly: Boolean,
    val attempt: Int = 1,
    val rangeStart: Long = 0L,
)

/** A relay URL is reusable. Never attribute a shared URL to the wrong launch. */
internal class RelayLaunchAssociation(initial: Long) {
    private var launch = initial
    private var ambiguous = false
    @Synchronized fun note(next: Long) {
        if (next == 0L || ambiguous) return
        if (launch != 0L && launch != next) { ambiguous = true; launch = 0L }
        else launch = next
    }
    @Synchronized fun active(now: Long): Long =
        launch.takeIf { it != 0L && now - it in 0L..30_000_000_000L } ?: 0L
}

/**
 * Loopback HTTP relay for players with their own network stack (VLC, MPV).
 *
 * Media3 plays YouTube on every device because it fetches googlevideo through OkHttp with the
 * engine's headers and Android's TLS. VLC and MPV use their own HTTP/TLS code (ffmpeg/mbedTLS,
 * VLC's gnutls) instead, which on phones fails in ways the emulator does not show: certificate
 * stores, header handling, and googlevideo throttling or dropping one open-ended `Range: bytes=0-`
 * request. Through this relay they open a plain `http://127.0.0.1` URL; the relay performs the
 * upstream request with OkHttp and the original headers, in bounded byte ranges like ExoPlayer and
 * yt-dlp, and answers the player with one continuous response including correct Content-Range.
 *
 * Only loopback is bound and every stream has an unguessable path. Optional diagnostics contain
 * numeric transfer timings only; stream URLs and request headers are never passed to them.
 */
class ChunkedStreamRelay(
    private val client: OkHttpClient,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
    /** Players probe (VLC walks every MP4 fragment): the first upstream range per request is small. */
    private val firstChunkBytes: Long = minOf(FIRST_CHUNK_BYTES, chunkBytes),
    /** Least recently used streams are forgotten past this; every request refreshes its entry. */
    private val maxEntries: Int = 128,
    /** Upstream answered with an error status (for diagnostics; no URL is passed on). */
    private val onUpstreamStatus: (Int) -> Unit = {},
    private val onTransferTiming: (RelayTransferTiming) -> Unit = {},
) {
    private data class Key(val url: String, val headers: Map<String, String>, val renewalScope: Long?, val playbackScope: Long?)

    /**
     * A registered stream. Its source starts as the registered URL and is replaced when [refresh]
     * supplies a new one for an expired link; the player keeps its relay URL throughout.
     */
    private class Entry(
        val key: Key,
        val refresh: ((RelayUpstream) -> RelayUpstream?)?,
        val onTerminalHttpStatus: (Int) -> Unit,
        launchStartedNs: Long,
    ) {
        val launchAssociation = RelayLaunchAssociation(launchStartedNs)
        @Volatile var source = RelayUpstream(key.url, key.headers)
            private set
        private var refreshedAtNs: Long? = null
        private var refreshedSource: RelayUpstream? = null
        private val renewalTimes = ArrayDeque<Long>()
        @Volatile private var terminal: Pair<Int, Long>? = null

        /** Concurrent ranges and changing signatures share one bounded renewal budget. */
        @Synchronized fun renew(failed: RelayUpstream): Boolean {
            if (source != failed) return true // Another connection already renewed it.
            val refresh = refresh ?: return false
            val now = System.nanoTime()
            while (renewalTimes.isNotEmpty() && now - renewalTimes.first() >= RENEW_INTERVAL_NS) renewalTimes.removeFirst()
            if (renewalTimes.size >= MAX_RENEWALS_PER_WINDOW) return false
            refreshedAtNs?.let { if (refreshedSource == failed && now - it < RENEW_INTERVAL_NS) return false }
            refreshedAtNs = now
            refreshedSource = failed
            renewalTimes.addLast(now)
            val fresh = runCatching { refresh(failed) }.getOrNull()
                ?.takeIf { it.url.isNotBlank() && it != failed } ?: return false
            source = fresh.copy(headers = fresh.headers.toMap())
            terminal = null
            return true
        }

        fun terminalStatus(): Int? = terminal?.takeIf {
            System.nanoTime() - it.second < RENEW_INTERVAL_NS
        }?.first

        @Synchronized fun reject(failed: RelayUpstream, status: Int) {
            if (failed != source) return // A late response cannot poison a newer source.
            if (status == 403 || status == 410) terminal = status to System.nanoTime()
            onTerminalHttpStatus(status)
        }

    }

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val tokens = HashMap<Key, String>()
    private var listener: ServerSocket? = null

    /**
     * Relay URL for [url]; the same upstream URL, headers and renewal scope map to the same relay URL.
     * [refresh] (blocking, called on a relay thread) returns a fresh URL for the same stream when
     * upstream rejects the current one as expired (403/410).
     */
    fun register(
        url: String, headers: Map<String, String>,
        onTerminalHttpStatus: (Int) -> Unit = {},
        launchStartedNs: Long = 0L,
        renewalScope: Long? = null,
        refresh: ((String) -> String?)? = null,
    ): String = registerSource(url, headers, onTerminalHttpStatus, launchStartedNs, renewalScope,
        refresh = refresh?.let { callback -> { old -> callback(old.url)?.let { old.copy(url = it) } } })

    @Synchronized
    internal fun registerSource(
        url: String, headers: Map<String, String>,
        onTerminalHttpStatus: (Int) -> Unit = {},
        launchStartedNs: Long = 0L,
        renewalScope: Long? = null,
        playbackScope: Long? = null,
        refresh: ((RelayUpstream) -> RelayUpstream?)? = null,
    ): String {
        val server = listener?.takeUnless { it.isClosed } ?: start()
        // Freeze the caller's header policy: mutable maps must not change a
        // registered stream or invalidate its hash-map identity.
        val key = Key(url, headers.toMap(), renewalScope, playbackScope)
        val token = tokens[key] ?: (UUID.randomUUID().toString().replace("-", "") +
            UUID.randomUUID().toString().replace("-", "")).also { token ->
            tokens[key] = token
            entries[token] = Entry(key, refresh, onTerminalHttpStatus, launchStartedNs)
            while (entries.size > maxEntries) {
                val eldest = entries.keys.first()
                entries.remove(eldest)?.let { tokens.remove(it.key) }
            }
        }
        entries[token]?.launchAssociation?.note(launchStartedNs) // touch and associate without changing relay identity
        return "http://127.0.0.1:${server.localPort}/$token"
    }

    /** Open only the loopback listener; do not contact upstream or register a stream. */
    @Synchronized
    internal fun warmup() {
        if (listener?.isClosed != false) start()
    }

    @Synchronized
    private fun lookup(token: String): Entry? = entries[token]

    private fun start(): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        listener = server
        thread(name = "stream-relay", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                thread(name = "stream-relay-conn", isDaemon = true) {
                    try { socket.use(::serve) } catch (_: Exception) {
                        // A failed relay closes the connection; the player reports or retries.
                    }
                }
            }
        }
        return server
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 15_000
        // Loopback: no Nagle delay on short answers (seeks). The send buffer stays at the system
        // default: a small buffer stops the relay early when the player stops reading.
        socket.tcpNoDelay = true
        val input = socket.getInputStream().buffered()
        val output = socket.getOutputStream().buffered(64 * 1024)
        val request = line(input).split(' ')
        var rangeHeader: String? = null
        var headersDone = false
        repeat(100) {
            if (!headersDone) {
                val header = line(input)
                if (header.isEmpty()) headersDone = true
                else if (header.substringBefore(':').trim().equals("Range", true)) rangeHeader = header.substringAfter(':').trim()
            }
        }
        if (!headersDone) return status(output, 431, "Request Header Fields Too Large")
        if (request.size != 3 || request[0] !in setOf("GET", "HEAD")) return status(output, 405, "Method Not Allowed")
        val entry = lookup(request[1].removePrefix("/").substringBefore('?')) ?: return status(output, 404, "Not Found")
        val range = parseRange(rangeHeader)
        if (rangeHeader != null && range == null) return status(output, 416, "Range Not Satisfiable")
        // No read timeout while streaming: a paused player stops reading and this thread waits in
        // write() until it reads again or closes the connection (players close it on seek/stop).
        socket.soTimeout = 0
        Transfer(entry, range, request[0] == "HEAD", output).run()
    }

    /**
     * One player request, served from consecutive upstream ranges. The next range is requested
     * while the current one streams (no idle round trip between chunks), and an upstream failure
     * (network drop, a connection googlevideo closed during a long pause, a 5xx) is resumed at
     * the exact byte, up to [MAX_RETRIES] times in a row, without the player noticing.
     */
    private inner class Transfer(
        private val entry: Entry,
        private val range: Pair<Long, Long?>?,
        private val headOnly: Boolean,
        private val output: OutputStream,
    ) {
        private val start = range?.first ?: 0L
        private var end: Long? = range?.second
        private var position = start
        private var representationLength: Long? = null
        // One lazily allocated buffer per player transfer, not per upstream range.
        private val copyBuffer by lazy(LazyThreadSafetyMode.NONE) { ByteArray(64 * 1024) }
        private var answered = false
        private var bodyStarted = false
        private var headersMs: Long? = null
        private var firstBodyMs: Long? = null
        private var upstreamRequests = 0
        private var failures = 0
        private var retryDelayMs = 0L
        private var prefetch: Prefetch? = null
        private val openedAt = System.nanoTime()
        private val launchStartedNs = entry.launchAssociation.active(openedAt)

        fun run() {
            try {
                while (true) {
                    // The preceding response.use has finished before any backoff.
                    if (retryDelayMs > 0L) {
                        Thread.sleep(retryDelayMs)
                        retryDelayMs = 0L
                    }
                    entry.terminalStatus()?.let { code ->
                        if (!answered) status(output, code, "Upstream Error") else flush()
                        return
                    }
                    val last = end
                    if (position == Long.MAX_VALUE || (last != null && position > last)) break
                    val size = if (answered) chunkBytes else firstChunkBytes
                    val chunkEnd = boundedRangeEnd(position, size, last)
                    val response = try {
                        takePrefetch(position) ?: client.newCall(upstream(position, chunkEnd)).execute()
                    } catch (_: java.io.IOException) {
                        if (retry()) continue else return
                    }
                    when (response.use { handle(it, chunkEnd) }) {
                        Step.CONTINUE -> Unit
                        Step.COMPLETE -> break
                        Step.STOP -> return
                    }
                }
                flush()
            } catch (_: DownstreamClosed) {
                // The player hung up (seek, stop): nothing left to do.
            } finally {
                prefetch?.cancel()
                reportTiming("finished")
            }
        }

        /** Streams one upstream response. */
        private fun handle(response: Response, chunkEnd: Long): Step {
            val partial = if (response.code == 206) {
                val parsed = RelayContentRange.parse(response.header("Content-Range"))
                val length = response.body.contentLength()
                // Validate the entire interval before relabelling or forwarding bytes.
                if (parsed == null || parsed.start != position || parsed.end > chunkEnd ||
                    (length >= 0L && length != parsed.length) ||
                    (representationLength != null && parsed.total != null && parsed.total != representationLength) ||
                    (representationLength?.let { parsed.end >= it } == true)) {
                    if (retry()) return Step.CONTINUE
                    if (!answered) status(output, 502, "Invalid Upstream Range") else flush()
                    return Step.STOP
                }
                if (representationLength == null) representationLength = parsed.total
                parsed
            } else null
            if (!answered) {
                if (response.code == 200) {
                    // Upstream ignores ranges: pass the whole body through unchanged. Without
                    // Accept-Ranges/Content-Range the player's demuxer treats this stream as
                    // unseekable (ffmpeg, VLC), so leave a trace for seek diagnostics (no URL).
                    com.ambient.tv.diagnostics.DiagnosticLog.warn("relay",
                        "upstream ignored Range (200 at offset $position); player cannot seek this stream")
                    val head = StringBuilder("HTTP/1.1 200 OK\r\nConnection: close\r\n")
                    response.header("Content-Type")?.let { head.append("Content-Type: ").append(it).append("\r\n") }
                    response.header("Content-Length")?.let { head.append("Content-Length: ").append(it).append("\r\n") }
                    write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
                    flush()
                    headersMs = (System.nanoTime() - openedAt) / 1_000_000
                    reportTiming("headers")
                    answered = true
                    if (!headOnly) response.body.byteStream().let { body -> runBestEffort { copy(body) } }
                    flush()
                    return Step.STOP
                }
                if (response.code != 206) {
                    onUpstreamStatus(response.code)
                    if (retryHttp(response)) return Step.CONTINUE
                    entry.reject(responseSource(response), response.code)
                    status(output, response.code, response.message.ifBlank { "Upstream Error" })
                    return Step.STOP
                }
                val total = partial!!.total
                if (total != null) end = minOf(end ?: (total - 1), total - 1)
                val head = StringBuilder()
                if (range != null) {
                    head.append("HTTP/1.1 206 Partial Content\r\n")
                    end?.let { last ->
                        head.append("Content-Range: bytes $start-$last/${total ?: "*"}\r\n")
                        head.append("Content-Length: ").append(last - start + 1).append("\r\n")
                    }
                } else {
                    head.append("HTTP/1.1 200 OK\r\n")
                    total?.let { head.append("Content-Length: ").append(it).append("\r\n") }
                }
                head.append("Accept-Ranges: bytes\r\nConnection: close\r\n")
                response.header("Content-Type")?.let { head.append("Content-Type: ").append(it).append("\r\n") }
                write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
                flush()
                headersMs = (System.nanoTime() - openedAt) / 1_000_000
                reportTiming("headers")
                answered = true
                if (headOnly) { flush(); return Step.STOP }
            } else {
                if (response.code != 206) {
                    onUpstreamStatus(response.code)
                    // A 5xx is retried; an expired link (403/410) is renewed, then resumed.
                    if (retryHttp(response)) return Step.CONTINUE
                    entry.reject(responseSource(response), response.code)
                    flush()
                    return Step.STOP
                }
            }
            // Request the next range once half of this one is through and the player has stayed
            // connected for a moment: it is then under way while the rest streams, while short
            // probing reads (VLC walks every MP4 fragment and hangs up within milliseconds) never
            // fetch ahead. Bytes alone are no signal: socket buffers absorb them unread.
            val interval = partial!!
            // A later response may supply a total omitted by the first response.
            representationLength?.let { total -> end = minOf(end ?: (total - 1), total - 1) }
            val next = end?.let { last ->
                if (interval.end < last) (interval.end + 1) to boundedRangeEnd(interval.end + 1, chunkBytes, last)
                else null
            }
            val body = response.body.byteStream()
            val before = position
            try {
                copy(body, prefetchAt = before + interval.length / 2, next = next, limit = interval.length)
            } catch (_: UpstreamFailed) {
                return if (retry()) Step.CONTINUE else Step.STOP
            }
            // Chunked HTTP bodies can end cleanly before their declared range ends.
            // Resume at the exact next byte instead of treating a truncated body as EOF.
            if (position - before != interval.length) return if (retry()) Step.CONTINUE else Step.STOP
            failures = 0
            // Preserve the existing unknown-total short-range EOF convention.
            if (end == null && interval.end < chunkEnd) return Step.COMPLETE
            return Step.CONTINUE
        }

        /**
         * Release the rejected response before a possibly blocking format renewal.
         * A genuinely fresh URL needs no artificial backoff; unchanged 403 and
         * 5xx still use the existing bounded exponential delay.
         */
        private fun retryHttp(response: Response): Boolean {
            val code = response.code
            if (code !in 500..599 && code != 403 && code != 410) return false
            // The URL this request was built from: googlevideo may redirect.
            val failed = responseSource(response)
            response.close()
            if (code in 500..599) return retry()
            if (failures >= MAX_RETRIES) return false
            val renewed = entry.renew(failed)
            return if (renewed || code == 403) retry(immediate = renewed) else false
        }

        private fun responseSource(response: Response): RelayUpstream =
            response.request.tag(RelayUpstream::class.java) ?: entry.source

        private fun upstream(from: Long, to: Long): Request {
            return upstreamRequest(entry.source, from, to)
        }

        private fun upstreamRequest(current: RelayUpstream, from: Long, to: Long): Request {
            upstreamRequests++
            return Request.Builder().url(current.url).tag(RelayUpstream::class.java, current).apply {
                // Include bounded startup retries (e.g. expired signed URL), but not
                // subsequent ranges or prefetch after the response has been opened.
                if (launchStartedNs != 0L && !answered) {
                    tag(RelayStartupRequestTrace::class.java,
                        RelayStartupRequestTrace(launchStartedNs, openedAt, headOnly, upstreamRequests, from))
                }
                current.headers.forEach { (name, value) -> header(name, value) }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=$from-$to")
            }.build()
        }

        private fun prefetch(from: Long, to: Long) {
            prefetch?.cancel()
            prefetch = Prefetch(from, client.newCall(upstream(from, to)))
        }

        /** The prefetched response if it starts at [from]; otherwise it is dropped. */
        private fun takePrefetch(from: Long): Response? {
            val pending = prefetch ?: return null
            prefetch = null
            if (pending.from != from) { pending.cancel(); return null }
            return pending.await()
        }

        /** Reserve a bounded retry; wait only after the current response has been closed. */
        private fun retry(immediate: Boolean = false): Boolean {
            prefetch?.cancel()
            prefetch = null
            failures++
            if (failures > MAX_RETRIES) return false
            retryDelayMs = if (immediate) 0L else RETRY_BACKOFF_MS shl (failures - 1)
            return true
        }

        /**
         * Copies the body, advancing [position]; upstream read and player write errors are told
         * apart. Past [prefetchAt] the [next] range is requested.
         */
        private fun copy(body: InputStream, prefetchAt: Long = Long.MAX_VALUE, next: Pair<Long, Long>? = null,
            limit: Long = Long.MAX_VALUE) {
            val buffer = copyBuffer
            var remaining = limit
            var prefetched = next == null
            while (remaining > 0) {
                val read = try { body.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()) }
                    catch (error: java.io.IOException) { throw UpstreamFailed(error) }
                if (read < 0) return
                if (read == 0) continue
                write(buffer, read)
                // Do not hold a small init box/audio packet until the 64 KiB output fills.
                // Flush only the first packet; retain batching for steady-state throughput.
                position += read
                remaining -= read
                if (!bodyStarted) {
                    flush()
                    bodyStarted = true
                    firstBodyMs = (System.nanoTime() - openedAt) / 1_000_000
                    reportTiming("first_body")
                }
                if (!prefetched && position >= prefetchAt && shouldPrefetch(System.nanoTime() - openedAt)) {
                    prefetched = true
                    prefetch(next!!.first, next.second)
                }
            }
        }

        private fun write(bytes: ByteArray, length: Int = bytes.size) =
            try { output.write(bytes, 0, length) } catch (error: java.io.IOException) { throw DownstreamClosed(error) }

        private fun flush() = try { output.flush() } catch (error: java.io.IOException) { throw DownstreamClosed(error) }

        private fun reportTiming(stage: String) {
            // Observability must never interrupt delivery or replace the original exception.
            runBestEffort { onTransferTiming(RelayTransferTiming(stage, openedAt, start, headOnly,
                upstreamRequests, position - start, headersMs, firstBodyMs, launchStartedNs)) }
        }
    }

    private enum class Step { CONTINUE, COMPLETE, STOP }

    /** Fetching ahead is for streaming connections only, not for probes. */
    internal fun shouldPrefetch(connectedNanos: Long): Boolean = connectedNanos >= PREFETCH_AFTER_NS

    /** An upstream range requested ahead of time on [prefetcher]. */
    private inner class Prefetch(val from: Long, private val call: Call) {
        private val response = RelayPrefetchResult<Response>()

        init {
            prefetcher.execute {
                // Publication owns the response until await transfers ownership. A
                // cancellation racing with execute's return closes the late response.
                try { response.publish(call.execute()) }
                catch (error: Exception) { response.fail(error) }
            }
        }

        fun await(): Response = try {
            response.await()
        } catch (error: java.io.IOException) {
            cancel()
            throw error
        }

        fun cancel() {
            // Mark the response abandoned before cancelling the underlying call.
            response.cancel()
            call.cancel()
        }
    }

    private class UpstreamFailed(cause: java.io.IOException) : Exception(cause)
    private class DownstreamClosed(cause: java.io.IOException) : Exception(cause)

    private val prefetcher = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "stream-relay-prefetch").apply { isDaemon = true }
    }

    private fun line(input: InputStream): String {
        val result = StringBuilder()
        while (result.length < 8192) {
            val ch = input.read()
            if (ch < 0) throw java.io.EOFException()
            if (ch == 10) return result.toString().trimEnd('\r')
            result.append(ch.toChar())
        }
        throw java.io.IOException("Header too large")
    }

    private fun status(output: OutputStream, code: Int, message: String) {
        output.write("HTTP/1.1 $code $message\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    companion object {
        /** yt-dlp's chunk size for googlevideo; larger single requests get throttled or dropped. */
        const val DEFAULT_CHUNK_BYTES = 10L * 1024 * 1024
        const val FIRST_CHUNK_BYTES = 1L * 1024 * 1024
        /** Resumes in a row before the player's connection is ended. */
        const val MAX_RETRIES = 3
        const val RETRY_BACKOFF_MS = 250L
        const val PREFETCH_AFTER_NS = 250_000_000L
        /** A few genuinely renewed URLs are enough; rejected signatures must not create an unbounded loop. */
        const val MAX_RENEWALS_PER_WINDOW = 2
        const val RENEW_INTERVAL_NS = 30_000_000_000L

        /** `bytes=S-` or `bytes=S-E` → (S, E?); suffix ranges and lists are not used by players. */
        internal fun parseRange(header: String?): Pair<Long, Long?>? {
            val spec = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) }?.substring(6)?.trim() ?: return null
            if (spec.contains(',')) return null
            val start = spec.substringBefore('-').trim().toLongOrNull() ?: return null
            val endText = spec.substringAfter('-', "").trim()
            val end = if (endText.isEmpty()) null else endText.toLongOrNull() ?: return null
            if (start < 0 || start == Long.MAX_VALUE || (end != null && end < start)) return null
            // The final representable byte index is MAX_VALUE - 1.
            return start to end?.coerceAtMost(Long.MAX_VALUE - 1)
        }
    }
}
