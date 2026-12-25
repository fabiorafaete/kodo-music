package com.kodomusic.app

import com.kodomusic.app.data.ListSource
import com.kodomusic.app.data.ListSource.Kind
import com.kodomusic.app.data.MediaRepository
import com.kodomusic.app.data.RecentPages
import com.kodomusic.app.data.SearchPage
import com.kodomusic.app.data.ShortsCatalog
import com.kodomusic.app.text.InterfaceText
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

    /** What each feed answers: the names of the broadcasts that are on, and "x" for a video that is not. */
    private val lives = mutableMapOf<String, String>()
    private val liveRepo = MediaRepository(object : FakeBridge() {
        private fun answer(feed: String, cursor: String) = lives[feed].let { names ->
            if (names == null) """{"ok":false,"errorCode":3}""" else names.map {
                """{"type":"video","id":"${"$it".repeat(11)}","title":"$it","url":"https://y/$it","live":${it != 'x'}}"""
            }.joinToString(",", """{"ok":true,"data":{"hasMore":true,"nextCursor":"${cursor}N","items":[""", "]}}")
        }
        override fun ytFeed(feed: String, cursor: String) = answer(feed, cursor)
        override fun ytFeedQuery(feed: String, query: String, cursor: String): String {
            asked += "$feed:$query:$cursor"
            return answer(feed, cursor)
        }
    }, RecentPages(keepMs = 0))
    private fun live(arg: String = "", cursor: String = "") = liveRepo.loadPage(ListSource(Kind.VIDEO_LIVE, arg), cursor)
    private val SearchPage.names get() = items.joinToString("") { it.title }

    @Test
    fun liveStartsWithTheChannelsOfThePersonAndWhatYouTubeRecommends() {
        lives += mapOf("home" to "xhs", "subscriptions" to "sx", "live_home" to "axbh", "live_search" to "bcxd")
        liveRepo.loadPage(ListSource(Kind.VIDEO_HOME), "")
        val first = live()
        assertEquals("shab", first.names)
        assertTrue("they open to be watched", first.items.all { it.video && it.live && !it.canDownload })
        assertTrue(asked.isEmpty())
        val second = live(cursor = first.nextCursor)
        assertEquals("the ones already shown do not come again", "cd", second.names)
        live(cursor = second.nextCursor)
        assertEquals(listOf("live_search:ao vivo:", "live_search:ao vivo:N"), asked)
    }

    @Test
    fun liveWithoutAnAccountOrWithoutThePageOfYouTubeStillHasBroadcasts() {
        lives += mapOf("live_home" to "ab", "live_search" to "c")
        assertEquals("ab", live().names)
        lives -= "live_home"
        assertEquals("c", live().names)
        lives.clear()
        assertFalse(live().ok)
    }

    @Test
    fun searchOfBroadcastsIsOnlyOfYouTube() {
        lives += mapOf("live_search" to "ax")
        assertEquals("a", live("futebol").names)
        live("futebol", "N")
        assertEquals(listOf("live_search:futebol:", "live_search:futebol:N"), asked)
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
