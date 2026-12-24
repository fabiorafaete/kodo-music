package com.youtubelite.app

import com.youtubelite.app.player.QuickConnectSource
import com.youtubelite.app.player.RetryRules
import com.youtubelite.app.player.SoundReserve
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundReserveTest {
    @Test
    fun twoSilentServersInARowAreNotHeard() {
        val attempt = QuickConnectSource.READ_MS + QuickConnectSource.QUICK_MS + QuickConnectSource.PATIENT_MS
        val waits = RetryRules.networkDelayMs(1)!! + RetryRules.networkDelayMs(2)!!
        assertTrue(2 * attempt + waits < SoundReserve.MIN_MS)
    }

    @Test
    fun aWeakNetworkGivesOneWaitAndNotManyCuts() {
        assertTrue(SoundReserve.TO_GO_ON_MS > SoundReserve.TO_START_MS)
        assertTrue(SoundReserve.TO_GO_ON_MS < SoundReserve.MIN_MS)
        assertTrue(SoundReserve.MIN_MS < SoundReserve.MAX_MS)
    }
}
