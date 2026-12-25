package com.youtubelite.app.player

import kotlin.math.pow

/** The volume of the player: the one of the song and the one [Ducking] asks for, at the same time. */
class SongVolume(private val apply: (Float) -> Unit) {
    var song = 1f
        set(value) = change { field = value }

    var ducking = 1f
        set(value) = change { field = value }

    private inline fun change(set: () -> Unit) {
        val before = song * ducking
        set()
        val now = song * ducking
        if (now != before) apply(now)
    }
}

/**
 * Many songs are recorded so loud that they go over the limit of the digital sound and distort. YouTube says how much
 * louder than its reference each one is, and its players turn it down by that. The quiet ones are never turned up.
 */
object Loudness {
    /** More than this is not a loud song, but a strange answer. */
    const val MAX_CUT_DB = 12.0

    fun volumeFor(loudnessDb: Double): Float =
        if (loudnessDb.isNaN() || loudnessDb <= 0.0) 1f
        else 10.0.pow(-loudnessDb.coerceAtMost(MAX_CUT_DB) / 20).toFloat()
}
