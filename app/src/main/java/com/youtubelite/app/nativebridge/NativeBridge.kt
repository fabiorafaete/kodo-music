package com.youtubelite.app.nativebridge

/** Plain JNI declarations. The app never calls this directly: it goes through `NativeGateway`. */
object NativeBridge {
    init {
        System.loadLibrary("videourl")
    }

    external fun init(configDir: String, localeTag: String): Int
    external fun extractVideoUrl(url: String): String?
    external fun searchVideos(platform: String, query: String, limit: Int, cursor: String): String?
    external fun setCookies(platform: String, rawCookies: String): Int
    external fun clearCookies(platform: String): Int
    external fun getCookies(platform: String): String?
    external fun ytSessionStatus(): String?
    external fun ytFeed(feed: String, cursor: String): String?
    external fun ytFeedQuery(feed: String, query: String, cursor: String): String?
    external fun ytMarkWatched(videoId: String, posSec: Double, durSec: Double): String?
    external fun ytCreatePlaylist(title: String, privacy: String, description: String): String?
    external fun ytPlaylistAdd(playlistId: String, videoId: String): String?
    external fun ytVideoInfo(videoId: String): String?
    external fun ytLike(videoId: String, action: String): String?
    external fun shutdown()
}
