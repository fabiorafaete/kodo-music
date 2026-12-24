package com.youtubelite.app.data

import org.json.JSONArray
import org.json.JSONObject

/** A fila de reprodução como fica guardada, para continuar de onde parou. */
data class QueueSnapshot(
    val tracks: List<TrackItem>,
    val index: Int,
    val positionMs: Long,
    val source: ListSource? = null,
    val nextCursor: String = ""
) {
    fun toJson(): String = JSONObject()
        .put("index", index)
        .put("pos", positionMs)
        .put("cursor", nextCursor)
        .put("kind", source?.kind?.name.orEmpty())
        .put("arg", source?.arg.orEmpty())
        .put("tracks", JSONArray().apply {
            tracks.forEach {
                put(
                    JSONObject().put("id", it.id).put("title", it.title).put("url", it.url)
                        .put("channel", it.channel).put("duration", it.duration).put("thumb", it.thumbnail)
                )
            }
        })
        .toString()

    companion object {
        fun fromJson(raw: String): QueueSnapshot? = runCatching {
            val j = JSONObject(raw)
            val arr = j.getJSONArray("tracks")
            val tracks = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                TrackItem(
                    id = it.optString("id"),
                    title = it.optString("title"),
                    url = it.optString("url"),
                    duration = it.optString("duration"),
                    channel = it.optString("channel"),
                    thumbnail = it.optString("thumb")
                )
            }
            if (tracks.isEmpty()) return null
            QueueSnapshot(
                tracks = tracks,
                index = j.optInt("index").coerceIn(tracks.indices),
                positionMs = j.optLong("pos").coerceAtLeast(0L),
                source = ListSource.of(j.optString("kind"), j.optString("arg")),
                nextCursor = j.optString("cursor")
            )
        }.getOrNull()
    }
}
