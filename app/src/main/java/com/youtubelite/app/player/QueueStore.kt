package com.youtubelite.app.player

import android.content.Context
import com.youtubelite.app.data.QueueSnapshot

/** Guarda a última fila e a preferência de avançar sozinho. */
class QueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    var autoNext: Boolean
        get() = prefs.getBoolean("auto_next", true)
        set(value) = prefs.edit().putBoolean("auto_next", value).apply()

    val hasQueue: Boolean get() = prefs.contains("queue")

    fun save(snapshot: QueueSnapshot) = prefs.edit().putString("queue", snapshot.toJson()).apply()

    fun load(): QueueSnapshot? = prefs.getString("queue", null)?.let(QueueSnapshot::fromJson)
}
