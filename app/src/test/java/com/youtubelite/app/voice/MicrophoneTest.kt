package com.youtubelite.app.voice

import android.os.Process
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneTest {
    /** In Android a smaller number is more urgent. */
    @Test
    fun hearingTheNameNeverCompetesWithTheMusic() {
        assertTrue(Microphone.PRIORITY > Process.THREAD_PRIORITY_AUDIO)
    }

    @Test
    fun aBusySecondLosesNoSound() {
        assertTrue(Microphone.BUFFERED_STEPS * Microphone.STEP >= Microphone.SAMPLE_RATE)
    }
}
