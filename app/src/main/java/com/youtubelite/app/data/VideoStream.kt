package com.youtubelite.app.data

import org.json.JSONArray

/** One file of a video, with picture or sound only. [init] and [index] are where the player finds its way inside it. */
data class VideoStream(
    val itag: Int,
    val mime: String,
    val codecs: String,
    val bitrate: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
    val init: String,
    val index: String,
    val url: String
) {
    val isPicture: Boolean get() = height > 0

    companion object {
        /** An older library does not send the list, and a strange item is left out. */
        fun listOf(array: JSONArray?): List<VideoStream> = (0 until (array?.length() ?: 0)).mapNotNull { i ->
            val j = array?.optJSONObject(i) ?: return@mapNotNull null
            VideoStream(
                itag = j.optInt("itag"), mime = j.optString("mime"), codecs = j.optString("codecs"),
                bitrate = j.optInt("bitrate"), width = j.optInt("width"), height = j.optInt("height"),
                fps = j.optInt("fps"), init = j.optString("init"), index = j.optString("index"), url = j.optString("url")
            ).takeIf { it.itag > 0 && it.url.isNotBlank() && it.init.isNotBlank() && it.index.isNotBlank() }
        }.distinctBy { it.itag }
    }
}
