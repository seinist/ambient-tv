package com.ambient.tv.x

import android.content.Context
import com.ambient.tv.spotify.SpotifyQrLoginServer
import com.ambient.tv.spotify.escapeHtml
import com.ambient.tv.spotify.readRequestHead
import com.ambient.tv.util.runBestEffort
import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * TV sign-in with the phone, like Spotify's QR sign-in. The QR code carries
 * `http://<tv>:<port>/x/<token>#<secret>`: the phone's browser loads a small page from the TV
 * that hands the secret (a URL fragment, never sent over the network) to the Ambient TV app on
 * the phone (`ambienttv://x-login`). The app signs in on x.com there, or uses its existing
 * session, asks before sending, and returns the session encrypted with the secret
 * (AES-GCM) to `/x/<token>/session`. Nothing readable crosses the LAN.
 */
object XQrCrypto {
    private val random = SecureRandom()

    fun newSecret(): String = ByteArray(32).also(random::nextBytes).let(::encode)

    fun seal(secret: String, plain: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(secret), GCMParameterSpec(128, iv))
        return encode(iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    fun open(secret: String, sealed: String): String? = runCatching {
        val bytes = Base64.getUrlDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(secret), GCMParameterSpec(128, bytes, 0, 12))
        String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }.getOrNull()

    private fun key(secret: String) =
        SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8)), "AES")

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Only a plain-HTTP address on the local network may receive a session (never a site on the internet). */
    fun acceptableRelay(url: String): Boolean = runCatching {
        val uri = URI(url)
        val host = uri.host ?: return false
        uri.scheme == "http" && uri.userInfo == null && host.split('.').let { parts ->
            parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 } && run {
                val a = parts[0].toInt(); val b = parts[1].toInt()
                a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
            }
        } && uri.path.matches(Regex("""/x/[A-Za-z0-9_-]{16,}/session"""))
    }.getOrDefault(false)
}

class XQrLoginServer private constructor(
    private val server: ServerSocket,
    private val token: String,
    private val secret: String,
    private val onSession: (authToken: String, csrf: String?, userId: String?) -> Boolean,
    lifetimeMs: Long,
) : Closeable {
    val url: String = "http://${server.inetAddress.hostAddress}:${server.localPort}/x/$token#$secret"
    private val deadline = System.currentTimeMillis() + lifetimeMs
    /** At most a few requests at a time; anything else on the LAN cannot pile up threads. */
    private val active = java.util.concurrent.atomic.AtomicInteger()

    init {
        server.soTimeout = 1_000
        Thread({ acceptLoop() }, "x-qr-login").apply { isDaemon = true; start() }
    }

    private fun acceptLoop() {
        while (!server.isClosed && System.currentTimeMillis() < deadline) {
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { return }
            if (active.incrementAndGet() > MAX_REQUESTS) { active.decrementAndGet(); runBestEffort { socket.close() }; continue }
            Thread({ try { runBestEffort { socket.use(::serve) } } finally { active.decrementAndGet() } }, "x-qr-request")
                .apply { isDaemon = true; start() }
        }
        close()
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        val parts = readRequestHead(socket.getInputStream()).split(' ')
        if (parts.size < 2 || parts[0] != "GET") return respond(socket, 405, "Method Not Allowed", "")
        val target = parts[1]
        val path = target.substringBefore('?')
        when (path) {
            "/x/$token" -> respond(socket, 200, "OK", landingPage(path))
            "/x/$token/session" -> {
                val sealed = target.substringAfter("d=", "").substringBefore('&')
                val payload = XQrCrypto.open(secret, sealed)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                val ok = payload != null && payload.optString("a").isNotBlank() &&
                    onSession(payload.optString("a"), payload.optString("c").ifBlank { null }, payload.optString("t").ifBlank { null })
                respond(socket, 200, "OK", if (ok) "ok" else "failed")
            }
            else -> respond(socket, 404, "Not Found", "")
        }
    }

    /** Opens the Ambient TV app with the relay address and the secret from the fragment. */
    private fun landingPage(path: String): String {
        val relay = "http://${server.inetAddress.hostAddress}:${server.localPort}$path/session"
        return """<!doctype html><html><head><meta charset="utf-8">
            |<meta name="viewport" content="width=device-width,initial-scale=1"><title>Ambient TV · X</title>
            |<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#121212;
            |color:#fff;font:16px/1.5 system-ui,sans-serif;text-align:center;padding:0 16px}a{color:#fff;font-weight:600}</style></head>
            |<body><main><h1>Ambient TV · X</h1><p id="m">…</p><p><a id="o" href="#">Ambient TV</a></p></main>
            |<script>var k=location.hash.substring(1);var u='ambienttv://x-login?cb='+encodeURIComponent('${escapeHtml(relay)}')+'&k='+encodeURIComponent(k);
            |document.getElementById('o').href=u;document.getElementById('m').textContent=k?'Ambient TV app on this phone required.':'Invalid code.';
            |if(k)location.href=u;</script></body></html>""".trimMargin()
    }

    private fun respond(socket: Socket, status: Int, reason: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        socket.getOutputStream().apply {
            write(("HTTP/1.1 $status $reason\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
    }

    override fun close() { runBestEffort { server.close() } }

    companion object {
        private const val MAX_REQUESTS = 4

        fun start(
            context: Context,
            lifetimeMs: Long,
            onSession: (authToken: String, csrf: String?, userId: String?) -> Boolean,
        ): XQrLoginServer? {
            val address = SpotifyQrLoginServer.lanAddress(context) ?: return null
            val token = XQrCrypto.newSecret().take(22)
            return runCatching { XQrLoginServer(ServerSocket(0, 4, address), token, XQrCrypto.newSecret(), onSession, lifetimeMs) }.getOrNull()
        }
    }
}
