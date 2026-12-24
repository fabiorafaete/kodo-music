package com.youtubelite.app

import com.youtubelite.app.data.ItemKind
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.NativeGateway
import com.youtubelite.app.data.RulesCache
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.TrackDuration
import com.youtubelite.app.player.VolumeTapDetector
import com.youtubelite.app.player.VolumeTapDetector.Action
import com.youtubelite.app.settings.AppSettings
import com.youtubelite.app.settings.GestureMode
import com.youtubelite.app.ui.SwipeTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    @Test
    fun searchShowsSongsAndPlaylistsTogether() {
        val page = MediaRepository(FakeBridge()).loadPage(ListSource(ListSource.Kind.SEARCH_ALL, "rock"), "")
        assertEquals(listOf(ItemKind.MUSIC, ItemKind.MUSIC, ItemKind.PLAYLIST), page.items.map { it.kind })
        assertEquals("NEXT_CUR_2", page.nextCursor)
    }

    @Test
    fun brokenSearchFallsBackToYouTubeMusic() {
        val bridge = object : FakeBridge() {
            override fun searchVideos(platform: String, query: String, limit: Int, cursor: String) =
                """{"ok":false,"errorCode":15,"errorDetail":"x"}"""
            override fun ytFeedQuery(feed: String, query: String, cursor: String) =
                if (feed != "music_search") """{"ok":false,"errorCode":2}"""
                else """{"ok":true,"data":{"hasMore":true,"nextCursor":"M","items":[{"type":"music","id":"M4uG1MmZVl0",
                    "title":"Tempo Perdido","channel":"Legião Urbana • Dois • 5:03","url":"https://music.youtube.com/watch?v=M4uG1MmZVl0"}]}}"""
        }
        val page = MediaRepository(bridge).searchAll("legiao")
        val song = page.items.single()
        assertTrue(page.ok && !page.hasMore) // the cursor belongs to another service
        assertEquals("Legião Urbana • Dois" to "5:03", song.channel to song.duration)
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
    fun doubleVolumePressSkipsOneTrack() {
        val d = VolumeTapDetector()
        assertEquals(Action.VOLUME, d.onTap(1, 1_000))
        assertEquals(Action.SKIP, d.onTap(1, 1_300))
        assertEquals(Action.NONE, d.onTap(1, 1_350))
        assertEquals(Action.VOLUME, d.onTap(1, 3_000))
        assertEquals(Action.VOLUME, d.onTap(-1, 3_100)) // a change of direction is not a double press
        assertEquals(Action.SKIP, d.onTap(-1, 3_300))
    }

    @Test
    fun dragWorksWithOneOrTwoFingers() {
        val s = SwipeTracker(40f)
        s.start(100f, 100f)
        assertNull(s.move(100f, 120f))
        assertEquals(SwipeTracker.Swipe.NEXT, s.move(100f, 150f))
        assertNull(s.move(100f, 300f)) // one track per gesture
        s.start(100f, 100f)
        assertEquals(SwipeTracker.Swipe.PREVIOUS, s.move(160f, 110f))
        s.start(100f, 100f)
        s.skipNextDistance() // the second finger landed far away: the center jumped, but nobody dragged
        assertNull(s.move(300f, 300f))
        assertEquals(SwipeTracker.Swipe.PREVIOUS, s.move(300f, 240f))
    }

    @Test
    fun realmeStartsWithTheCompatibleGesture() {
        assertEquals(GestureMode.PLAYER, AppSettings.defaultGestureMode("realme"))
        assertEquals(GestureMode.SYSTEM, AppSettings.defaultGestureMode("samsung"))
    }
}
