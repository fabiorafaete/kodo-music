package com.youtubelite.app

import org.junit.Assert.assertEquals
import android.view.View
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.settings.GestureMode
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How the screens look: sizes, touch targets and labels. The pictures go to `app/build/screens`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h873dp-xxhdpi")
class ScreenLayoutTest : ScreenTestBase() {
    private fun checkMain(name: String, minListDp: Int) {
        YoutubeLiteApp.instance.settings.gestureMode = GestureMode.PLAYER
        val a = open(::playing)
        shot(a, name)
        checkTargets(a.findViewById(R.id.rootContainer))
        val density = a.resources.displayMetrics.density
        val list = a.findViewById<View>(R.id.boxList).height / density
        assertTrue("list with $list dp", list >= minListDp)
        val card = a.findViewById<View>(R.id.playerCard)
        assertTrue(card.bottom <= a.findViewById<View>(R.id.rootContainer).height)

        set(a) { it.copy(collection = playlist, items = songs, downloadProgress = DownloadProgress(
            completedCount = 5, failedCount = 1, totalCount = 6, percent = 90, message = "5 músicas baixadas, 1 falhou")) }
        shot(a, "$name-playlist")
        listOf(R.id.btnPlayAll, R.id.btnDownloadPlaylist, R.id.btnSelectMode, R.id.btnBack, R.id.btnRetryDownload,
            R.id.btnDismissDownload)
            .forEach { assertTrue(a.resources.getResourceEntryName(it), a.findViewById<View>(it).isShown) }
        checkTargets(a.findViewById(R.id.rootContainer))
        val left = a.findViewById<View>(R.id.boxList).height / density
        assertTrue("playlist list with $left dp", left >= 56)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun smallScreen() = checkMain("small", 60)

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi")
    fun commonScreen() = checkMain("common", 200)

    /** Realme C55: the list used to show a single song. */
    @Test @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    fun shortScreen() = checkMain("short", 150)

    @Test @Config(qualifiers = "w800dp-h1280dp-hdpi")
    fun tablet() = checkMain("tablet", 400)

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi", fontScale = 1.5f)
    fun largeFont() = checkMain("large-font", 100)

    /** Baixadas is the last tab: it was once hidden beyond the edge, waiting for a scroll. */
    @Test @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    fun everyTabIsOnTheScreen() {
        val a = open { it }
        val tabs = listOf(R.id.btnTabHome, R.id.btnTabMusic, R.id.btnTabLiked, R.id.btnTabPlaylists, R.id.btnTabDownloaded)
            .map { a.findViewById<View>(it) }
        val row = a.findViewById<View>(R.id.rowTabs)
        tabs.forEach { assertTrue(it.isShown && it.width > 0 && it.left >= 0 && it.right <= row.width) }
        assertEquals("one row on an ordinary phone", 1, tabs.map { it.top }.distinct().size)
    }
}
