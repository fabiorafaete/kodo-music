package com.youtubelite.app

import com.youtubelite.app.data.ItemKind
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.NativeGateway
import com.youtubelite.app.data.RulesCache
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.TrackDuration
import com.youtubelite.app.ui.GestureSupport
import com.youtubelite.app.ui.SwipeTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class NativeGatewayTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun oldRulesAreDroppedOnlyWhenTheAppChanges() {
        val rules = File(tmp.root, "rules.json").apply { writeText("old") }
        RulesCache.dropIfAppChanged(tmp.root, 4)
        assertFalse(rules.exists())
        rules.writeText("downloaded later")
        RulesCache.dropIfAppChanged(tmp.root, 4)
        assertTrue(rules.exists())
        RulesCache.dropIfAppChanged(tmp.root, 5)
        assertFalse(rules.exists())
    }

    @Test
    fun missingLibraryBecomesAnErrorCode() {
        val repo = MediaRepository(NativeGateway()) // there is no libvideourl here
        assertFalse(NativeGateway().init("x", "pt-BR"))
        assertEquals(NativeError.INTERNAL, repo.extractDirectUrl("https://x").errorCode)
        assertFalse(repo.searchMusic("a").ok)
        assertFalse(repo.getSessionStatus().connected)
        assertEquals("", repo.getCookies())
    }

    @Test
    fun delayAndExceptionNeitherBlockNorCrash() {
        val slow = object : FakeBridge() {
            override fun extractVideoUrl(url: String): String { Thread.sleep(3_000); return "{}" }
            override fun ytLike(videoId: String, action: String): String = error("broke")
        }
        val repo = MediaRepository(NativeGateway(slow, NativeGateway.Limits(extractMs = 50)))
        val t = System.currentTimeMillis()
        val res = repo.extractDirectUrl("https://x")
        assertEquals(NativeError.NETWORK_TIMEOUT, res.errorCode)
        assertTrue(System.currentTimeMillis() - t < 1_500)
        assertFalse(repo.likeTrack("dQw4w9WgXcQ").ok)
        assertTrue(repo.searchMusic("a").ok)
    }

    /** Answers each request, in order, after its delay. */
    private class Answers(private vararg val answers: Pair<Long, String>) : FakeBridge() {
        val asked = AtomicInteger()
        override fun extractVideoUrl(url: String): String {
            val (delay, answer) = answers[asked.getAndIncrement()]
            Thread.sleep(delay)
            return answer
        }
    }

    @Test
    fun answerThatDoesNotComeIsAskedOnceMore() {
        val ok = """{"ok":true}"""
        val bad = """{"ok":false,"errorCode":4}"""
        fun ask(b: Answers) = NativeGateway(b, NativeGateway.Limits(extractMs = 1_500, askAgainMs = 100)).extractVideoUrl("x")

        val stuck = Answers(5_000L to ok, 0L to ok)
        val start = System.currentTimeMillis()
        assertEquals(ok, ask(stuck))
        assertTrue("does not wait for the first", System.currentTimeMillis() - start < 1_000)

        val quick = Answers(0L to bad)
        assertEquals("a failure is an answer", bad, ask(quick))
        assertEquals(1, quick.asked.get())

        assertEquals("only slow, and the second one failed", ok, ask(Answers(400L to ok, 0L to bad)))
        assertEquals("both failed", bad, ask(Answers(200L to bad, 0L to bad)))
    }

    /** Two pages of official songs and then YouTube, each answer with the title of what was asked. */
    private class Catalog(private val officialPages: Int, private val error: Int = 0) : FakeBridge() {
        val asked = mutableListOf<String>()
        override fun searchVideos(platform: String, query: String, limit: Int, cursor: String): String {
            asked += "$platform $cursor".trim()
            if (platform == "youtube") return page("copy", more = true, next = "Y2")
            if (error != 0) return """{"ok":false,"errorCode":$error}"""
            val number = if (cursor.isEmpty()) 1 else cursor.drop(1).toInt()
            return if (number > officialPages) """{"ok":true,"items":[]}"""
            else page("official $number", more = number < officialPages, next = "M${number + 1}")
        }
        override fun ytFeedQuery(feed: String, query: String, cursor: String) = """{"ok":false,"errorCode":$error}"""
        private fun page(title: String, more: Boolean, next: String) = """{"ok":true,"hasMore":$more,"nextCursor":"$next",
            "items":[{"title":"$title","url":"https://music.youtube.com/watch?v=dQw4w9WgXcQ"}]}"""
    }

    private fun MediaRepository.all(cursor: String = "") = loadPage(ListSource(ListSource.Kind.SEARCH_ALL, "rock"), cursor)

    @Test
    fun officialSongsComeFirstAndTheOthersLast() {
        val bridge = Catalog(officialPages = 2)
        val repo = MediaRepository(bridge)
        val titles = mutableListOf<String>()
        var cursor = ""
        repeat(4) {
            val page = repo.all(cursor)
            titles += page.items.single().title
            assertTrue(page.ok && page.hasMore)
            cursor = page.nextCursor
        }
        assertEquals(listOf("official 1", "official 2", "copy", "copy"), titles)
        assertEquals(listOf("youtube_music", "youtube_music M2", "youtube", "youtube Y2"), bridge.asked)
    }

    @Test
    fun whatIsNotInTheCatalogComesFromYouTubeAtOnce() {
        assertEquals("copy", MediaRepository(Catalog(officialPages = 0)).all().items.single().title)
        assertEquals("the catalog broke", "copy", MediaRepository(Catalog(1, error = 15)).all().items.single().title)
        val offline = Catalog(1, error = NativeError.NETWORK_TIMEOUT)
        assertFalse(MediaRepository(offline).all().ok)
        assertEquals("without network nobody else is asked", listOf("youtube_music"), offline.asked)
    }

    @Test
    fun listKinds() {
        fun kind(browse: String) = TrackItem("", "t", "", isPlaylist = true, browseId = browse).kind
        assertEquals(listOf(ItemKind.PLAYLIST, ItemKind.ALBUM, ItemKind.ARTIST), listOf("VLPL1", "MPREb_x", "UCabc").map(::kind))
    }

    @Test
    fun measuredDurationBeatsTheListedOne() {
        assertEquals(213_089L, TrackDuration.resolve(213_089, "9:99"))
        assertEquals(213_000L, TrackDuration.resolve(0, "3:33"))
        assertEquals(3_723_000L, TrackDuration.parse("1:02:03"))
        assertEquals(0L, TrackDuration.parse("ao vivo"))
    }

    @Test
    fun dragWorksWithOneOrTwoFingers() {
        val s = SwipeTracker(40f)
        s.start(100f, 100f)
        assertNull(s.move(100f, 80f))
        assertEquals(SwipeTracker.Swipe.NEXT, s.move(100f, 50f))
        assertNull(s.move(100f, 0f)) // one track per gesture
        s.start(100f, 100f)
        assertEquals(SwipeTracker.Swipe.PREVIOUS, s.move(100f, 150f))
        s.start(100f, 100f)
        assertEquals(SwipeTracker.Swipe.PREVIOUS, s.move(160f, 110f))
        s.start(100f, 100f)
        s.skipNextDistance() // the second finger landed far away: the center jumped, but nobody dragged
        assertNull(s.move(300f, 300f))
        assertEquals(SwipeTracker.Swipe.NEXT, s.move(300f, 240f))
    }

    @Test
    fun gestureAreaAppearsWhereTwoFingersMayFail() {
        listOf("realme", "OPPO", "OnePlus ").forEach { assertTrue(it, GestureSupport.needsPad(it, screenReader = false)) }
        listOf("samsung", "motorola", "Xiaomi", "").forEach {
            assertFalse("two fingers are enough", GestureSupport.needsPad(it, screenReader = false))
            assertTrue("with a screen reader, on any phone", GestureSupport.needsPad(it, screenReader = true))
        }
    }
}
