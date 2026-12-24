package com.youtubelite.app.session

import android.webkit.CookieManager
import com.youtubelite.app.data.CookieCodec
import java.net.URI

/** Reads the YouTube cookies kept by the WebView. */
object YouTubeCookies {
    const val HOME_URL = "https://www.youtube.com/"
    private const val MUSIC_URL = "https://music.youtube.com/"

    fun read(): String {
        val cm = CookieManager.getInstance()
        return CookieCodec.merge(cm.getCookie(MUSIC_URL).orEmpty(), cm.getCookie(HOME_URL).orEmpty())
    }

    /** True only on pages of YouTube itself (not on the Google login screens). */
    fun isYouTubePage(url: String?): Boolean {
        val uri = runCatching { URI(url.orEmpty().substringBefore('?').substringBefore('#')) }.getOrNull()
        val host = uri?.host?.lowercase() ?: return false
        return uri.scheme == "https" && host != "accounts.youtube.com" &&
            (host == "youtube.com" || host.endsWith(".youtube.com"))
    }
}
