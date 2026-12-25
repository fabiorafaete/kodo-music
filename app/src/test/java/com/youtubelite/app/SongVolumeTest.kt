package com.youtubelite.app

import com.youtubelite.app.player.Loudness
import com.youtubelite.app.player.SongVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongVolumeTest {
    @Test
    fun loudSongsGoDownByWhatYouTubeSays() {
        assertEquals(0.5f, Loudness.volumeFor(6.02), 0.001f)
        assertEquals(0.457f, Loudness.volumeFor(6.8), 0.001f)
    }

    @Test
    fun noSongIsTurnedUpNorSilenced() {
        listOf(0.0, -1.8, -20.0, Double.NaN).forEach { assertEquals(1f, Loudness.volumeFor(it)) }
        val lowest = Loudness.volumeFor(Loudness.MAX_CUT_DB)
        assertEquals(lowest, Loudness.volumeFor(500.0))
        assertTrue(lowest > 0.2f)
    }

    @Test
    fun theAssistantAndTheSongDoNotUndoEachOther() {
        val applied = mutableListOf<Float>()
        val volume = SongVolume { applied += it }
        volume.song = 0.5f
        volume.ducking = 0.2f
        volume.song = 1f // the next song starts while the assistant listens
        volume.ducking = 1f
        assertEquals(listOf(0.5f, 0.1f, 0.2f, 1f), applied)
        volume.song = 1f
        assertEquals("the same volume is not set again", 4, applied.size)
    }
}
