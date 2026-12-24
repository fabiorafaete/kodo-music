package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.data.CookieCodec
import com.youtubelite.app.databinding.ActivityConnectWebviewBinding
import com.youtubelite.app.session.YouTubeCookies

/** Página de login do Google. Assim que o login termina, guarda a sessão e se fecha sozinha. */
class ConnectWebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConnectWebviewBinding
    private var completed = false
    private var loadFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityConnectWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.connectRoot.avoidSystemBars()

        binding.btnCloseWebView.setOnClickListener { cancel() }
        binding.btnRetryConnect.setOnClickListener { openLogin() }
        onBackPressedDispatcher.addCallback(this) {
            if (binding.webViewConnect.canGoBack()) binding.webViewConnect.goBack() else cancel()
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        // Start clean (incognito-like): clear prior session cookies before opening login
        cm.removeAllCookies {
            cm.flush()
            if (!isDestroyed) setupAndLoadWebView()
        }
    }

    private fun cancel() {
        setResult(RESULT_CANCELED)
        finish()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupAndLoadWebView() {
        val wv = binding.webViewConnect
        wv.clearCache(true)
        wv.clearHistory()

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_NO_CACHE
        }

        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        wv.webViewClient = object : WebViewClient() {
            // Só páginas da internet: um link para outro aplicativo mostraria erro aqui dentro.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https"

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                binding.pbConnect.isVisible = true
            }

            // A página do YouTube já respondeu: os cookies da conta estão completos.
            override fun onPageCommitVisible(view: WebView, url: String?) = captureLogin(url)

            override fun onPageFinished(view: WebView, url: String?) {
                binding.pbConnect.isVisible = false
                if (!loadFailed) captureLogin(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showError()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                cancel()
                return true
            }
        }
        openLogin()
    }

    private fun openLogin() {
        loadFailed = false
        binding.panelConnectError.isVisible = false
        binding.webViewConnect.isVisible = true
        binding.webViewConnect.loadUrl(LOGIN_URL)
    }

    private fun showError() {
        loadFailed = true
        binding.webViewConnect.isVisible = false
        binding.panelConnectError.isVisible = true
        binding.tvConnectError.setText(R.string.connect_failed)
    }

    private fun captureLogin(url: String?) {
        if (completed || !YouTubeCookies.isYouTubePage(url)) return
        val cookies = YouTubeCookies.read()
        if (!CookieCodec.hasLogin(cookies)) return
        completed = YoutubeLiteApp.from(this).session.connect(cookies)
        if (!completed) return
        CookieManager.getInstance().flush()
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        binding.webViewConnect.destroy()
        super.onDestroy()
    }

    private companion object {
        const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?service=youtube" +
            "&continue=https%3A%2F%2Fwww.youtube.com%2F"
    }
}
