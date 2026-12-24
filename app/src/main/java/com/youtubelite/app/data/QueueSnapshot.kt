package com.youtubelite.app.data

import org.json.JSONArray
import org.json.JSONObject

/** The playback queue as it is saved, to continue from where it stopped. */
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
            tracks.forEach { put(TrackJson.encode(it)) }
        })
        .toString()

    /** A broadcast does not continue from where it stopped. Null when nothing else is left. */
    fun withoutLive(): QueueSnapshot? {
        if (tracks.none { it.live }) return this
        val songs = tracks.filterNot { it.live }
        if (songs.isEmpty()) return null
        return copy(
            tracks = songs,
            index = tracks.take(index).count { !it.live }.coerceAtMost(songs.lastIndex),
            positionMs = if (tracks[index].live) 0L else positionMs
        )
    }

    companion object {
        fun fromJson(raw: String): QueueSnapshot? = runCatching {
            val j = JSONObject(raw)
            val arr = j.getJSONArray("tracks")
            val tracks = (0 until arr.length()).map { TrackJson.decode(arr.getJSONObject(it)) }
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
