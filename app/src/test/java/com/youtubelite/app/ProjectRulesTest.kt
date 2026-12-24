package com.youtubelite.app

import com.youtubelite.app.player.SpeakerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The rules of AGENTS.md that a machine can check. */
class ProjectRulesTest {
    private val root = File("src/main/java/com/youtubelite/app")
    private val sources = root.walk().filter { it.extension == "kt" }.toList()

    private fun offenders(rule: (File, String) -> Boolean) = sources.flatMap { file ->
        file.readLines().filter { rule(file, it) }.map { "${file.name}: ${it.trim()}" }
    }

    @Test
    fun interfaceTextLivesInItsPlaces() {
        val accented = Regex("[À-ÖØ-öø-ÿ]")
        assertEquals(emptyList<String>(), offenders { f, line -> f.name != "InterfaceText.kt" && accented in line })
    }

    @Test
    fun lowerLayersDoNotKnowTheScreens() {
        // Services and receivers open the main screen from a notification; nothing else may.
        val allowed = setOf("DownloadService.kt", "PlaybackService.kt", "UpdatedReceiver.kt")
        assertEquals(emptyList<String>(), offenders { f, line ->
            f.parentFile.name != "ui" && f.name !in allowed && line.startsWith("import com.youtubelite.app.ui.")
        })
    }

    @Test
    fun onlyTheGatewayCallsTheNativeLibrary() {
        assertEquals(emptyList<String>(), offenders { f, line ->
            f.name != "NativeGateway.kt" && line.startsWith("import com.youtubelite.app.nativebridge.")
        })
    }

    @Test
    fun trackChangesHaveNoLiveRegion() {
        val layout = File("src/main/res/layout/activity_main.xml").readText()
        val title = layout.substringAfter("@+id/tvNowPlaying").substringBefore("/>")
        assertTrue("accessibilityLiveRegion" !in title)
    }

    @Test
    fun speakerSoundNeverGoesAboveTheOriginalPeak() {
        val bands = SpeakerProfile.BANDS
        assertTrue(bands.maxOf { it.gainDb } + SpeakerProfile.HEADROOM_DB <= 0f)
        assertTrue(SpeakerProfile.LIMIT_DB < 0f)
        assertEquals(bands.map { it.upToHz }.sorted(), bands.map { it.upToHz })
    }
}
