package com.youtubelite.app.player

import android.content.Context
import com.youtubelite.app.data.QueueSnapshot

/** Keeps the last queue and the auto-advance preference. */
class QueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    var autoNext: Boolean
        get() = prefs.getBoolean("auto_next", true)
        set(value) = prefs.edit().putBoolean("auto_next", value).apply()

    val hasQueue: Boolean get() = load() != null

    // Apart from the queue, which is long: this one is written many times.
    private val moment = context.getSharedPreferences("playback_moment", Context.MODE_PRIVATE)

    fun save(snapshot: QueueSnapshot) {
        prefs.edit().putString("queue", snapshot.toJson()).apply()
        if (moment.contains("url")) moment.edit().clear().apply()
    }

    /** Nothing comes back in the next launch. */
    fun clear() {
        prefs.edit().remove("queue").apply()
        moment.edit().clear().apply()
    }

    /** Where the song is, while it plays: the system may end the app without telling it. */
    fun saveMoment(url: String, positionMs: Long) =
        moment.edit().putString("url", url).putLong("ms", positionMs).apply()

    fun load(): QueueSnapshot? = prefs.getString("queue", null)?.let(QueueSnapshot::fromJson)?.withoutLive()?.let {
        val same = it.tracks.getOrNull(it.index)?.url == moment.getString("url", null)
        if (same) it.copy(positionMs = moment.getLong("ms", it.positionMs)) else it
    }
}
