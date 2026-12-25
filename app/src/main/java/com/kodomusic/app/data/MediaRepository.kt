package com.kodomusic.app.data

import com.kodomusic.app.text.InterfaceText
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

class MediaRepository(
    private val bridge: BridgePort,
    private val recent: RecentPages = RecentPages()
) {
    private val live = LiveCatalog(bridge)
    private val shorts = ShortsCatalog(bridge)

    fun searchMusic(query: String, cursor: String = "", limit: Int = 25): SearchPage {
        val raw = bridge.searchVideos("youtube", query, limit, cursor)
        return FeedParser.parseSearchPage(raw)
    }

    /** Only songs of the YouTube Music catalog, with artist and album. */
    fun searchYouTubeMusic(query: String, cursor: String = "", limit: Int = 25): SearchPage {
        val page = FeedParser.parseSearchPage(bridge.searchVideos("youtube_music", query, limit, cursor))
        // Without network, or with too many requests, the same question again would only double the wait.
        if (page.ok || NativeError.isTransient(page.errorCode)) return page
        val feed = FeedParser.parseFeedPage(bridge.ytFeedQuery("music_search", query, cursor))
        return if (feed.ok) feed.copy(items = feed.items.map(FeedParser::splitDuration)) else page
    }

    /** Search using an explicit DLL platform/method (e.g. "youtube_music", "ytm_albums", "ytm_artists", "youtube"). */
    fun searchByPlatform(platform: String, query: String, cursor: String = "", limit: Int = 25): SearchPage =
        FeedParser.parseSearchPage(bridge.searchVideos(platform, query, limit, cursor))

    /**
     * The official songs of YouTube Music and, only after the last of them, what anyone sent to YouTube. The cursor says
     * which of the two goes on: without a mark it belongs to YouTube.
     */
    fun searchAll(query: String, cursor: String = ""): SearchPage {
        if (cursor == YOUTUBE_START) return searchMusic(query)
        if (cursor.isNotEmpty() && !cursor.startsWith(OFFICIAL)) return searchMusic(query, cursor)
        val page = searchYouTubeMusic(query, cursor.removePrefix(OFFICIAL))
        return when {
            !page.ok -> if (cursor.isNotEmpty() || NativeError.isTransient(page.errorCode)) page else searchMusic(query)
            page.items.isEmpty() -> searchMusic(query)
            page.hasMore && page.nextCursor.isNotEmpty() -> page.copy(nextCursor = OFFICIAL + page.nextCursor)
            else -> page.copy(hasMore = true, nextCursor = YOUTUBE_START)
        }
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

    /** What YouTube recommends to the account, of any subject. */
    fun loadVideoHome(cursor: String = ""): SearchPage =
        FeedParser.parseFeedPage(bridge.ytFeed("home", cursor), onlyPlaylists = false)

    fun loadLikedFeed(cursor: String = ""): SearchPage {
        val raw = bridge.ytFeed("music_liked", cursor)
        return FeedParser.parseFeedPage(raw, onlyPlaylists = false)
    }

    /** Songs of a playlist, album or artist. */
    fun loadCollection(browseId: String, cursor: String = ""): SearchPage {
        val target = if (browseId.startsWith("PL")) "VL$browseId" else browseId
        val page = FeedParser.parseFeedPage(bridge.ytFeedQuery("music_browse", target, cursor))
        return page.copy(items = page.items.filter { it.isPlayable })
    }

    /** Broadcasts have their own tab: no list of songs has one, not even the playlists of the person. */
    fun loadPage(source: ListSource, cursor: String): SearchPage = recent.get(source, cursor) {
        val inLiveTab = source.kind == ListSource.Kind.LIVE || source.kind == ListSource.Kind.VIDEO_LIVE
        val page = fetchPage(source, cursor).let { p ->
            if (source.isVideo) p.copy(items = p.items.map { it.copy(video = it.isPlayable && (inLiveTab || !it.live)) }) else p
        }
        if (inLiveTab) page else live.takeFrom(page, source.kind)
    }

    /** The next lists come from YouTube again. */
    fun forgetRecent() = recent.forget()

    private fun fetchPage(source: ListSource, cursor: String): SearchPage = when (source.kind) {
        ListSource.Kind.HOME -> loadHomeFeed(cursor)
        ListSource.Kind.VIDEO_HOME -> loadVideoHome(cursor)
        ListSource.Kind.VIDEO_LIKED ->
            FeedParser.parseFeedPage(bridge.ytFeed("liked", cursor)).let { p -> p.copy(items = p.items.filter { it.isPlayable }) }
        ListSource.Kind.SHORTS -> shorts.search(source.arg, cursor)
        ListSource.Kind.LIKED -> loadLikedFeed(cursor)
        ListSource.Kind.SEARCH -> searchMusic(source.arg, cursor)
        ListSource.Kind.SEARCH_ALL -> searchAll(source.arg, cursor)
        ListSource.Kind.MUSIC_SEARCH -> searchYouTubeMusic(source.arg, cursor)
        ListSource.Kind.PLAYLISTS -> searchPlaylists(source.arg, cursor)
        ListSource.Kind.COLLECTION -> loadCollection(source.arg, cursor)
        ListSource.Kind.LIVE -> live.search(source.arg, cursor)
        ListSource.Kind.VIDEO_LIVE -> live.videos(source.arg, cursor)
        ListSource.Kind.DOWNLOADED -> error("answered by DownloadLibrary")
    }

    fun likeTrack(videoId: String): PlaylistActionResult {
        if (videoId.length != 11) return PlaylistActionResult(false, error = InterfaceText.INVALID_ID)
        val raw = bridge.ytLike(videoId, "like")
        forgetRecent()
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
            retryAfterSec = j.optInt("retryAfterSec", 0),
            loudnessDb = j.optDouble("loudnessDb", 0.0),
            urlAudioHigh = j.optString("urlAudioHigh", ""),
            streams = VideoStream.listOf(j.optJSONArray("streams"))
        )
    }

    fun createPlaylist(title: String, privacy: String = "PRIVATE"): PlaylistActionResult {
        val raw = bridge.ytCreatePlaylist(title, privacy, "")
        forgetRecent()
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
        forgetRecent()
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

    fun setCookies(rawCookies: String): Int = bridge.setCookies("youtube", rawCookies).also { forgetRecent() }

    fun clearCookies() {
        bridge.clearCookies("youtube")
        forgetRecent()
    }

    fun getCookies(): String = bridge.getCookies("youtube")

    fun markWatched(videoId: String, posSec: Double, durSec: Double) {
        if (videoId.length == 11) {
            bridge.ytMarkWatched(videoId, posSec, durSec)
        }
    }

    private companion object {
        const val OFFICIAL = "official:"
        const val YOUTUBE_START = "youtube:"
    }
}
