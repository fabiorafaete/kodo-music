package com.youtubelite.app.player

import androidx.media3.common.Player

/**
 * Where a song starts, as in any music player: "play" on the paused song continues from where it stopped, and a song
 * the queue arrives at always starts from the beginning, even if it was paused halfway before.
 */
object ResumeRules {
    /** Stopped this close to the end, the song was over. */
    private const val END_MS = 5_000L

    /** A song that has just started may already be a moment ahead. */
    private const val START_MS = 1_500L

    fun positionToSave(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0 && positionMs >= durationMs - END_MS) 0L else positionMs.coerceAtLeast(0L)

    /** Restoring the queue and changing the address of the same song are not arrivals: those keep the position. */
    fun mustRestart(transitionReason: Int, positionMs: Long, live: Boolean = false): Boolean = !live &&
        (transitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            transitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) && positionMs > START_MS
}
