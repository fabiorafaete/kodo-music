package com.youtubelite.app

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.ListSource.Kind
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.ShortsCatalog
import com.youtubelite.app.text.InterfaceText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lists of the YouTube mode. */
class VideoCatalogTest {
    private val asked = mutableListOf<String>()
    private var ok = true

    private val repo = MediaRepository(object : FakeBridge() {
        private fun answer(item: String) = if (!ok) """{"ok":false,"errorCode":3,"error":"offline"}""" else
            """{"ok":true,"data":{"hasMore":true,"nextCursor":"C2","items":[$item]}}"""

        override fun ytFeed(feed: String, cursor: String): String {
            asked += "$feed:$cursor"
            return answer(
                """{"type":"video","id":"abcdefghi01","title":"V","url":"https://y/watch?v=abcdefghi01","channel":"C"},
                {"type":"playlist","browseId":"VLPL1","title":"P"},
                {"type":"video","id":"abcdefghi02","title":"L","url":"https://y/2","live":true}"""
            )
        }

        override fun ytFeedQuery(feed: String, query: String, cursor: String): String {
            asked += "$feed:$query:$cursor"
            return answer("""{"type":"short","id":"abcdefghi03","title":"Gato 😂 #cat #fy","url":"https://y/shorts/abcdefghi03"}""")
        }
    })

    private fun page(kind: Kind, arg: String = "", cursor: String = ""): SearchPage = repo.loadPage(ListSource(kind, arg), cursor)

    @Test
    fun homeAndLikedAreOfYouTubeAndOnlyShowVideos() {
        val home = page(Kind.VIDEO_HOME)
        assertEquals(listOf("V", "P"), home.items.map { it.title })
        assertEquals(listOf(true, false), home.items.map { it.video })
        assertFalse(home.items[0].canDownload)
        assertEquals("C2", home.nextCursor)
        assertEquals(listOf("V"), page(Kind.VIDEO_LIKED, cursor = "x").items.map { it.title })
        assertEquals(listOf("home:", "liked:x"), asked)
    }

    @Test
    fun searchOfVideosIsNotTheOneOfSongs() {
        assertTrue(page(Kind.SEARCH, "rock").items.all { it.video })
        assertTrue(page(Kind.HOME).items.none { it.video })
    }

    @Test
    fun shortsWithoutASearchBringAnotherSubjectOnEachPage() {
        val first = page(Kind.SHORTS)
        assertEquals(listOf("Gato 😂" to true), first.items.map { it.title to it.video })
        assertEquals("1", first.nextCursor)
        page(Kind.SHORTS, cursor = "1")
        val last = page(Kind.SHORTS, cursor = "${InterfaceText.SHORTS_SUBJECTS.lastIndex}")
        assertFalse(last.hasMore)
        page(Kind.SHORTS, "gatos", "C2")
        val (a, b) = InterfaceText.SHORTS_SUBJECTS
        assertEquals(
            listOf("shorts_search:$a:", "shorts_search:$b:", "shorts_search:${InterfaceText.SHORTS_SUBJECTS.last()}:",
                "shorts_search:gatos:C2"), asked
        )
    }

    @Test
    fun failureIsToldAndThereIsNoNextPage() {
        ok = false
        val page = page(Kind.SHORTS)
        assertFalse(page.ok || page.hasMore)
        assertEquals(InterfaceText.NO_CONNECTION, page.error)
    }

    @Test
    fun hashtagsAtTheEndAreNotRead() {
        assertEquals("Música #1 do ano", ShortsCatalog.withoutTags("Música #1 do ano #viral  #fy "))
        assertEquals("only hashtags: better than nothing", "#humor #fy", ShortsCatalog.withoutTags("#humor #fy"))
        assertEquals("", ShortsCatalog.withoutTags(""))
    }
}
