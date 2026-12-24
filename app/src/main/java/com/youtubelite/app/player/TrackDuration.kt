package com.youtubelite.app.player

/** Duração mostrada na barra: a medida pelo player manda; até ela chegar, vale a da lista. */
object TrackDuration {
    fun resolve(playerMs: Long, listed: String): Long = if (playerMs > 0) playerMs else parse(listed)

    /** "3:33" ou "1:02:03" em milissegundos; 0 se não for um tempo. */
    fun parse(text: String): Long {
        val parts = text.trim().split(':')
        if (parts.size !in 2..3) return 0
        val seconds = parts.fold(0L) { total, part -> total * 60 + (part.toIntOrNull() ?: return 0) }
        return seconds * 1_000
    }
}
