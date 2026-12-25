package com.kodomusic.app

import com.kodomusic.app.player.SpeakerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/** The rules of AGENTS.md that a machine can check. */
class ProjectRulesTest {
    private val root = File("src/main/java/com/kodomusic/app")
    private val sources = root.walk().filter { it.extension == "kt" }.toList()

    private fun offenders(rule: (File, String) -> Boolean) = sources.flatMap { file ->
        file.readLines().filter { rule(file, it) }.map { "${file.name}: ${it.trim()}" }
    }

    /** Only what installed copies need: their identity and the place of the saved session. */
    @Test
    fun theOldNameIsGone() {
        val old = Regex("(youtube|yt)[ _-]?" + "lite", RegexOption.IGNORE_CASE)
        val files = listOf(File("src"), File("build.gradle.kts"), File("proguard-rules.pro"), File("../voice/src"), File("../tools"))
            .flatMap { it.walk() }.filter { it.extension in setOf("kt", "kts", "xml", "pro", "rs", "py") }
        assertTrue("files were read", files.size > 100)
        assertEquals(listOf("CookieStorage.kt", "build.gradle.kts"), files.filter { old in it.readText() }.map { it.name }.sorted())
    }

    @Test
    fun interfaceTextLivesInItsPlaces() {
        val accented = Regex("[À-ÖØ-öø-ÿ]")
        assertEquals(emptyList<String>(), offenders { f, line -> f.name != "InterfaceText.kt" && accented in line })
    }

    @Test
    fun lowerLayersDoNotKnowTheScreens() {
        // Services and receivers open the main screen from a notification; nothing else may.
        val allowed = setOf("DownloadService.kt", "PlaybackService.kt", "AssistantService.kt", "UpdatedReceiver.kt")
        assertEquals(emptyList<String>(), offenders { f, line ->
            f.parentFile.name != "ui" && f.name !in allowed && line.startsWith("import com.kodomusic.app.ui.")
        })
    }

    @Test
    fun onlyTheGatewayCallsTheNativeLibrary() {
        assertEquals(emptyList<String>(), offenders { f, line ->
            f.name != "NativeGateway.kt" && line.startsWith("import com.kodomusic.app.nativebridge.")
        })
    }

    @Test
    fun onlyTheVoiceEngineCallsItsLibrary() {
        assertEquals(emptyList<String>(), offenders { f, line ->
            f.name !in setOf("VoiceEngine.kt", "VoiceBridge.kt") && "VoiceBridge." in line
        })
    }

    @Test
    fun trackChangesHaveNoLiveRegion() {
        val layout = File("src/main/res/layout/activity_main.xml").readText()
        val title = layout.substringAfter("@+id/tvNowPlaying").substringBefore("/>")
        assertTrue("accessibilityLiveRegion" !in title)
    }

    @Test
    fun colorsOfTheBadgesCanBeRead() {
        val colors = Regex("""name="(\w+)">#(\w{6})<""").findAll(File("src/main/res/values/colors.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].chunked(2).map { c -> c.toInt(16) / 255.0 } }
        fun light(name: String) = colors.getValue(name)
            .map { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            .let { (r, g, b) -> 0.2126 * r + 0.7152 * g + 0.0722 * b }
        listOf("accent_cyan", "error_coral", "text_secondary").forEach {
            val contrast = (light(it) + 0.05) / (light("surface_elevated") + 0.05)
            assertTrue("$it has $contrast", contrast >= 4.5)
        }
    }

    @Test
    fun speakerSoundNeverGoesAboveTheOriginalPeak() {
        val bands = SpeakerProfile.BANDS
        assertTrue(bands.maxOf { it.gainDb } + SpeakerProfile.HEADROOM_DB <= 0f)
        assertTrue(SpeakerProfile.LIMIT_DB < 0f)
        assertEquals(bands.map { it.upToHz }.sorted(), bands.map { it.upToHz })
    }
}
