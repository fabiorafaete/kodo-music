package com.youtubelite.app.data

import android.content.Context

/** Onde a sessão fica guardada entre uma abertura e outra (inclusive depois de reiniciar o celular). */
interface SessionStore {
    fun save(cookies: String)
    fun load(): String
    fun clear()
    var lastRenewalMs: Long
}

class CookieStorage(context: Context) : SessionStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(cookies: String) {
        prefs.edit().putString(KEY_COOKIES, cookies).apply()
    }

    override fun load(): String = prefs.getString(KEY_COOKIES, "").orEmpty()

    override fun clear() {
        prefs.edit().remove(KEY_COOKIES).remove(KEY_RENEWED).apply()
    }

    override var lastRenewalMs: Long
        get() = prefs.getLong(KEY_RENEWED, 0L)
        set(value) = prefs.edit().putLong(KEY_RENEWED, value).apply()

    private companion object {
        const val PREFS_NAME = "yt_lite_session"
        const val KEY_COOKIES = "youtube_cookies"
        const val KEY_RENEWED = "last_renewal_ms"
    }
}
