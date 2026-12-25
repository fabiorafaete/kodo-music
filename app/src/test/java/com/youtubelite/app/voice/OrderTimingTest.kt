package com.youtubelite.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderTimingTest {
    @Test
    fun aCompleteOrderIsFasterThanOneThatMayGoOn() {
        val pause = OrderTiming.settleMs(VoiceAction.PAUSE)!!
        listOf(VoiceAction.NEXT, VoiceAction.PREVIOUS, VoiceAction.VOLUME_UP, VoiceAction.VOLUME_DOWN).forEach {
            assertTrue("$it", OrderTiming.settleMs(it)!! >= 500 && pause < 200)
        }
    }

    @Test
    fun anOrderThatStopsBeforeTheNameMayGoOn() {
        listOf("toca", "Kodo toca", "toca a música", "procura a banda").forEach {
            assertTrue(it, OrderTiming.mayGoOn(listOf(it), VoiceAction.RESUME))
        }
        assertTrue(OrderTiming.mayGoOn(listOf("Toca a playlist"), VoiceAction.NEXT_PLAYLIST))
        assertTrue(OrderTiming.mayGoOn(listOf("eu quero ouvir"), VoiceAction.NONE))
        assertTrue(OrderTiming.mayGoOn(listOf("toca as melhores da"), VoiceAction.PLAY))
        listOf(
            "volta a tocar" to VoiceAction.RESUME, "continua" to VoiceAction.RESUME, "próxima playlist" to VoiceAction.NEXT_PLAYLIST,
            "toca evidências" to VoiceAction.PLAY, "kodo" to VoiceAction.NONE, "pausa a música" to VoiceAction.PAUSE
        ).forEach { (said, action) -> assertFalse(said, OrderTiming.mayGoOn(listOf(said), action)) }
        assertFalse(OrderTiming.mayGoOn(emptyList(), VoiceAction.NONE))
    }

    @Test
    fun aNameIsNeverCutInTheMiddle() {
        listOf(VoiceAction.PLAY, VoiceAction.PLAY_HERE, VoiceAction.PLAY_ITEM, VoiceAction.VOLUME_SET, VoiceAction.NONE)
            .forEach { assertNull("$it", OrderTiming.settleMs(it)) }
        assertEquals(600L, OrderTiming.lastReadingMs(VoiceAction.PLAY))
        assertEquals(120L, OrderTiming.lastReadingMs(VoiceAction.NEXT))
    }
}
