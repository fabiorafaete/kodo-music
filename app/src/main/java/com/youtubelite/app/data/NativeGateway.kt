package com.youtubelite.app.data

import com.youtubelite.app.nativebridge.NativeBridge
import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Única porta para a biblioteca nativa. Toda chamada volta com uma resposta: biblioteca ausente,
 * resposta nula, exceção ou demora viram um erro com código, nunca um fechamento do app.
 */
class NativeGateway(
    private val native: BridgePort = JniBridge,
    private val limits: Limits = Limits(),
    private val threads: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "native").apply { isDaemon = true }
    }
) : BridgePort {

    /** A biblioteca já tem limites por pedido de rede; estes cobrem a soma das tentativas dela. */
    data class Limits(val extractMs: Long = 60_000, val listMs: Long = 45_000, val actionMs: Long = 30_000)

    fun init(configDir: String, localeTag: String): Boolean =
        guarded(-1) { NativeBridge.init(configDir, localeTag) } == 0

    override fun extractVideoUrl(url: String) = timed(limits.extractMs) { native.extractVideoUrl(url) }

    override fun searchVideos(platform: String, query: String, limit: Int, cursor: String) =
        timed(limits.listMs) { native.searchVideos(platform, query, limit, cursor) }

    override fun ytFeed(feed: String, cursor: String) = timed(limits.listMs) { native.ytFeed(feed, cursor) }

    override fun ytFeedQuery(feed: String, query: String, cursor: String) =
        timed(limits.listMs) { native.ytFeedQuery(feed, query, cursor) }

    override fun ytCreatePlaylist(title: String, privacy: String, description: String) =
        timed(limits.actionMs) { native.ytCreatePlaylist(title, privacy, description) }

    override fun ytPlaylistAdd(playlistId: String, videoId: String) =
        timed(limits.actionMs) { native.ytPlaylistAdd(playlistId, videoId) }

    override fun ytMarkWatched(videoId: String, posSec: Double, durSec: Double) =
        timed(limits.actionMs) { native.ytMarkWatched(videoId, posSec, durSec) }

    override fun ytLike(videoId: String, action: String) =
        timed(limits.actionMs) { native.ytLike(videoId, action) }

    // Só memória, sem rede: direto, para a ordem entre gravar e ler cookies ser sempre a pedida.
    override fun setCookies(platform: String, rawCookies: String) =
        guarded(0) { native.setCookies(platform, rawCookies) }

    override fun clearCookies(platform: String) = guarded(0) { native.clearCookies(platform) }
    override fun getCookies(platform: String) = guarded("") { native.getCookies(platform) }
    override fun ytSessionStatus() =
        guarded(failure(NativeError.INTERNAL, UNAVAILABLE)) { native.ytSessionStatus() }

    private fun timed(limitMs: Long, call: () -> String): String {
        val running = threads.submit(call)
        return try {
            running.get(limitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            running.cancel(false) // o código nativo termina sozinho; aqui só paramos de esperar
            failure(NativeError.NETWORK_TIMEOUT, "native call timed out")
        } catch (_: ExecutionException) {
            failure(NativeError.INTERNAL, UNAVAILABLE)
        }
    }

    /** `LinkageError` cobre a biblioteca que não carregou ou uma função que ela não tem. */
    private fun <T> guarded(fallback: T, call: () -> T): T = try {
        call()
    } catch (_: Exception) {
        fallback
    } catch (_: LinkageError) {
        fallback
    }

    companion object {
        const val UNAVAILABLE = "Função indisponível nesta versão da biblioteca"

        /** Mesmos campos nos dois formatos da biblioteca (extração/busca e feeds). */
        fun failure(code: Int, detail: String): String = JSONObject()
            .put("ok", false).put("errorCode", code).put("errorDetail", detail).put("error", detail)
            .toString()
    }
}

private object JniBridge : BridgePort {
    private fun answer(raw: String?) = raw ?: NativeGateway.failure(NativeError.INTERNAL, NativeGateway.UNAVAILABLE)

    override fun extractVideoUrl(url: String) = answer(NativeBridge.extractVideoUrl(url))
    override fun searchVideos(platform: String, query: String, limit: Int, cursor: String) =
        answer(NativeBridge.searchVideos(platform, query, limit, cursor))
    override fun setCookies(platform: String, rawCookies: String) = NativeBridge.setCookies(platform, rawCookies)
    override fun clearCookies(platform: String) = NativeBridge.clearCookies(platform)
    override fun getCookies(platform: String) = NativeBridge.getCookies(platform).orEmpty()
    override fun ytSessionStatus() = answer(NativeBridge.ytSessionStatus())
    override fun ytFeed(feed: String, cursor: String) = answer(NativeBridge.ytFeed(feed, cursor))
    override fun ytFeedQuery(feed: String, query: String, cursor: String) =
        answer(NativeBridge.ytFeedQuery(feed, query, cursor))
    override fun ytCreatePlaylist(title: String, privacy: String, description: String) =
        answer(NativeBridge.ytCreatePlaylist(title, privacy, description))
    override fun ytPlaylistAdd(playlistId: String, videoId: String) =
        answer(NativeBridge.ytPlaylistAdd(playlistId, videoId))
    override fun ytMarkWatched(videoId: String, posSec: Double, durSec: Double) =
        answer(NativeBridge.ytMarkWatched(videoId, posSec, durSec))
    override fun ytLike(videoId: String, action: String) = answer(NativeBridge.ytLike(videoId, action))
}
