package com.youtubelite.app.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Turns the music down while the assistant listens, without touching the volume of the phone or the audio focus. It goes
 * down and up little by little: a jump sounds like a cut. The music comes back by itself if whoever asked for silence
 * disappears.
 */
class Ducking(private val scope: CoroutineScope, private val setVolume: (Float) -> Unit) {
    private var volume = FULL
    private var change: Job? = null

    fun lower(low: Boolean) {
        change?.cancel()
        change = scope.launch {
            if (low) {
                fade(LOW, DOWN_MS)
                delay(LIMIT_MS)
            }
            fade(FULL, UP_MS)
        }
    }

    /** From where it is now, so that a change in the middle of another does not jump. */
    private suspend fun fade(target: Float, durationMs: Long) {
        val from = volume
        if (from == target) return
        val steps = durationMs / STEP_MS
        for (step in 1..steps) {
            delay(STEP_MS)
            volume = if (step == steps) target else from + (target - from) * step / steps
            setVolume(volume)
        }
    }

    companion object {
        const val LOW = 0.15f
        const val FULL = 1f
        const val LIMIT_MS = 45_000L
        const val STEP_MS = 25L

        /** Short, because the person is already speaking. */
        const val DOWN_MS = 150L
        const val UP_MS = 500L
    }
}
