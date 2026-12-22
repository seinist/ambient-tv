package com.ambient.tv.diagnostics

import android.content.Context
import com.ambient.tv.util.runBestEffort
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID

/**
 * Offers one diagnostic file (the log ZIP or the crash report) for download on the home network,
 * for TVs without a reachable download folder: a phone or PC opens the shown address (or scans its
 * QR code). The URL carries a random token, only that file is served, and the server stops after
 * [LIFETIME_MS] or [stop]. [onDelivered] fires once, when the file was first sent completely.
 */
class DiagnosticShareServer private constructor(
    private val server: ServerSocket,
    private val token: String,
    private val payload: ByteArray,
    private val fileName: String,
    private val contentType: String,
    val url: String,
    private val onDelivered: () -> Unit,
) {
    @Volatile private var stopped = false
    private val delivered = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun acceptLoop() {
        val deadline = System.currentTimeMillis() + LIFETIME_MS
        server.soTimeout = 1_000
        while (!stopped && System.currentTimeMillis() < deadline) {
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            Thread({ socket.use { serve(it) } }, "diagnostic-share").apply { isDaemon = true; start() }
        }
        stop()
    }

    private fun serve(socket: java.net.Socket) = runCatching {
        socket.soTimeout = 5_000
        val requestLine = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
        val method = requestLine.substringBefore(' ')
        val path = requestLine.split(' ').getOrNull(1).orEmpty()
        val out = socket.getOutputStream()
        if (path.removePrefix("/").substringBefore('/') == token) {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${payload.size}\r\n" +
                "Content-Disposition: attachment; filename=\"$fileName\"\r\nCache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
            // A HEAD (link preview, download manager probing the size) gets the headers only
            // and does not count as a download.
            if (method == "HEAD") {
                out.flush()
                return@runCatching
            }
            out.write(payload)
            out.flush()
            // Only a body the client took completely counts: an aborted download throws above.
            if (delivered.compareAndSet(false, true)) runBestEffort { onDelivered() }
        } else {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }

    fun stop() {
        stopped = true
        runBestEffort { server.close() }
    }

    companion object {
        const val LIFETIME_MS = 10 * 60_000L
        private const val LOG_FILE_NAME = "ambient-tv-log.zip"
        private const val CRASH_FILE_NAME = "ambient-tv-crash.txt"

        /** The full log ZIP. Null without a Wi-Fi/Ethernet LAN address (the phone could not reach it). */
        fun start(context: Context, onDelivered: () -> Unit = {}): DiagnosticShareServer? = startServing(context, LOG_FILE_NAME, "application/zip", onDelivered) {
            ByteArrayOutputStream().also { DiagnosticLog.export(it) }.toByteArray()
        }

        /** The redacted crash report, as in "Absturzbericht teilen". Null also without a recorded crash. */
        fun startCrashReport(context: Context, onDelivered: () -> Unit = {}): DiagnosticShareServer? =
            startServing(context, CRASH_FILE_NAME, "text/plain; charset=utf-8", onDelivered) { CrashReports.report()?.toByteArray(Charsets.UTF_8) }

        private fun startServing(
            context: Context, fileName: String, contentType: String, onDelivered: () -> Unit, payload: () -> ByteArray?,
        ): DiagnosticShareServer? {
            val address = com.ambient.tv.spotify.SpotifyQrLoginServer.lanAddress(context) ?: return null
            val bytes = payload() ?: return null
            return serve(address, bytes, fileName, contentType, onDelivered)
        }

        internal fun serve(
            address: java.net.InetAddress, bytes: ByteArray, fileName: String, contentType: String, onDelivered: () -> Unit,
        ): DiagnosticShareServer? {
            val token = UUID.randomUUID().toString().replace("-", "")
            val socket = runCatching { ServerSocket(0, 4, address) }.getOrNull() ?: return null
            val url = "http://${address.hostAddress}:${socket.localPort}/$token/$fileName"
            return DiagnosticShareServer(socket, token, bytes, fileName, contentType, url, onDelivered).also { share ->
                Thread({ share.acceptLoop() }, "diagnostic-share-accept").apply { isDaemon = true; start() }
            }
        }
    }
}
