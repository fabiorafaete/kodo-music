package com.youtubelite.app

import org.junit.Assert.assertEquals
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.settings.Catalog
import com.youtubelite.app.ui.AppTab
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild

/** How the screens look: sizes, touch targets and labels. The pictures go to `app/build/screens`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h873dp-xxhdpi")
class ScreenLayoutTest : ScreenTestBase() {
    private fun checkMain(name: String, minListDp: Int) {
        ShadowBuild.setManufacturer("realme")
        val a = open(::playing)
        shot(a, name)
        checkTargets(a.findViewById(R.id.rootContainer))
        val title = a.findViewById<TextView>(R.id.tvAppTitle)
        if (title.isShown) assertTrue("the name of the app is cut", title.lineCount == 1 && title.layout.getLineWidth(0) <= title.width)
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

    /** Downloaded playlists fill the width side by side; the songs of one of them stay one per row. */
    @Test @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    fun downloadedPlaylistsAreSideBySide() {
        val lists = listOf("Rock nacional para viagem com nome comprido", "Ana", "Músicas avulsas").mapIndexed { i, name ->
            TrackItem("", name, "", isPlaylist = true, channel = "92 de 100 músicas",
                browseId = if (i == 2) DownloadLibrary.SINGLE_LIST else TrackItem.DOWNLOADED_PREFIX + "VL$i")
        }
        val a = open { it.copy(tab = AppTab.DOWNLOADED, items = lists) }
        val rows = a.findViewById<RecyclerView>(R.id.rvTracks)
        fun row(i: Int) = rows.findViewHolderForAdapterPosition(i)!!.itemView
        assertTrue(row(0).top == row(1).top && row(1).left >= row(0).right && row(0).height == row(1).height)
        assertTrue(row(2).top >= row(0).bottom)
        assertTrue(row(0).findViewById<View>(R.id.btnPlaylistOptions).isShown && !row(2).findViewById<View>(R.id.btnPlaylistOptions).isShown)
        checkTargets(a.findViewById(R.id.rootContainer))
        shot(a, "downloaded-grid")
        set(a) { it.copy(collection = lists[0], items = songs) }
        assertTrue(row(1).top >= row(0).bottom && row(0).width > rows.width * 3 / 4)
        shot(a, "downloaded-songs")
    }

    /** The last tab was once hidden beyond the edge, waiting for a scroll. */
    @Test @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    fun everyTabIsOnTheScreen() {
        val inBoth = listOf(R.id.btnTabHome, R.id.btnTabMusic, R.id.btnTabLiked, R.id.btnTabPlaylists, R.id.btnTabLive)
        checkTabs("tabs", inBoth + R.id.btnTabDownloaded, gone = R.id.btnTabShorts)
        catalog = Catalog.YOUTUBE
        checkTabs("tabs-youtube", inBoth + R.id.btnTabShorts, gone = R.id.btnTabDownloaded)
    }

    private fun checkTabs(name: String, ids: List<Int>, gone: Int) {
        val a = open { it }
        assertTrue(!a.findViewById<View>(gone).isShown)
        val tabs = ids.map { a.findViewById<View>(it) }
        val row = a.findViewById<View>(R.id.rowTabs)
        shot(a, name)
        checkTargets(row)
        tabs.forEach { assertTrue(it.isShown && it.width > 0 && it.left >= 0 && it.right <= row.width) }
        assertEquals("one row on an ordinary phone", 1, tabs.map { it.top }.distinct().size)
    }
}
