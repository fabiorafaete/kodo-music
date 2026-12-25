package com.youtubelite.app

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.QueueSnapshot
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.LiveRules
import com.youtubelite.app.player.RetryRules
import com.youtubelite.app.player.SoundChoice
import com.youtubelite.app.ui.Pager
import com.youtubelite.app.text.SpokenTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRulesTest {
    @Test
    fun clearerSoundIsUsedUntilTheServerRefusesIt() {
        fun use(before: Boolean?, available: Boolean = true, fromStart: Boolean = true, refused: Boolean = false) =
            SoundChoice.useHigh(before, available, fromStart, refused)
        assertTrue(use(null))
        assertFalse("the song does not have it", use(null, available = false))
        assertFalse(use(true, refused = true))
        assertFalse("the usual file stays until the end", use(false))
        assertFalse(use(false, fromStart = false))
        assertTrue("the middle of a song comes from the same file", use(true, fromStart = false, refused = true))
    }

    private val source = ListSource(ListSource.Kind.SEARCH, "rock")
    private fun track(n: Int) = TrackItem("id$n", "T$n", "https://x/$n", "1:00", "C", thumbnail = "https://t/$n")

    @Test
    fun savedQueueComesBackTheSame() {
        val q = QueueSnapshot(listOf(track(1), track(2)), 1, 42_000, source, "CUR")
        assertEquals(q, QueueSnapshot.fromJson(q.toJson()))
        val semOrigem = q.copy(source = null, nextCursor = "")
        assertEquals(semOrigem, QueueSnapshot.fromJson(semOrigem.toJson()))
    }

    @Test
    fun brokenOrEmptyQueueIsIgnored() {
        assertNull(QueueSnapshot.fromJson("nada"))
        assertNull(QueueSnapshot.fromJson(QueueSnapshot(emptyList(), 0, 0).toJson()))
        assertEquals(0, QueueSnapshot.fromJson(QueueSnapshot(listOf(track(1)), 9, -5).toJson())!!.index)
    }

    @Test
    fun broadcastsSavedByOlderVersionsLeaveTheQueue() {
        val old = track(2).copy(channel = "Ana • 45 assistindo")
        fun reopened(index: Int, vararg tracks: TrackItem) =
            QueueSnapshot.fromJson(QueueSnapshot(tracks.toList(), index, 9_000).toJson())!!.withoutLive()
        val onSong = reopened(2, track(1), old, track(3))!!
        assertEquals(listOf("T1", "T3") to 1, onSong.tracks.map { it.title } to onSong.index)
        assertEquals(9_000, onSong.positionMs)
        val onLive = reopened(1, track(1), old)!!
        assertEquals("the moment was of the broadcast", 0 to 0L, onLive.index to onLive.positionMs)
        assertNull(reopened(0, old))
    }

    @Test
    fun pagesGoForwardAndBack() {
        val p1 = Pager(source).loaded("B")
        assertNull(p1.previous())
        val p2 = p1.next()!!.loaded("C")
        val p3 = p2.next()!!.loaded("")
        assertEquals("C", p3.cursor)
        assertNull(p3.next())
        assertEquals("B", p3.previous()!!.cursor)
        assertEquals("", p2.previous()!!.cursor)
        assertFalse(p2.previous()!!.hasPrevious)
        assertEquals("B", p1.nextCursor) // a failure does not change the current page
    }

    @Test
    fun offlineWaitsLongerAndEventuallyGivesUp() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 15000L, 15000L), (1..6).map { RetryRules.networkDelayMs(it) })
        assertNull(RetryRules.networkDelayMs(RetryRules.MAX_NETWORK_RETRIES + 1))
        assertNull(RetryRules.refusalDelayMs(RetryRules.MAX_REFUSALS + 1))
    }

    @Test
    fun retryAsksForAnotherSource() {
        assertEquals("https://y/watch?v=1&ytl_alt=2", RetryRules.retryUrl("https://y/watch?v=1", 2))
        assertEquals("https://y/abc?ytl_alt=9", RetryRules.retryUrl("https://y/abc", 40))
        assertTrue(RetryRules.isRefusal(403) && !RetryRules.isRefusal(500))
        assertTrue(RetryRules.isHls("https://m/api/manifest/hls_variant/x") && !RetryRules.isHls("https://a/v?x=.m3u8"))
    }

    @Test
    fun liveReturnsToThePresent() {
        assertEquals(LiveRules.Return.JUMP, LiveRules.afterPause(5_000))
        assertEquals(LiveRules.Return.REOPEN, LiveRules.afterPause(60_000))
        assertTrue(LiveRules.isLate(1_000, 60_000) && !LiveRules.isLate(50_000, 60_000))
        assertEquals(1_000L, LiveRules.reopenDelayMs(1))
        assertTrue(LiveRules.hasEnded(NativeError.NO_MEDIA))
        assertFalse("refused for a moment", LiveRules.hasEnded(NativeError.LOGIN_REQUIRED) || LiveRules.hasEnded(NativeError.LIVE))
        assertTrue(LiveRules.reopenDelayMs(3)!! > LiveRules.reopenDelayMs(2)!!)
        assertNull(LiveRules.reopenDelayMs(6))
    }

    @Test
    fun timeOnScreen() {
        assertEquals("0:05", SpokenTime.clock(5_900))
        assertEquals("3:57", SpokenTime.clock(237_000))
        assertEquals("1:01:01", SpokenTime.clock(3_661_000))
        assertEquals("0:00", SpokenTime.clock(-1))
    }
}
