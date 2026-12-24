package com.youtubelite.app.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Turns the music down while the assistant listens, without touching the volume of the phone or the audio focus. The
 * music comes back by itself if whoever asked for silence disappears.
 */
class Ducking(private val scope: CoroutineScope, private val setVolume: (Float) -> Unit) {
    private var safety: Job? = null

    fun lower(low: Boolean) {
        safety?.cancel()
        setVolume(if (low) LOW else FULL)
        if (!low) return
        safety = scope.launch {
            delay(LIMIT_MS)
            setVolume(FULL)
        }
    }

    companion object {
        const val LOW = 0.15f
        const val FULL = 1f
        const val LIMIT_MS = 45_000L
    }
}
