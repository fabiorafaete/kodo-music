package com.youtubelite.app.voice

/** How long to wait for more words: a complete order is done at once, one that may go on is not cut in the middle. */
object OrderTiming {
    /** After a partial reading. Null waits for the recognizer to say that the person stopped. */
    fun settleMs(action: VoiceAction): Long? = when (action) {
        VoiceAction.PAUSE, VoiceAction.STOP, VoiceAction.RESTART, VoiceAction.CANCEL, VoiceAction.ASSISTANT_OFF,
        VoiceAction.SHUFFLE_ON, VoiceAction.SHUFFLE_OFF -> 150L
        VoiceAction.PREVIOUS_PLAYLIST, VoiceAction.NEXT_PLAYLIST, VoiceAction.LIKE, VoiceAction.DOWNLOAD,
        VoiceAction.NOW_PLAYING, VoiceAction.HELP -> 250L
        // "next" may become "next playlist", and "volume up" may get a number.
        VoiceAction.NEXT, VoiceAction.PREVIOUS, VoiceAction.VOLUME_UP, VoiceAction.VOLUME_DOWN -> 550L
        else -> null
    }

    /** After the person stopped: the last reading of a name is often better than the partial ones. */
    fun lastReadingMs(action: VoiceAction): Long = when (action) {
        VoiceAction.PLAY, VoiceAction.PLAY_HERE -> 600L
        VoiceAction.NONE -> 350L // only the name: the person waits for the sound to speak
        else -> 120L
    }
}
