package com.youtubelite.app.voice

import org.junit.Assert.assertEquals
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
    fun aNameIsNeverCutInTheMiddle() {
        listOf(VoiceAction.PLAY, VoiceAction.PLAY_HERE, VoiceAction.PLAY_ITEM, VoiceAction.VOLUME_SET, VoiceAction.NONE)
            .forEach { assertNull("$it", OrderTiming.settleMs(it)) }
        assertEquals(600L, OrderTiming.lastReadingMs(VoiceAction.PLAY))
        assertEquals(120L, OrderTiming.lastReadingMs(VoiceAction.NEXT))
    }
}
