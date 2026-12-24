package com.youtubelite.app

import com.youtubelite.app.player.Ducking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DuckingTest {
    @Test
    fun loweredMusicComesBackByItself() = runTest {
        val volumes = mutableListOf<Float>()
        val ducking = Ducking(this) { volumes += it }
        ducking.lower(true)
        advanceTimeBy(Ducking.LIMIT_MS - 1)
        assertEquals(listOf(Ducking.LOW), volumes)
        advanceUntilIdle()
        assertEquals(listOf(Ducking.LOW, Ducking.FULL), volumes)
        ducking.lower(true)
        ducking.lower(false)
        advanceUntilIdle()
        assertEquals("the safety must not act later", 4, volumes.size)
    }
}
