package com.youtubelite.app.session

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import com.youtubelite.app.data.CookieCodec
import com.youtubelite.app.data.CookieRenewer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens YouTube in a WebView that is never shown. The login lives in the WebView itself, and the page
 * replaces old cookies with new ones by itself, as in any browser.
 */
class WebViewCookieRenewer(private val context: Context) : CookieRenewer {

    override suspend fun fetchFreshCookies(): String = withContext(Dispatchers.Main) {
        if (!CookieCodec.hasLogin(YouTubeCookies.read())) return@withContext ""
        // A missing system WebView (while it updates, for example) must not crash the app.
        val web = runCatching { WebView(context) }.getOrNull() ?: return@withContext ""
        try {
            val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) { load(web) } ?: false
            if (!loaded) return@withContext ""
            delay(ROTATION_WAIT_MS)
            CookieManager.getInstance().flush()
            YouTubeCookies.read()
        } finally {
            web.destroy()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(web: WebView): Boolean {
        val done = CompletableDeferred<Boolean>()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkImage = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                done.complete(YouTubeCookies.isYouTubePage(url))
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                done.complete(false)
                return true
            }
        }
        web.loadUrl(YouTubeCookies.HOME_URL)
        return done.await()
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 40_000L
        /** A script replaces them right after the page loads. */
        const val ROTATION_WAIT_MS = 5_000L
    }
}
