package com.youtubelite.app

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.RecentPages
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RecentPagesTest {
    private var clock = 0L
    private var asked = 0
    private val home = ListSource(ListSource.Kind.HOME)
    private val pages = RecentPages(keepMs = 1_000) { clock }

    private fun answer(ok: Boolean = true, songs: Int = 1): SearchPage {
        asked++
        return SearchPage(ok, List(songs) { TrackItem("id$it", "Song $asked", "https://x/$it") }, false, "")
    }

    @Test
    fun recentListIsNotAskedAgain() {
        val first = pages.get(home, "") { answer() }
        clock = 999
        assertSame(first, pages.get(home, "") { answer() })
        assertEquals("another page and another list are not the same", 3, run {
            pages.get(home, "2") { answer() }
            pages.get(ListSource(ListSource.Kind.LIKED), "") { answer() }
            asked
        })
        clock = 1_000
        pages.get(home, "") { answer() }
        assertEquals("too old", 4, asked)
    }

    @Test
    fun failedAndEmptyAnswersAreNotKept() {
        pages.get(home, "") { answer(ok = false) }
        pages.get(home, "") { answer(songs = 0) }
        pages.get(home, "") { answer() }
        assertEquals(3, asked)
    }

    @Test
    fun answerFromBeforeAChangeIsNotKept() {
        pages.get(home, "") { answer().also { pages.forget() } }
        pages.get(home, "") { answer() }
        assertEquals(2, asked)
    }

    @Test
    fun onlyTheLastListsStayInMemory() {
        (0..20).forEach { pages.get(home, "$it") { answer() } }
        pages.get(home, "20") { answer() }
        assertEquals(21, asked)
        pages.get(home, "0") { answer() }
        assertEquals("the oldest one left", 22, asked)
    }

    @Test
    fun whatThePersonChangesRenewsTheLists() {
        var feeds = 0
        val repo = MediaRepository(object : FakeBridge() {
            override fun ytFeed(feed: String, cursor: String) = super.ytFeed(feed, cursor).also { feeds++ }
        })
        repeat(2) { repo.loadPage(home, "") }
        assertEquals(1, feeds)
        val changes = listOf<() -> Unit>(
            { repo.likeTrack("dQw4w9WgXcQ") }, { repo.createPlaylist("x") }, { repo.addTrackToPlaylist("PL1", "dQw4w9WgXcQ") },
            { repo.setCookies("a=b") }, { repo.clearCookies() }, { repo.forgetRecent() }
        )
        changes.forEachIndexed { i, change ->
            change()
            repeat(2) { repo.loadPage(home, "") }
            assertEquals("change $i", i + 2, feeds)
        }
    }
}
