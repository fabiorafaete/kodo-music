package com.youtubelite.app.data

import com.youtubelite.app.text.InterfaceText
import org.json.JSONObject

/** Reads the answers of the native library: lists of songs, playlists and broadcasts. */
object FeedParser {
    private val TRAILING_TIME = Regex("""^(.*?)(?:\s*•\s*)?(\d{1,2}(?::\d{2}){1,2})$""")

    /** YouTube Music sends "Artist • Album • 5:03" in a single field. */
    fun splitDuration(item: TrackItem): TrackItem {
        if (item.duration.isNotBlank() || item.isPlaylist) return item
        val (info, time) = TRAILING_TIME.find(item.channel.trim())?.destructured ?: return item
        return item.copy(channel = info.trim(), duration = time)
    }

    private val VIDEO_ID = Regex("""[?&]v=([\w-]{11})(?:[&#]|$)""")

    private fun thumbnailFor(videoId: String): String =
        if (videoId.length == 11) "https://i.ytimg.com/vi/$videoId/mqdefault.jpg" else ""

    fun extractVideoId(url: String): String {
        val id = VIDEO_ID.find(url)?.groupValues?.get(1)
        return id.orEmpty()
    }

    fun parseSearchPage(raw: String): SearchPage {
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return SearchPage(false, emptyList(), false, "", InterfaceText.INVALID_ANSWER)
        val ok = j.optBoolean("ok", false)
        val arr = j.optJSONArray("items")
        val list = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url", "")
                    val title = o.optString("title", "")
                    if (url.isNotBlank() && title.isNotBlank()) {
                        val vid = extractVideoId(url)
                        add(
                            TrackItem(
                                id = vid,
                                title = title,
                                url = url,
                                duration = o.optString("duration", ""),
                                channel = o.optString("artist", ""),
                                thumbnail = o.optString("thumbnail", "").ifBlank { thumbnailFor(vid) },
                                live = o.optBoolean("live", false)
                            )
                        )
                    }
                }
            }
        }
        return SearchPage(
            ok = ok,
            items = list,
            hasMore = j.optBoolean("hasMore", false),
            nextCursor = j.optString("nextCursor", ""),
            error = NativeError.message(j.optInt("errorCode"), j.optString("errorDetail", "")),
            errorCode = j.optInt("errorCode")
        )
    }

    fun parseFeedPage(raw: String, onlyPlaylists: Boolean = false): SearchPage {
        val j = runCatching { JSONObject(raw) }.getOrNull()
            ?: return SearchPage(false, emptyList(), false, "", InterfaceText.INVALID_ANSWER)
        val ok = j.optBoolean("ok", false)
        val data = j.optJSONObject("data")
        val arr = data?.optJSONArray("items")
        val list = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val type = o.optString("type", "")
                    val browseId = o.optString("browseId", "")
                    val isPl = type == "playlist" || browseId.startsWith("VL") || browseId.startsWith("PL")
                    if (onlyPlaylists && !isPl) continue
                    val id = o.optString("id", "")
                    val url = o.optString("url", "")
                    val title = o.optString("title", "")
                    // Albums and artists have no video of their own: they open as a list.
                    val opensList = isPl || (id.isBlank() && browseId.isNotBlank())
                    if (title.isNotBlank()) {
                        add(
                            TrackItem(
                                id = id,
                                title = title,
                                url = url,
                                duration = o.optString("duration", ""),
                                channel = o.optString("channel", ""),
                                isPlaylist = opensList,
                                browseId = browseId,
                                thumbnail = o.optString("thumbnail", "").ifBlank { thumbnailFor(id) },
                                live = o.optBoolean("live", false) || LiveCatalog.hasAudience(o.optString("channel"))
                            )
                        )
                    }
                }
            }
        }
        return SearchPage(
            ok = ok,
            items = list,
            hasMore = data?.optBoolean("hasMore", false) ?: false,
            nextCursor = data?.optString("nextCursor", "").orEmpty(),
            error = NativeError.message(j.optInt("errorCode"), j.optString("error", "")),
            errorCode = j.optInt("errorCode")
        )
    }
}
