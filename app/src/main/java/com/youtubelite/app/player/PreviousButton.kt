package com.youtubelite.app.player

import android.view.KeyEvent

/**
 * Some Bluetooth speakers, such as the Echo, send "previous" twice for one request, because in many players the first
 * one only restarts the song. Here each one goes back a song, so the copy that comes right after is ignored.
 */
class PreviousButton(private val now: () -> Long) {
    private var acceptedAt: Long? = null

    /** True for the copy of a request that was already answered. */
    fun isCopy(keyCode: Int, isDown: Boolean): Boolean {
        if (keyCode != KeyEvent.KEYCODE_MEDIA_PREVIOUS || !isDown) return false
        val time = now()
        val last = acceptedAt
        if (last != null && time - last < COPY_MS) return true
        acceptedAt = time
        return false
    }

    private companion object {
        /** The copies came 44 and 128 ms later; two requests of a person take longer than this. */
        const val COPY_MS = 300L
    }
}
