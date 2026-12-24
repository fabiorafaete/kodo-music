package com.youtubelite.app.session

import android.webkit.CookieManager
import com.youtubelite.app.data.CookieCodec
import java.net.URI

/** Leitura dos cookies do YouTube guardados pelo WebView. */
object YouTubeCookies {
    const val HOME_URL = "https://www.youtube.com/"
    private const val MUSIC_URL = "https://music.youtube.com/"

    fun read(): String {
        val cm = CookieManager.getInstance()
        return CookieCodec.merge(cm.getCookie(MUSIC_URL).orEmpty(), cm.getCookie(HOME_URL).orEmpty())
    }

    /** Verdadeiro só em páginas do próprio YouTube (não nas telas de login do Google). */
    fun isYouTubePage(url: String?): Boolean {
        val uri = runCatching { URI(url.orEmpty().substringBefore('?').substringBefore('#')) }.getOrNull()
        val host = uri?.host?.lowercase() ?: return false
        return uri.scheme == "https" && host != "accounts.youtube.com" &&
            (host == "youtube.com" || host.endsWith(".youtube.com"))
    }
}
