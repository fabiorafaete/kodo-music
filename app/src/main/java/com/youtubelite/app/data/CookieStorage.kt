package com.youtubelite.app.data

import android.content.Context

/** Where the session is kept between launches (also after the phone restarts). */
interface SessionStore {
    fun save(cookies: String)
    fun load(): String
    fun clear()
    var lastRenewalMs: Long

    /** Shown on the screen even without network. */
    var accountName: String
}

class CookieStorage(context: Context) : SessionStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(cookies: String) {
        prefs.edit().putString(KEY_COOKIES, cookies).apply()
    }

    override fun load(): String = prefs.getString(KEY_COOKIES, "").orEmpty()

    override fun clear() {
        prefs.edit().remove(KEY_COOKIES).remove(KEY_RENEWED).remove(KEY_ACCOUNT).apply()
    }

    override var lastRenewalMs: Long
        get() = prefs.getLong(KEY_RENEWED, 0L)
        set(value) = prefs.edit().putLong(KEY_RENEWED, value).apply()

    override var accountName: String
        get() = prefs.getString(KEY_ACCOUNT, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ACCOUNT, value).apply()

    private companion object {
        const val PREFS_NAME = "yt_lite_session"
        const val KEY_COOKIES = "youtube_cookies"
        const val KEY_ACCOUNT = "account_name"
        const val KEY_RENEWED = "last_renewal_ms"
    }
}
