package com.youtubelite.app.data

import com.youtubelite.app.text.InterfaceText
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.json.JSONObject

interface BridgePort {
    fun extractVideoUrl(url: String): String
    fun searchVideos(platform: String, query: String, limit: Int, cursor: String): String
    fun setCookies(platform: String, rawCookies: String): Int
    fun clearCookies(platform: String): Int
    fun getCookies(platform: String): String
    fun ytSessionStatus(): String
    fun ytFeed(feed: String, cursor: String): String
    fun ytFeedQuery(feed: String, query: String, cursor: String): String
    fun ytCreatePlaylist(title: String, privacy: String, description: String): String
    fun ytPlaylistAdd(playlistId: String, videoId: String): String
    fun ytMarkWatched(videoId: String, posSec: Double, durSec: Double): String
    fun ytLike(videoId: String, action: String): String
}

class MediaRepository(private val bridge: BridgePort) {

    fun searchMusic(query: String, cursor: String = "", limit: Int = 25): SearchPage {
        val raw = bridge.searchVideos("youtube", query, limit, cursor)
        return FeedParser.parseSearchPage(raw)
    }

    /** Only songs of the YouTube Music catalog, with artist and album. */
    fun searchYouTubeMusic(query: String, cursor: String = ""): SearchPage {
        val page = FeedParser.parseFeedPage(bridge.ytFeedQuery("music_search", query, cursor))
        return page.copy(items = page.items.map(FeedParser::splitDuration))
    }

    /**
     * Songs and playlists together. The playlists come after the first songs, so that they are read early;
     * if their search fails or takes too long, the songs do not wait.
     */
    fun searchAll(query: String, cursor: String = ""): SearchPage {
        if (cursor.isNotBlank()) return searchMusic(query, cursor)
        val lists = CompletableFuture.supplyAsync { searchPlaylists(query) }
        val songs = searchMusic(query).let { first ->
            // Another service answers when the common search changes its format or is refused.
            if (first.ok || NativeError.isTransient(first.errorCode)) first
            else searchYouTubeMusic(query).takeIf { it.ok }?.copy(hasMore = false, nextCursor = "") ?: first
        }
        val found = runCatching { lists.get(EXTRA_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            ?.takeIf { it.ok }?.items.orEmpty().take(MAX_MIXED_PLAYLISTS)
        if (!songs.ok && found.isEmpty()) return songs
        return songs.copy(
            ok = true,
            items = songs.items.take(SONGS_BEFORE_PLAYLISTS) + found + songs.items.drop(SONGS_BEFORE_PLAYLISTS)
        )
    }

    fun searchPlaylists(query: String, cursor: String = ""): SearchPage {
        val raw = if (query.isBlank()) {
            bridge.ytFeed("music_library", cursor)
        } else {
            bridge.ytFeedQuery("music_search_playlists", query, cursor)
        }
        return FeedParser.parseFeedPage(raw, onlyPlaylists = true)
    }

    fun loadHomeFeed(cursor: String = ""): SearchPage {
        val raw = bridge.ytFeed("music_home", cursor)
        return FeedParser.parseFeedPage(raw, onlyPlaylists = false)
    }

    fun loadLikedFeed(cursor: String = ""): SearchPage {
        val raw = bridge.ytFeed("music_liked", cursor)
        return FeedParser.parseFeedPage(raw, onlyPlaylists = false)
    }

    /**
     * Broadcasts happening now, of YouTube and of YouTube Music, where artists keep their stations. Without a query,
     * each page brings another subject: radios, concerts and then the kinds of music.
     */
    fun searchLive(query: String, cursor: String = ""): SearchPage {
        if (query.isNotBlank()) return liveAbout(query, cursor)
        val subjects = InterfaceText.LIVE_SUBJECTS
        val at = (cursor.toIntOrNull() ?: 0).coerceIn(subjects.indices)
        val page = liveAbout(subjects[at], "")
        val more = at < subjects.lastIndex
        return page.copy(hasMore = page.ok && more, nextCursor = if (more) "${at + 1}" else "")
    }

    private fun liveAbout(query: String, cursor: String): SearchPage {
        fun search(feed: String) = FeedParser.parseFeedPage(bridge.ytFeedQuery(feed, query, cursor))
            .let { page -> page.copy(items = page.items.filter { it.live && it.hasVideoId }) }
        if (cursor.isNotBlank()) return search("live_search")
        val stations = CompletableFuture.supplyAsync { search("music_search_videos") }
        val broadcasts = search("live_search")
        val found = runCatching { stations.get(EXTRA_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            ?.takeIf { it.ok }?.items.orEmpty()
        if (!broadcasts.ok && found.isEmpty()) return broadcasts
        return broadcasts.copy(ok = true, items = (found + broadcasts.items).distinctBy { it.id })
    }

    /** Songs of a playlist, album or artist. */
    fun loadCollection(browseId: String, cursor: String = ""): SearchPage {
        val target = if (browseId.startsWith("PL")) "VL$browseId" else browseId
        val page = FeedParser.parseFeedPage(bridge.ytFeedQuery("music_browse", target, cursor))
        return page.copy(items = page.items.filter { it.isPlayable })
    }

    /** Broadcasts have their own list. Among songs they only stay where the person put them: liked and playlists. */
    fun loadPage(source: ListSource, cursor: String): SearchPage {
        val page = fetchPage(source, cursor)
        return if (source.kind in WITHOUT_LIVE) page.copy(items = page.items.filterNot { it.live }) else page
    }

    private fun fetchPage(source: ListSource, cursor: String): SearchPage = when (source.kind) {
        ListSource.Kind.HOME -> loadHomeFeed(cursor)
        ListSource.Kind.LIKED -> loadLikedFeed(cursor)
        ListSource.Kind.SEARCH -> searchMusic(source.arg, cursor)
        ListSource.Kind.SEARCH_ALL -> searchAll(source.arg, cursor)
        ListSource.Kind.MUSIC_SEARCH -> searchYouTubeMusic(source.arg, cursor)
        ListSource.Kind.PLAYLISTS -> searchPlaylists(source.arg, cursor)
        ListSource.Kind.COLLECTION -> loadCollection(source.arg, cursor)
        ListSource.Kind.LIVE -> searchLive(source.arg, cursor)
        ListSource.Kind.DOWNLOADED -> error("answered by DownloadLibrary")
    }

    fun likeTrack(videoId: String): PlaylistActionResult {
        if (videoId.length != 11) return PlaylistActionResult(false, error = InterfaceText.INVALID_ID)
        val raw = bridge.ytLike(videoId, "like")
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return PlaylistActionResult(false, error = InterfaceText.INVALID_ANSWER)
        return PlaylistActionResult(
            ok = j.optBoolean("ok", false),
            error = j.optString("error", "")
        )
    }

    fun loadUserPlaylists(cursor: String = ""): List<PlaylistSummary> {
        val raw = bridge.ytFeed("music_library", cursor)
        val page = FeedParser.parseFeedPage(raw, onlyPlaylists = true)
        return page.items.mapNotNull { item ->
            val pid = item.browseId.removePrefix("VL").ifBlank { item.id }
            if (pid.isNotBlank()) PlaylistSummary(pid, item.title) else null
        }
    }

    fun extractDirectUrl(url: String): ExtractResult {
        val raw = bridge.extractVideoUrl(url)
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return ExtractResult(false, "", "", true, emptyMap(), "", 15, InterfaceText.INVALID_ANSWER)
        val hdrObj = j.optJSONObject("headers")
        val headers = buildMap {
            if (hdrObj != null) {
                val keys = hdrObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, hdrObj.optString(k, ""))
                }
            }
        }
        return ExtractResult(
            ok = j.optBoolean("ok", false),
            urlVideo = j.optString("urlVideo", ""),
            urlAudio = j.optString("urlAudio", ""),
            isMuxed = j.optBoolean("isMuxed", true),
            headers = headers,
            title = j.optString("title", ""),
            errorCode = j.optInt("errorCode", 18),
            errorDetail = j.optString("errorDetail", ""),
            durationSec = j.optLong("duration", 0L),
            retryAfterSec = j.optInt("retryAfterSec", 0)
        )
    }

    fun createPlaylist(title: String, privacy: String = "PRIVATE"): PlaylistActionResult {
        val raw = bridge.ytCreatePlaylist(title, privacy, "")
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return PlaylistActionResult(false, error = InterfaceText.INVALID_ANSWER)
        val ok = j.optBoolean("ok", false)
        val data = j.optJSONObject("data")
        return PlaylistActionResult(
            ok = ok,
            playlistId = data?.optString("playlistId", "").orEmpty(),
            error = j.optString("error", "")
        )
    }

    fun addTrackToPlaylist(playlistId: String, videoId: String): PlaylistActionResult {
        val raw = bridge.ytPlaylistAdd(playlistId, videoId)
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return PlaylistActionResult(false, error = InterfaceText.INVALID_ANSWER)
        return PlaylistActionResult(
            ok = j.optBoolean("ok", false),
            playlistId = playlistId,
            error = j.optString("error", "")
        )
    }

    fun getSessionStatus(): SessionStatus {
        val raw = bridge.ytSessionStatus()
        val j = runCatching { JSONObject(raw) }.getOrNull() ?: return SessionStatus(false, 0)
        val data = j.optJSONObject("data")
        return SessionStatus(
            connected = j.optBoolean("ok", false),
            cookieCount = data?.optInt("cookieCount", 0) ?: 0
        )
    }

    fun setCookies(rawCookies: String): Int = bridge.setCookies("youtube", rawCookies)

    fun clearCookies() {
        bridge.clearCookies("youtube")
    }

    fun getCookies(): String = bridge.getCookies("youtube")

    fun markWatched(videoId: String, posSec: Double, durSec: Double) {
        if (videoId.length == 11) {
            bridge.ytMarkWatched(videoId, posSec, durSec)
        }
    }

    private companion object {
        private val WITHOUT_LIVE = setOf(
            ListSource.Kind.HOME, ListSource.Kind.SEARCH, ListSource.Kind.SEARCH_ALL, ListSource.Kind.MUSIC_SEARCH
        )
        const val SONGS_BEFORE_PLAYLISTS = 5
        const val MAX_MIXED_PLAYLISTS = 5
        const val EXTRA_WAIT_MS = 6_000L
    }
}
