package com.youtubelite.app.player

import com.youtubelite.app.data.NativeError

/** A broadcast is always heard at the moment it is in: what passed during a pause is not played later. */
object LiveRules {
    enum class Return {
        /** The connection is still good: only jumps to the present. */
        JUMP,

        /** The address or the connection may be gone: opens the broadcast again. */
        REOPEN
    }

    private const val REOPEN_AFTER_MS = 60_000L

    /** Tries in a row before another broadcast plays. */
    private const val MAX_REOPENS = 5

    /** After a gap in the network the sound would go on this much late, for as long as it plays. */
    private const val MAX_LATE_MS = 30_000L

    fun isLate(positionMs: Long, liveMs: Long): Boolean = liveMs - positionMs > MAX_LATE_MS

    fun afterPause(pausedMs: Long): Return = if (pausedMs >= REOPEN_AFTER_MS) Return.REOPEN else Return.JUMP

    /** How long to wait before opening it again after an error; null to give up. */
    fun reopenDelayMs(errorsInARow: Int): Long? =
        if (errorsInARow > MAX_REOPENS) null else 1_000L shl (errorsInARow - 1).coerceAtLeast(0)

    /** YouTube also refuses for a moment what is still on the air: only these answers say that there is nothing to hear. */
    fun hasEnded(code: Int): Boolean =
        code == NativeError.NO_MEDIA || code == NativeError.HTTP_NOT_FOUND || code == NativeError.AGE_OR_GEO
}
