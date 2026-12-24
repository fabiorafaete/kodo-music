package com.youtubelite.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Gets new cookies without showing anything; returns empty if it cannot. */
fun interface CookieRenewer {
    suspend fun fetchFreshCookies(): String
}

/**
 * Owner of the session: restores it on start, keeps what the server renews and, from time to time,
 * fetches new cookies silently.
 */
class SessionManager(
    private val repo: MediaRepository,
    private val store: SessionStore,
    private val renewer: CookieRenewer,
    private val accounts: AccountNames,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val renewLock = Mutex()

    val isConnected: Boolean get() = repo.getSessionStatus().connected

    /** The last known name; empty if there is none. */
    val accountName: String get() = store.accountName

    /** Asks for the name again. A failure keeps the known one. */
    fun refreshAccountName(): String {
        val cookies = store.load()
        if (cookies.isBlank()) return ""
        val name = accounts.nameOf(cookies)
        // Check again: the person may have changed the account while waiting.
        val sameAccount = CookieCodec.accountKey(store.load()) == CookieCodec.accountKey(cookies)
        if (name.isNotBlank() && sameAccount) store.accountName = name
        return store.accountName
    }

    fun restore() {
        val saved = store.load()
        if (saved.isNotBlank()) repo.setCookies(saved)
    }

    /** Login made by the person: replaces the whole session. */
    fun connect(cookies: String): Boolean {
        if (!CookieCodec.hasLogin(cookies)) return false
        repo.clearCookies()
        store.accountName = "" // it may be another account
        apply(cookies)
        return true
    }

    fun disconnect() {
        store.clear()
        repo.clearCookies()
    }

    /** The server replaces some cookies on every answer; keep them, not the old ones. */
    fun persistRotated() {
        val current = CookieCodec.parseNativeDump(repo.getCookies())
        // Without a saved session, the person disconnected while a request was still running.
        val saved = store.load()
        if (saved.isBlank() || !CookieCodec.hasLogin(current)) return
        if (CookieCodec.parseHeader(saved) != current) store.save(CookieCodec.toHeader(current))
    }

    suspend fun renewIfStale(): Boolean =
        clock() - store.lastRenewalMs >= RENEW_INTERVAL_MS && renew()

    /** Renews now. Simultaneous requests wait for the first one and use its result. */
    suspend fun renew(): Boolean {
        val askedAt = clock()
        return renewLock.withLock {
            if (store.load().isBlank()) return@withLock false
            if (store.lastRenewalMs > askedAt) return@withLock true
            val fresh = renewer.fetchFreshCookies()
            // Check again: the person may have disconnected while waiting.
            if (!CookieCodec.hasLogin(fresh) || store.load().isBlank()) return@withLock false
            apply(fresh)
            true
        }
    }

    /** Loads a page; if the server says the session expired, renews it and tries once more. */
    suspend fun loadPage(source: ListSource, cursor: String): SearchPage {
        var page = repo.loadPage(source, cursor)
        if (page.needsLogin && store.load().isNotBlank() && renew()) {
            page = repo.loadPage(source, cursor)
        }
        persistRotated()
        return page
    }

    private fun apply(cookies: String) {
        repo.setCookies(cookies)
        store.save(cookies)
        store.lastRenewalMs = clock()
    }

    companion object {
        const val RENEW_INTERVAL_MS = 6 * 60 * 60 * 1000L
    }
}
