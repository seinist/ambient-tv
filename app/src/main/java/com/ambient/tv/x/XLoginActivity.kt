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
    private var webView: WebView? = null
    private var watcher: Job? = null
    private var completing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        view.loadUrl(LOGIN_URL)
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
                .onSuccess { setResult(RESULT_OK); finish() }
                .onFailure { failure ->
                    Timber.tag("X").w("X sign-in could not be confirmed: %s", failure.message)
                    completing = false
                    setResult(RESULT_CANCELED)
                    finish()
                }
        }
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
