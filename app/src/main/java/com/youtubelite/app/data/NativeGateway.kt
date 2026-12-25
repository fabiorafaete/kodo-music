package com.youtubelite.app.data

import com.youtubelite.app.nativebridge.NativeBridge
import com.youtubelite.app.text.InterfaceText
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONObject

/**
 * The only door to the native library. Every call returns an answer: a missing library, a null answer,
 * an exception or a delay become an error with a code, never a crash of the app.
 */
class NativeGateway(
    private val native: BridgePort = JniBridge,
    private val limits: Limits = Limits(),
    private val threads: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "native").apply { isDaemon = true }
    }
) : BridgePort {

    /** The library has limits per network request; these cover the sum of its attempts. */
    data class Limits(val extractMs: Long = 60_000, val askAgainMs: Long = 8_000, val listMs: Long = 45_000, val actionMs: Long = 30_000)

    fun init(configDir: String, localeTag: String): Boolean =
        guarded(-1) { NativeBridge.init(configDir, localeTag) } == 0

    /**
     * The person is waiting to hear. Sometimes an answer never comes while another request is answered in a second: after
     * [Limits.askAgainMs] it asks once more, and the first good answer wins.
     */
    override fun extractVideoUrl(url: String): String {
        val answers = ExecutorCompletionService<String>(threads)
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.extractMs)
        fun ask() { answers.submit { guarded(failure(NativeError.INTERNAL, UNAVAILABLE)) { native.extractVideoUrl(url) } } }
        fun wait(nanos: Long) = answers.poll(nanos.coerceAtLeast(0), TimeUnit.NANOSECONDS)?.get()
        ask()
        wait(TimeUnit.MILLISECONDS.toNanos(minOf(limits.askAgainMs, limits.extractMs)))?.let { return it }
        ask()
        val first = wait(end - System.nanoTime()) ?: return failure(NativeError.NETWORK_TIMEOUT, "native call timed out")
        val good = runCatching { JSONObject(first).optBoolean("ok") }.getOrDefault(false)
        return if (good) first else wait(end - System.nanoTime()) ?: first
    }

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

    // Memory only, no network: called directly, so cookies are written and read in the order asked.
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
            running.cancel(false) // the native code ends by itself; here we only stop waiting
            failure(NativeError.NETWORK_TIMEOUT, "native call timed out")
        } catch (_: ExecutionException) {
            failure(NativeError.INTERNAL, UNAVAILABLE)
        }
    }

    /** `LinkageError` covers a library that did not load or a function it does not have. */
    private fun <T> guarded(fallback: T, call: () -> T): T = try {
        call()
    } catch (_: Exception) {
        fallback
    } catch (_: LinkageError) {
        fallback
    }

    companion object {
        const val UNAVAILABLE = InterfaceText.LIBRARY_UNAVAILABLE

        /** Same fields in both formats of the library (extraction/search and feeds). */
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
