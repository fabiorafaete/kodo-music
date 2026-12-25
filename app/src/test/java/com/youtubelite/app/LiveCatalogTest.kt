package com.youtubelite.app

import com.youtubelite.app.data.FeedParser
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.LiveCatalog
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.RecentPages
import com.youtubelite.app.text.InterfaceText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class LiveCatalogTest {
    private fun item(id: String, title: String, live: Boolean, channel: String = "A") =
        """{"type":"video","id":"${id.repeat(11)}","url":"https://y/watch?v=${id.repeat(11)}","title":"$title","channel":"$channel","live":$live}"""

    private fun page(vararg items: String) =
        """{"ok":true,"data":{"hasMore":true,"nextCursor":"N","items":[${items.joinToString(",")}]}}"""

    private val bridge = object : FakeBridge() {
        val asked = CopyOnWriteArrayList<String>()
        var liked = page(item("d", "Liked station", true), item("e", "Liked song", false))
        var stations = page(item("c", "Station", true), item("b", "Song (Ao Vivo)", false))
        var others = page(item("a", "Radio", true), item("b", "Song (Ao Vivo)", false))
        override fun ytFeed(feed: String, cursor: String) = if (feed == "music_liked") liked else others
        override fun ytFeedQuery(feed: String, query: String, cursor: String) =
            (if (feed == "music_search_videos") stations else others).also { asked += "$feed|$query|$cursor" }
        override fun searchVideos(platform: String, query: String, limit: Int, cursor: String) =
            """{"ok":true,"hasMore":false,"nextCursor":"","items":[${item("a", "Radio", true)},${item("b", "Song (Ao Vivo)", false)}]}"""
    }
    private val repo = MediaRepository(bridge, RecentPages(keepMs = 0))
    private fun load(kind: ListSource.Kind, query: String = "x", cursor: String = "") =
        repo.loadPage(ListSource(kind, query), cursor)
    private fun titles(kind: ListSource.Kind, query: String = "x") = load(kind, query).items.map { it.title }

    @Test
    fun noListOfSongsHasABroadcast() {
        listOf(ListSource.Kind.HOME, ListSource.Kind.MUSIC_SEARCH, ListSource.Kind.COLLECTION)
            .forEach { assertEquals("$it", listOf("Song (Ao Vivo)"), titles(it)) }
        assertEquals(listOf("Liked song"), titles(ListSource.Kind.LIKED))
        assertEquals("the next page is not lost", "N", load(ListSource.Kind.LIKED).nextCursor)
    }

    @Test
    fun thoseOfThePersonComeFirstInTheTab() {
        assertEquals(listOf("Liked station", "Station", "Radio"), titles(ListSource.Kind.LIVE, ""))
        bridge.others = page(item("f", "In a playlist", true))
        load(ListSource.Kind.COLLECTION)
        bridge.liked = """{"ok":false,"errorCode":10}"""
        bridge.stations = "nada"
        assertEquals(listOf("In a playlist", "Liked station"), titles(ListSource.Kind.LIVE, ""))
        bridge.others = "nada"
        assertTrue("they are enough", load(ListSource.Kind.LIVE, "").ok)
    }

    @Test
    fun searchJoinsBothServices() {
        assertEquals(listOf("Station", "Radio"), titles(ListSource.Kind.LIVE))
        assertEquals(setOf("live_search|x|", "music_search_videos|x|"), bridge.asked.toSet())
        bridge.stations = "nada"
        assertEquals("one of them is enough", listOf("Radio"), titles(ListSource.Kind.LIVE))
        bridge.asked.clear()
        load(ListSource.Kind.LIVE, "x", "CUR")
        assertEquals(listOf("live_search|x|CUR"), bridge.asked)
        bridge.others = "nada"
        assertFalse(load(ListSource.Kind.LIVE).ok)
    }

    @Test
    fun eachPageHasAnotherSubject() {
        val subjects = InterfaceText.LIVE_SUBJECTS
        assertEquals("1", load(ListSource.Kind.LIVE, "").nextCursor)
        bridge.asked.clear()
        assertEquals("2", load(ListSource.Kind.LIVE, "", "1").nextCursor)
        assertEquals(
            setOf("live_search|${subjects[1].first}|", "music_search_videos|${subjects[1].second}|"), bridge.asked.toSet()
        )
        val last = load(ListSource.Kind.LIVE, "", "${subjects.lastIndex}")
        assertTrue(last.ok && !last.hasMore && last.nextCursor.isEmpty())
    }

    @Test
    fun audienceMeansLive() {
        listOf("Marília Mendonça • 45 assistindo", "A • 2,5 mil assistindo", "B • 1.294 watching")
            .forEach { assertTrue(it, LiveCatalog.hasAudience(it)) }
        listOf("A • 35 visualizações", "Assistindo", "A • 3:20", "")
            .forEach { assertFalse(it, LiveCatalog.hasAudience(it)) }
        assertTrue(FeedParser.parseFeedPage(page(item("a", "x", false, "A • 45 assistindo"))).items.single().live)
    }
}
