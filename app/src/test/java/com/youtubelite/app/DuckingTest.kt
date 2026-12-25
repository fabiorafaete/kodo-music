package com.youtubelite.app

import com.youtubelite.app.player.Ducking
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DuckingTest {
    private val volumes = mutableListOf<Float>()

    @Test
    fun loweredMusicComesBackByItself() = runTest {
        val ducking = Ducking(this) { volumes += it }
        ducking.lower(true)
        advanceTimeBy(Ducking.LIMIT_MS)
        assertEquals(Ducking.LOW, volumes.last())
        advanceUntilIdle()
        assertEquals(Ducking.FULL, volumes.last())
    }

    @Test
    fun volumeNeverJumps() = runTest {
        val ducking = Ducking(this) { volumes += it }
        ducking.lower(true)
        advanceTimeBy(Ducking.DOWN_MS / 2)
        ducking.lower(false) // in the middle of going down
        advanceUntilIdle()
        ducking.lower(true)
        advanceTimeBy(Ducking.DOWN_MS + 1)
        ducking.lower(false)
        advanceUntilIdle()
        val jumps = (listOf(Ducking.FULL) + volumes).zipWithNext { a, b -> abs(a - b) }
        assertTrue("largest jump: ${jumps.max()}", jumps.max() < 0.2f)
        assertTrue(volumes.all { it in Ducking.LOW..Ducking.FULL })
        assertEquals(Ducking.FULL, volumes.last())
    }

    @Test
    fun safetyDoesNotActAfterTheMusicIsBack() = runTest {
        val ducking = Ducking(this) { volumes += it }
        ducking.lower(true)
        advanceTimeBy(Ducking.DOWN_MS + 1)
        ducking.lower(false)
        advanceTimeBy(Ducking.UP_MS + 1)
        val changes = volumes.size
        advanceUntilIdle()
        assertEquals(changes, volumes.size)
    }

    @Test
    fun musicAtFullVolumeIsNotTouched() = runTest {
        Ducking(this) { volumes += it }.lower(false)
        advanceUntilIdle()
        assertTrue(volumes.isEmpty())
    }
}
