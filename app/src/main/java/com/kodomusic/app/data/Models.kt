package com.kodomusic.app.data

import com.kodomusic.app.text.InterfaceText

data class TrackItem(
    val id: String,
    val title: String,
    val url: String,
    val duration: String = "",
    val channel: String = "",
    /** Opens a list of songs (playlist, album or artist) instead of playing. */
    val isPlaylist: Boolean = false,
    val browseId: String = "",
    val thumbnail: String = "",
    /** A broadcast happening now: it has no beginning or end to go back to. */
    val live: Boolean = false,
    /** Comes from a list of videos. Only the sound could be kept on the phone, so there is no download. */
    val video: Boolean = false
) {
    val isPlayable: Boolean get() = !isPlaylist && url.isNotBlank()
    /** A broadcast never ends, so there is no file to keep. */
    val canDownload: Boolean get() = isPlayable && !live && !video
    val hasVideoId: Boolean get() = id.length == 11

    /** Opens songs that are on the phone. */
    val isDownloadedList: Boolean get() = browseId.startsWith(DOWNLOADED_PREFIX)

    val kind: ItemKind get() = when {
        live -> ItemKind.LIVE
        !isPlaylist -> if (video) ItemKind.VIDEO else ItemKind.MUSIC
        catalogId.startsWith("MPRE") -> ItemKind.ALBUM
        catalogId.startsWith("UC") -> ItemKind.ARTIST
        else -> ItemKind.PLAYLIST
    }

    private val catalogId: String get() = browseId.removePrefix(DOWNLOADED_PREFIX)

    companion object {
        const val DOWNLOADED_PREFIX = "downloaded:"
    }
}

enum class ItemKind { MUSIC, PLAYLIST, ALBUM, ARTIST, LIVE, VIDEO }

/** Where a paged list comes from; allows asking for the next page without the screen. */
data class ListSource(val kind: Kind, val arg: String = "") {
    enum class Kind { HOME, LIKED, SEARCH, PLAYLISTS, COLLECTION, SEARCH_ALL, MUSIC_SEARCH, DOWNLOADED, LIVE, VIDEO_HOME, VIDEO_LIKED, SHORTS, VIDEO_LIVE }

    /** Chosen among the videos of YouTube, and not among songs. */
    val isVideo: Boolean get() = kind in VIDEOS

    companion object {
        private val VIDEOS = setOf(Kind.SEARCH, Kind.VIDEO_HOME, Kind.VIDEO_LIKED, Kind.SHORTS, Kind.VIDEO_LIVE)

        fun of(kind: String, arg: String): ListSource? =
            Kind.entries.find { it.name == kind }?.let { ListSource(it, arg) }
    }
}

data class SearchPage(
    val ok: Boolean,
    val items: List<TrackItem>,
    val hasMore: Boolean,
    val nextCursor: String,
    val error: String = "",
    val errorCode: Int = 0
) {
    val needsLogin: Boolean get() = !ok && errorCode == NativeError.LOGIN_REQUIRED
}

data class ExtractResult(
    val ok: Boolean,
    val urlVideo: String,
    val urlAudio: String,
    val isMuxed: Boolean,
    val headers: Map<String, String>,
    val title: String,
    val errorCode: Int,
    val errorDetail: String,
    val durationSec: Long = 0,
    val retryAfterSec: Int = 0,
    /** How many dB the sound is above the reference volume of YouTube. 0 = unknown. */
    val loudnessDb: Double = 0.0,
    /** The same sound in a clearer format, or empty. Unlike [urlAudio], nobody checked that it opens. */
    val urlAudioHigh: String = "",
    /** Every resolution of the video and its sounds. Empty when there is none. */
    val streams: List<VideoStream> = emptyList()
)

data class SessionStatus(
    val connected: Boolean,
    val cookieCount: Int
)

data class PlaylistSummary(
    val id: String,
    val title: String
)

data class PlaylistActionResult(
    val ok: Boolean,
    val playlistId: String = "",
    val error: String = ""
)

/** Error codes of the native library (`types.rs`) that the app treats specially. */
object NativeError {
    const val NO_INTERNET = 3
    const val NETWORK_TIMEOUT = 4
    const val SSL_TLS = 5
    const val CONNECTION_RESET = 6
    const val HTTP_FORBIDDEN = 7
    const val HTTP_NOT_FOUND = 8
    const val RATE_LIMITED = 9
    const val LOGIN_REQUIRED = 10
    const val AGE_OR_GEO = 11
    const val CAPTCHA = 12
    const val LIVE = 13
    const val NO_MEDIA = 14
    const val PARSE_FAILED = 15
    const val INTERNAL = 18

    /** Transient: worth waiting and trying again. */
    fun isTransient(code: Int): Boolean =
        code == NO_INTERNET || code == NETWORK_TIMEOUT || code == CONNECTION_RESET || code == RATE_LIMITED

    /** The library explains errors in English; here they become a useful sentence for the person. */
    fun message(code: Int, detail: String): String = when (code) {
        NO_INTERNET, CONNECTION_RESET -> InterfaceText.NO_CONNECTION
        NETWORK_TIMEOUT -> InterfaceText.SLOW_NETWORK
        RATE_LIMITED -> InterfaceText.RATE_LIMITED
        LOGIN_REQUIRED -> InterfaceText.LOGIN_REQUIRED
        AGE_OR_GEO -> InterfaceText.AGE_OR_GEO
        NO_MEDIA, HTTP_NOT_FOUND -> InterfaceText.SONG_UNAVAILABLE
        SSL_TLS -> InterfaceText.INSECURE_CONNECTION
        HTTP_FORBIDDEN, CAPTCHA -> InterfaceText.REFUSED
        LIVE -> InterfaceText.LIVE_UNSUPPORTED
        PARSE_FAILED -> InterfaceText.FORMAT_CHANGED
        else -> detail
    }
}
