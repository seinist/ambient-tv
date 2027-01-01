package com.ambient.tv.x

import android.os.Bundle
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
 *
 * "Sign in with Google" (and Apple) on x.com opens its own window and reports back to x.com
 * through `window.opener` before closing itself. Such windows open here as a second WebView
 * over the login page; without that, the provider's page replaced x.com in the one WebView,
 * had no opener to report to and stayed blank, so the sign-in never finished.
 */
@AndroidEntryPoint
class XLoginActivity : ComponentActivity() {
    @Inject lateinit var client: XClient
    @Inject lateinit var accounts: XAccountStore
    /** Phone side of the TV's QR sign-in: where to send the session, and the key to seal it with. */
    private var relay: String? = null
    private var relaySecret: String? = null
    private var webView: WebView? = null
    /** Sign-in windows (Google, Apple) open over x.com, newest last; each keeps its opener. */
    private val popups = ArrayList<WebView>()
    private val retiredViews = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<WebView, Boolean>())
    private var container: FrameLayout? = null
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
        val view = loginWebView()
        CookieManager.getInstance().setAcceptCookie(true)
        webView = view
        val root = PointerIconFrameLayout(this).apply { addView(view, fullSize()) }
        container = root
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val window = popups.lastOrNull()
                when {
                    window != null && window.canGoBack() -> window.goBack()
                    window != null -> closePopup(window)
                    webView?.canGoBack() == true -> webView?.goBack()
                    else -> { setResult(RESULT_CANCELED); finish() }
                }
            }
        })
        // Already signed in for the TV's request: only the question shows, x.com is not loaded.
        if (!completing) view.loadUrl(LOGIN_URL)
        // Some sign-in steps finish without a new page load; look for the cookie now and then too.
        watcher = lifecycleScope.launch {
            while (isActive) { delay(1_500); checkCookies() }
        }
    }

    /** A WebView for x.com or a sign-in window it opens; both share the app's cookie store. */
    private fun loginWebView(): WebView = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        // Google's and Apple's sign-in open in their own window and answer through window.opener.
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { checkCookies() }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // Several popup WebViews may share the same renderer. Retire only
                // the one named by Android and let each affected callback finish.
                popups.remove(view)
                if (webView === view) webView = null
                retireView(view)
                Timber.tag("X").w("Login WebView renderer gone (crash=%b)", detail.didCrash())
                if (!isFinishing && !completing) {
                    watcher?.cancel()
                    android.widget.Toast.makeText(this@XLoginActivity, com.ambient.tv.R.string.error_generic, android.widget.Toast.LENGTH_LONG).show()
                    setResult(RESULT_CANCELED)
                    finish()
                }
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val root = container ?: return false
                // Windows stack: a window opened by a sign-in window keeps that one as its opener.
                if (popups.size >= MAX_POPUPS) return false
                val window = loginWebView()
                popups += window
                root.addView(window, fullSize())
                window.requestFocus()
                transport.webView = window
                resultMsg.sendToTarget()
                Timber.tag("X").i("X sign-in window opened (user gesture: %s)", isUserGesture)
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (window != null && window in popups) {
                    Timber.tag("X").i("X sign-in window closed by the page")
                    closePopup(window)
                }
            }
        }
    }

    private fun closePopup(window: WebView) {
        if (!popups.remove(window)) return
        container?.removeView(window)
        window.stopLoading()
        // Not destroyed inside its own callback (onCloseWindow); a frame later is safe.
        android.os.Handler(android.os.Looper.getMainLooper()).post { retireView(window) }
        (popups.lastOrNull() ?: webView)?.requestFocus()
        // The provider window may have been the last step; x.com then sets its cookie.
        checkCookies()
    }

    private fun retireView(view: WebView) {
        if (!retiredViews.add(view)) return
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
    }

    private fun fullSize() = FrameLayout.LayoutParams(
        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)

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
        container?.removeAllViews()
        popups.forEach(::retireView)
        popups.clear()
        container = null
        webView?.let(::retireView)
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val LOGIN_URL = "https://x.com/i/flow/login"
        /** Enough for a provider window and one step it opens itself; anything beyond is refused. */
        private const val MAX_POPUPS = 2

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
