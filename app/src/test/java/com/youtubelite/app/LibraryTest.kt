package com.youtubelite.app

import com.youtubelite.app.data.ItemKind
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.library.DownloadLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val missing = HashSet<String>()
    private val file get() = File(tmp.root, "library.json")

    private fun open(older: List<TrackItem> = emptyList()) = DownloadLibrary(file, { it !in missing }, { older }, { deletes && missing.add(it) })
    private var deletes = true
    private fun track(n: Int, host: String = "www") =
        TrackItem("abcdefghi%02d".format(n), "T$n", "https://$host.youtube.com/watch?v=abcdefghi%02d".format(n), "3:0$n", "A$n")
    private fun playlist(id: String, title: String) = TrackItem("", title, "", isPlaylist = true, browseId = id)
    private fun DownloadLibrary.list(arg: String = "") = page(ListSource(ListSource.Kind.DOWNLOADED, arg)).items

    @Test
    fun playlistShowsItsNameAndCountAndOpensInOrder() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(2), track(1), track(3)))
        assertTrue("nothing finished yet", library.list().isEmpty())
        library.onDownloaded(track(1), "content://1")
        library.onDownloaded(track(2), "content://2")
        library.list().single().let {
            assertEquals("Rock" to "2 de 3 músicas", it.title to it.channel)
            assertTrue(it.isPlaylist && it.isDownloadedList && it.kind == ItemKind.PLAYLIST)
            assertEquals(listOf("T2", "T1"), library.list(DownloadLibrary.idOf(it)).map(TrackItem::title))
        }
        library.onDownloaded(track(3), "content://3")
        // Another launch of the app reads the same.
        val again = open()
        assertEquals("3 músicas", again.list().single().channel)
        assertEquals(listOf(track(2), track(1), track(3)), again.list("VLPL1"))
    }

    @Test
    fun loudnessOfTheSongIsKeptWithItsFile() {
        open().apply {
            onDownloaded(track(1), "content://1", loudnessDb = 6.8)
            onDownloaded(track(2), "content://2")
        }
        val again = open()
        assertEquals(6.8, again.loudnessOf(track(1, "music").url), 0.0)
        assertEquals("saved without it", 0.0, again.loudnessOf(track(2).url), 0.0)
        assertEquals("unknown song", 0.0, again.loudnessOf(track(3).url), 0.0)
    }

    @Test
    fun oneFileServesTheSongInEveryPlaceItAppears() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1, "music")))
        library.addToPlaylist(playlist("MPRE1", "Album"), listOf(track(1)))
        library.onDownloaded(track(1), "content://1")
        assertEquals("content://1", library.localUri(track(1, "music").url))
        assertEquals("content://1", library.localUri(track(1).url))
        assertNull(library.localUri(track(2).url))
        assertEquals(listOf("Album", "Rock"), library.list().map { it.title })
        assertEquals(ItemKind.ALBUM, library.list().first().kind)
    }

    @Test
    fun missingFilesLeaveTheListsAndComeBack() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2)))
        library.onDownloaded(track(1), "content://1")
        library.onDownloaded(track(2), "content://2")
        missing += "content://1"
        assertEquals("1 de 2 músicas", library.list().single().channel)
        assertEquals(listOf("T2"), library.list("VLPL1").map { it.title })
        assertNull("a missing file is streamed", library.localUri(track(1).url))
        missing += "content://2"
        assertTrue(library.list().isEmpty())
        missing.clear()
        assertEquals("2 músicas", library.list().single().channel)
    }

    @Test
    fun singleSongsAndOlderDownloadsHaveTheirOwnList() {
        val old = TrackItem("", "Old song", "content://media/9")
        val library = open(listOf(old))
        library.onDownloaded(track(1), "content://1")
        val single = library.list().single()
        assertEquals("Músicas avulsas" to "2 músicas", single.title to single.channel)
        assertEquals(setOf("Old song", "T1"), library.list(DownloadLibrary.idOf(single)).map { it.title }.toSet())
        assertEquals("content://media/9", library.localUri(old.url))
        assertEquals("imported only once", "2 músicas", open(listOf(old)).list().single().channel)
    }

    @Test
    fun everySongSaysTheListItIsIn() {
        val library = open()
        assertTrue(library.everySong().isEmpty())
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2)))
        library.onDownloaded(track(1), "content://1")
        library.onDownloaded(track(3), "content://3")
        val places = library.everySong().associate { it.track.title to it.list }
        assertEquals(setOf("T1", "T3"), places.keys) // the second one is not on the phone yet
        assertEquals("Rock", library.list().first { it.browseId == places["T1"] }.title)
        assertEquals(DownloadLibrary.SINGLE_LIST, places["T3"])
    }

    @Test
    fun brokenFileStartsEmptyAndDownloadingAgainMovesUp() {
        file.writeText("{broken")
        val library = open()
        assertTrue(library.list().isEmpty())
        listOf("VLPL1" to "A", "VLPL2" to "B").forEachIndexed { i, (id, title) ->
            library.addToPlaylist(playlist(id, title), listOf(track(i)))
            library.onDownloaded(track(i), "content://$i")
        }
        assertEquals(listOf("B", "A"), library.list().map { it.title })
        library.addToPlaylist(playlist("VLPL1", "A"), listOf(track(5)))
        assertEquals(listOf("A" to "1 de 2 músicas", "B" to "1 música"), library.list().map { it.title to it.channel })
        assertFalse(library.page(ListSource(ListSource.Kind.DOWNLOADED)).hasMore)
    }

    @Test
    fun playlistWithoutCoverUsesTheOneOfASong() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2)))
        library.onDownloaded(track(1), "content://1")
        assertEquals("", library.list().single().thumbnail)
        library.onDownloaded(track(2).copy(thumbnail = "https://i/2.jpg"), "content://2")
        assertEquals("https://i/2.jpg", library.list().single().thumbnail)
        library.addToPlaylist(playlist("VLPL1", "Rock").copy(thumbnail = "https://i/own.jpg"), emptyList())
        assertEquals("https://i/own.jpg", library.list().single().thumbnail)
    }

    @Test
    fun renamedPlaylistKeepsItsNameAndPlace() {
        val library = open()
        listOf("VLPL1" to "A", "VLPL2" to "B").forEachIndexed { i, (id, title) ->
            library.addToPlaylist(playlist(id, title), listOf(track(i)))
            library.onDownloaded(track(i), "content://$i")
        }
        val a = library.list().last()
        assertTrue(library.rename(a, "  Para dormir "))
        assertEquals(listOf("B", "Para dormir"), open().list().map { it.title })
        assertFalse("blank", library.rename(a, "  "))
        assertFalse("unknown", library.rename(playlist("downloaded:VLPL9", "X"), "Y"))
        library.addToPlaylist(playlist("VLPL1", "A"), listOf(track(5)))
        assertEquals("downloading again keeps the chosen name", "Para dormir", library.list().first().title)
        assertTrue(DownloadLibrary.isPlaylist(a) && !DownloadLibrary.isPlaylist(playlist(DownloadLibrary.SINGLE_LIST, "S")))
    }

    @Test
    fun removingDeletesTheFileOnlyWhenNoOtherPlaylistUsesIt() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2)))
        library.addToPlaylist(playlist("VLPL2", "Ana"), listOf(track(1)))
        listOf(1, 2).forEach { library.onDownloaded(track(it), "content://$it") }
        val rock = library.list().single { it.title == "Rock" }
        val ana = library.list().single { it.title == "Ana" }

        assertEquals(listOf("Ana"), library.otherPlaylistsWith(track(1), rock))
        assertTrue(library.remove(track(1), rock))
        assertTrue("the other playlist still plays it", missing.isEmpty() && library.localUri(track(1).url) != null)
        assertEquals(listOf("T2"), library.list("VLPL1").map { it.title })

        assertTrue(library.otherPlaylistsWith(track(1), ana).isEmpty())
        assertTrue(library.remove(track(1), ana))
        assertEquals(setOf("content://1"), missing)
        assertEquals("an empty playlist goes away", listOf("Rock" to "1 música"), open().list().map { it.title to it.channel })
    }

    @Test
    fun removingAPlaylistKeepsWhatOthersUseAndWhatAndroidRefuses() {
        val library = open()
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2), track(3)))
        library.addToPlaylist(playlist("VLPL2", "Ana"), listOf(track(1)))
        listOf(1, 2).forEach { library.onDownloaded(track(it), "content://$it") }
        val rock = library.list().single { it.title == "Rock" }
        assertEquals(DownloadLibrary.Removal(deleted = 1, shared = 1), library.countRemoval(rock))
        assertTrue(library.isOnlyIn(rock, track(3)) && !library.isOnlyIn(rock, track(1)))

        deletes = false
        assertEquals(1, library.removePlaylist(rock))
        assertEquals(listOf("T2"), library.list("VLPL1").map { it.title })
        deletes = true
        assertEquals(0, library.removePlaylist(rock))
        assertEquals(setOf("content://2"), missing)
        assertEquals("nothing became a single song", listOf("Ana" to "1 música"), open().list().map { it.title to it.channel })
        assertEquals("unknown", 0, library.removePlaylist(playlist("downloaded:VLPL9", "X")))
        assertEquals(DownloadLibrary.Removal(0, 0), library.countRemoval(rock))
    }

    @Test
    fun refusedRemovalChangesNothingAndMissingFileCanBeRemoved() {
        val library = open()
        library.onDownloaded(track(1), "content://1")
        library.onDownloaded(track(2), "content://2")
        val single = library.list().single()
        deletes = false
        assertFalse(library.remove(track(1), single))
        assertEquals("2 músicas", library.list().single().channel)
        missing += "content://2" // deleted by another app
        assertTrue(library.remove(track(2), single))
        missing.clear()
        assertEquals(listOf("T1"), open().list("single").map { it.title })
    }

    @Test
    fun playlistTakesTheSongsOfOlderVersionsWithoutDownloadingAgain() {
        fun old(title: String, duration: String, n: Int) = TrackItem("", title, "content://media/$n", duration)
        val library = open(listOf(old("T1", "3:02", 1), old("T2", "9:59", 2), old("AC_DC live", "", 3)))
        val acdc = track(3).copy(title = "AC/DC live")
        library.addToPlaylist(playlist("VLPL1", "Rock"), listOf(track(1), track(2), acdc))
        assertEquals("content://media/1", library.localUri(track(1).url))
        assertNull("same name, another song", library.localUri(track(2).url))
        assertEquals("content://media/3", library.localUri(acdc.url))
        assertEquals(
            listOf("Rock" to "2 de 3 músicas", "Músicas avulsas" to "1 música"),
            library.list().map { it.title to it.channel }
        )
    }
}
