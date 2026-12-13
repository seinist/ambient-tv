package com.ambient.tv.x

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.ambient.tv.ui.input.PointerIconFrameLayout
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Signs in to X on x.com's own login page in a WebView. Ambient TV never sees the password:
 * once x.com has set its session cookie, the cookie is taken over and the page closes.
 */
@AndroidEntryPoint
class XLoginActivity : ComponentActivity() {
    @Inject lateinit var client: XClient
    @Inject lateinit var accounts: XAccountStore
    /** Phone side of the TV's QR sign-in: where to send the session, and the key to seal it with. */
    private var relay: String? = null
    private var relaySecret: String? = null
    private var webView: WebView? = null
    private var watcher: Job? = null
    private var completing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.takeIf { it.scheme == "ambienttv" && it.host == "x-login" }?.let { link ->
            val target = link.getQueryParameter("cb")
            val secret = link.getQueryParameter("k")
            if (target == null || secret.isNullOrBlank() || !XQrCrypto.acceptableRelay(target)) {
                android.widget.Toast.makeText(this, com.ambient.tv.R.string.x_qr_invalid, android.widget.Toast.LENGTH_LONG).show()
                finish()
                return
            }
            relay = target
            relaySecret = secret
            // Already signed in on this phone: no second sign-in, only the question.
            accounts.current()?.let { session ->
                completing = true
                confirmAndSend(session)
            }
        }
        val view = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) { checkCookies() }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        webView = view
        setContentView(PointerIconFrameLayout(this).apply {
            addView(view, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (view.canGoBack()) view.goBack() else { setResult(RESULT_CANCELED); finish() }
            }
        })
        // Already signed in for the TV's request: only the question shows, x.com is not loaded.
        if (!completing) view.loadUrl(LOGIN_URL)
        // Some sign-in steps finish without a new page load; look for the cookie now and then too.
        watcher = lifecycleScope.launch {
            while (isActive) { delay(1_500); checkCookies() }
        }
    }

    private fun checkCookies() {
        if (completing) return
        val cookies = xCookies() ?: return
        val auth = cookies["auth_token"]?.takeIf { it.isNotBlank() } ?: return
        completing = true
        val twid = cookies["twid"]?.let { java.net.URLDecoder.decode(it, "UTF-8").trim('"').removePrefix("u=") }
        lifecycleScope.launch {
            client.sessionFromAuthToken(auth, cookies["ct0"], twid)
                .onSuccess { session -> if (relay != null) confirmAndSend(session) else { setResult(RESULT_OK); finish() } }
                .onFailure { failure ->
                    Timber.tag("X").w("X sign-in could not be confirmed: %s", failure.message)
                    completing = false
                    setResult(RESULT_CANCELED)
                    finish()
                }
        }
    }

    /** Asks before anything leaves the phone, then hands the sealed session to the TV. */
    private fun confirmAndSend(session: XSession) {
        val target = relay ?: return
        val secret = relaySecret ?: return
        val host = runCatching { java.net.URI(target).host }.getOrNull().orEmpty()
        android.app.AlertDialog.Builder(this)
            .setTitle(com.ambient.tv.R.string.x_qr_send_title)
            .setMessage(getString(com.ambient.tv.R.string.x_qr_send_message, host))
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setPositiveButton(com.ambient.tv.R.string.x_qr_send) { _, _ ->
                lifecycleScope.launch {
                    val payload = org.json.JSONObject()
                        .put("a", session.authToken).put("c", session.csrfToken).put("t", session.userId.orEmpty()).toString()
                    val sent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            val url = java.net.URL(target + "?d=" + XQrCrypto.seal(secret, payload))
                            (url.openConnection() as java.net.HttpURLConnection).run {
                                connectTimeout = 8_000; readTimeout = 30_000
                                try { inputStream.bufferedReader().readText().trim() == "ok" } finally { disconnect() }
                            }
                        }.getOrDefault(false)
                    }
                    android.widget.Toast.makeText(this@XLoginActivity,
                        if (sent) com.ambient.tv.R.string.x_qr_sent else com.ambient.tv.R.string.x_sign_in_failed,
                        android.widget.Toast.LENGTH_LONG).show()
                    finish()
                }
            }
            .show()
    }

    override fun onDestroy() {
        watcher?.cancel()
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val LOGIN_URL = "https://x.com/i/flow/login"

        internal fun xCookies(): Map<String, String>? =
            CookieManager.getInstance().getCookie("https://x.com")?.split(';')?.mapNotNull { part ->
                part.trim().split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
            }?.toMap()

        /** Forgets x.com's session in the WebView too, so the next sign-in starts fresh. */
        fun clearCookies() {
            val manager = CookieManager.getInstance()
            listOf("auth_token", "ct0", "twid", "kdt", "att").forEach { name ->
                manager.setCookie("https://x.com", "$name=; Max-Age=0; Path=/; Domain=.x.com")
                manager.setCookie("https://x.com", "$name=; Max-Age=0; Path=/")
            }
            manager.flush()
        }
    }
}
