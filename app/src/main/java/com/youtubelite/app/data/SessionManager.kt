package com.youtubelite.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Obtém cookies novos sem mostrar nada na tela; devolve vazio se não conseguir. */
fun interface CookieRenewer {
    suspend fun fetchFreshCookies(): String
}

/**
 * Dona da sessão: restaura ao abrir, guarda o que o servidor renovar e, de tempos em tempos,
 * busca cookies novos em silêncio.
 */
class SessionManager(
    private val repo: MediaRepository,
    private val store: SessionStore,
    private val renewer: CookieRenewer,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val renewLock = Mutex()

    val isConnected: Boolean get() = repo.getSessionStatus().connected

    fun restore() {
        val saved = store.load()
        if (saved.isNotBlank()) repo.setCookies(saved)
    }

    /** Login feito pela pessoa: troca a sessão inteira. */
    fun connect(cookies: String): Boolean {
        if (!CookieCodec.hasLogin(cookies)) return false
        repo.clearCookies()
        apply(cookies)
        return true
    }

    fun disconnect() {
        store.clear()
        repo.clearCookies()
    }

    /** O servidor troca alguns cookies a cada resposta; guarda para não voltar com os antigos. */
    fun persistRotated() {
        val current = CookieCodec.parseNativeDump(repo.getCookies())
        // Sem sessão guardada, a pessoa desconectou enquanto um pedido ainda estava no ar.
        val saved = store.load()
        if (saved.isBlank() || !CookieCodec.hasLogin(current)) return
        if (CookieCodec.parseHeader(saved) != current) store.save(CookieCodec.toHeader(current))
    }

    suspend fun renewIfStale(): Boolean =
        clock() - store.lastRenewalMs >= RENEW_INTERVAL_MS && renew()

    /** Renova já. Pedidos simultâneos esperam o primeiro e aproveitam o resultado dele. */
    suspend fun renew(): Boolean {
        val askedAt = clock()
        return renewLock.withLock {
            if (store.load().isBlank()) return@withLock false
            if (store.lastRenewalMs > askedAt) return@withLock true
            val fresh = renewer.fetchFreshCookies()
            // Confere de novo: a pessoa pode ter desconectado durante a espera.
            if (!CookieCodec.hasLogin(fresh) || store.load().isBlank()) return@withLock false
            apply(fresh)
            true
        }
    }

    /** Carrega uma página; se o servidor disser que a sessão venceu, renova e tenta mais uma vez. */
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
