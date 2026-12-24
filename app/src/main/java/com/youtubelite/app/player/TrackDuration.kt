package com.youtubelite.app.player

/** Duration shown on the bar: the one measured by the player wins; until then, the listed one. */
object TrackDuration {
    fun resolve(playerMs: Long, listed: String): Long = if (playerMs > 0) playerMs else parse(listed)

    /** "3:33" or "1:02:03" in milliseconds; 0 if it is not a time. */
    fun parse(text: String): Long {
        val parts = text.trim().split(':')
        if (parts.size !in 2..3) return 0
        val seconds = parts.fold(0L) { total, part -> total * 60 + (part.toIntOrNull() ?: return 0) }
        return seconds * 1_000
    }
}
