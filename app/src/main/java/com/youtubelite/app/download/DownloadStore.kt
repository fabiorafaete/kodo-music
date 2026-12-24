package com.youtubelite.app.download

import com.youtubelite.app.data.TrackJson
import com.youtubelite.app.data.replaceText
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Unfinished downloads, to continue even after Android ends the app. */
class DownloadStore(private val file: File) {

    fun load(): List<DownloadTask> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { decode(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun save(tasks: List<DownloadTask>) {
        val pending = tasks.filter { it.state != DownloadState.DONE }
        try {
            if (pending.isEmpty()) file.delete()
            else file.replaceText(JSONArray().apply { pending.forEach { put(encode(it)) } }.toString())
        } catch (_: IOException) {
            // No space: the queue goes on in memory.
        }
    }

    private fun encode(t: DownloadTask) = TrackJson.encode(t.track)
        .put("playlist", t.fromPlaylist).put("state", t.state.name)
        .put("bytes", t.bytes).put("total", t.total).put("error", t.error).put("other", t.needsOtherSource)

    private fun decode(j: JSONObject): DownloadTask {
        val saved = DownloadState.entries.find { it.name == j.optString("state") } ?: DownloadState.QUEUED
        return DownloadTask(
            track = TrackJson.decode(j),
            fromPlaylist = j.optBoolean("playlist"),
            state = if (saved == DownloadState.RUNNING) DownloadState.QUEUED else saved,
            bytes = j.optLong("bytes"),
            total = j.optLong("total"),
            needsOtherSource = j.optBoolean("other"),
            error = j.optString("error")
        )
    }
}
