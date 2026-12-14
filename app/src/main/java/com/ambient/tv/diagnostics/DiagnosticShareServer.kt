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
 * [LIFETIME_MS] or [stop].
 */
class DiagnosticShareServer private constructor(
    private val server: ServerSocket,
    private val token: String,
    private val payload: ByteArray,
    private val fileName: String,
    private val contentType: String,
    val url: String,
) {
    @Volatile private var stopped = false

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
        val path = requestLine.split(' ').getOrNull(1).orEmpty()
        val out = socket.getOutputStream()
        if (path.removePrefix("/").substringBefore('/') == token) {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${payload.size}\r\n" +
                "Content-Disposition: attachment; filename=\"$fileName\"\r\nCache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
        } else {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        }
        out.flush()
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
        fun start(context: Context): DiagnosticShareServer? = startServing(context, LOG_FILE_NAME, "application/zip") {
            ByteArrayOutputStream().also { DiagnosticLog.export(it) }.toByteArray()
        }

        /** The redacted crash report, as in "Absturzbericht teilen". Null also without a recorded crash. */
        fun startCrashReport(context: Context): DiagnosticShareServer? =
            startServing(context, CRASH_FILE_NAME, "text/plain; charset=utf-8") { CrashReports.report()?.toByteArray(Charsets.UTF_8) }

        private fun startServing(context: Context, fileName: String, contentType: String, payload: () -> ByteArray?): DiagnosticShareServer? {
            val address = com.ambient.tv.spotify.SpotifyQrLoginServer.lanAddress(context) ?: return null
            val bytes = payload() ?: return null
            val token = UUID.randomUUID().toString().replace("-", "")
            val socket = runCatching { ServerSocket(0, 4, address) }.getOrNull() ?: return null
            val url = "http://${address.hostAddress}:${socket.localPort}/$token/$fileName"
            return DiagnosticShareServer(socket, token, bytes, fileName, contentType, url).also { share ->
                Thread({ share.acceptLoop() }, "diagnostic-share-accept").apply { isDaemon = true; start() }
            }
        }
    }
}
