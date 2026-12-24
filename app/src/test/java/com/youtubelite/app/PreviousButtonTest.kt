package com.youtubelite.app

import android.view.KeyEvent
import com.youtubelite.app.player.PreviousButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviousButtonTest {
    private var clock = 5L
    private val button = PreviousButton { clock }
    private fun previousAt(ms: Long): Boolean {
        clock = ms
        return button.isCopy(KeyEvent.KEYCODE_MEDIA_PREVIOUS, isDown = true)
    }

    @Test
    fun copyOfTheSpeakerIsIgnored() {
        assertFalse("the first one, even right after the phone starts", previousAt(5))
        assertTrue(previousAt(49))
        assertTrue(previousAt(133))
    }

    @Test
    fun eachRequestOfThePersonGoesBackOneSong() {
        assertEquals(listOf(false, false, false), listOf(1_000L, 1_300L, 1_700L).map(::previousAt))
    }

    @Test
    fun otherButtonsAndReleasesAreNeverIgnored() {
        previousAt(1_000)
        listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK).forEach {
            repeat(2) { _ -> assertFalse(button.isCopy(it, isDown = true)) }
        }
        assertFalse(button.isCopy(KeyEvent.KEYCODE_MEDIA_PREVIOUS, isDown = false))
    }
}
