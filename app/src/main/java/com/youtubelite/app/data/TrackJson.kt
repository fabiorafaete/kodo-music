package com.youtubelite.app.data

import org.json.JSONObject
import java.io.File
import java.io.IOException

/** How a song is saved: the same fields in the playback queue, the download queue and the library. */
object TrackJson {
    fun encode(t: TrackItem): JSONObject = JSONObject()
        .put("id", t.id).put("title", t.title).put("url", t.url)
        .put("channel", t.channel).put("duration", t.duration).put("thumb", t.thumbnail)
        .apply {
            if (t.live) put("live", true)
            if (t.video) put("video", true)
        }

    fun decode(j: JSONObject) = TrackItem(
        id = j.optString("id"),
        title = j.optString("title"),
        url = j.optString("url"),
        duration = j.optString("duration"),
        channel = j.optString("channel"),
        thumbnail = j.optString("thumb"),
        // Older versions saved broadcasts as songs.
        live = j.optBoolean("live") || LiveCatalog.hasAudience(j.optString("channel")),
        video = j.optBoolean("video")
    )
}

/** Writes beside the file and swaps: a crash in the middle does not damage what was there. */
@Throws(IOException::class)
fun File.replaceText(text: String) {
    parentFile?.mkdirs()
    val next = File("$path.new")
    next.writeText(text)
    if (!next.renameTo(this)) {
        delete()
        if (!next.renameTo(this)) throw IOException("could not replace $name")
    }
}
