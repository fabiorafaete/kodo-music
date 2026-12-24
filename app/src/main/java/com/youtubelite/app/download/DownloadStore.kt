package com.youtubelite.app.download

import com.youtubelite.app.data.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Lista de downloads não terminados, para continuar mesmo depois de o Android encerrar o app. */
class DownloadStore(private val file: File) {

    fun load(): List<DownloadTask> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { decode(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    /** Grava ao lado e troca: uma queda no meio não estraga a lista anterior. */
    fun save(tasks: List<DownloadTask>) {
        val pending = tasks.filter { it.state != DownloadState.DONE }
        try {
            file.parentFile?.mkdirs()
            if (pending.isEmpty()) {
                file.delete()
                return
            }
            val next = File(file.path + ".new")
            next.writeText(JSONArray().apply { pending.forEach { put(encode(it)) } }.toString())
            if (!next.renameTo(file)) {
                file.delete()
                next.renameTo(file)
            }
        } catch (_: IOException) {
            // Sem espaço: a fila segue na memória.
        }
    }

    private fun encode(t: DownloadTask) = JSONObject()
        .put("id", t.track.id).put("title", t.track.title).put("url", t.track.url)
        .put("channel", t.track.channel).put("duration", t.track.duration).put("thumb", t.track.thumbnail)
        .put("playlist", t.fromPlaylist).put("state", t.state.name)
        .put("bytes", t.bytes).put("total", t.total).put("error", t.error).put("other", t.needsOtherSource)

    private fun decode(j: JSONObject): DownloadTask {
        val saved = DownloadState.entries.find { it.name == j.optString("state") } ?: DownloadState.QUEUED
        return DownloadTask(
            track = TrackItem(
                id = j.optString("id"), title = j.optString("title"), url = j.getString("url"),
                duration = j.optString("duration"), channel = j.optString("channel"), thumbnail = j.optString("thumb")
            ),
            fromPlaylist = j.optBoolean("playlist"),
            state = if (saved == DownloadState.RUNNING) DownloadState.QUEUED else saved,
            bytes = j.optLong("bytes"),
            total = j.optLong("total"),
            needsOtherSource = j.optBoolean("other"),
            error = j.optString("error")
        )
    }
}
