package com.youtubelite.app

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.QueueSnapshot
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.PlayQueue
import com.youtubelite.app.player.QueueStore
import com.youtubelite.app.player.ResumeRules
import com.youtubelite.app.player.TrackMediaItems
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayQueueTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = QueueStore(YoutubeLiteApp.instance)
    private val source = ListSource(ListSource.Kind.SEARCH, "rock")
    private lateinit var player: ExoPlayer
    private lateinit var queue: PlayQueue

    private fun track(n: Int) = TrackItem("abcdefghi%02d".format(n), "T$n", "https://x/$n", "3:00", "A")

    @Before
    fun prepare() {
        player = ExoPlayer.Builder(YoutubeLiteApp.instance).build()
        queue = PlayQueue(player, store, scope) { _, _ -> SearchPage(true, listOf(track(3), track(4)), false, "") }
    }

    @After
    fun end() {
        scope.cancel()
        player.release()
    }

    private val now get() = player.currentMediaItemIndex to player.currentPosition

    @Test
    fun pausedSongContinuesOnlyWhileItIsTheCurrentOne() {
        store.save(QueueSnapshot(listOf(track(1), track(2), track(3)), 1, 90_000, source))
        queue.restore()
        assertEquals("play continues from where it stopped", 1 to 90_000L, now)
        player.seekToPreviousMediaItem()
        assertEquals(0 to 0L, now)
        player.seekToNextMediaItem()
        assertEquals("arriving at it again starts from the beginning", 1 to 0L, now)
        queue.save()
        assertEquals(0L, store.load()!!.positionMs)
    }

    @Test
    fun appEndedWithoutWarningComesBackToTheSameMoment() {
        player.setMediaItems(listOf(track(1), track(2)).map(TrackMediaItems::toMediaItem), 1, 0L)
        queue.save()
        queue.saveMoment(70_000, 180_000)
        assertEquals(1 to 70_000L, store.load()!!.let { it.index to it.positionMs })
        queue.saveMoment(178_000, 180_000)
        assertEquals("it was over", 0L, store.load()!!.positionMs)
        queue.saveMoment(70_000, 180_000)
        player.seekToPreviousMediaItem()
        queue.save()
        assertEquals("a moment is only of its song", 0 to 0L, store.load()!!.let { it.index to it.positionMs })
        queue.saveMoment(20_000, 180_000)
        player.seekTo(50_000)
        queue.save()
        assertEquals("the newest one wins", 50_000L, store.load()!!.positionMs)
    }

    @Test
    fun videoIsStillAVideoInTheQueueAndInTheNextLaunch() {
        val tracks = listOf(track(1).copy(video = true), track(2))
        player.setMediaItems(tracks.map(TrackMediaItems::toMediaItem))
        assertEquals(tracks, (0..1).map { TrackMediaItems.toTrack(player.getMediaItemAt(it)) })
        queue.save()
        assertEquals(tracks, store.load()!!.tracks)
    }

    @Test
    fun errorsSayWhatDidNotOpen() {
        fun of(reason: String, video: Boolean) = InterfaceText.playbackError(reason, video)
        assertEquals("Não foi possível tocar esta música", of(InterfaceText.CANNOT_PLAY, video = false))
        assertEquals("Não foi possível abrir este vídeo", of(InterfaceText.CANNOT_PLAY, video = true))
        assertEquals("Vídeo indisponível", of(InterfaceText.SONG_UNAVAILABLE, video = true))
        assertEquals("the others serve both", InterfaceText.NO_CONNECTION, of(InterfaceText.NO_CONNECTION, video = true))
    }

    @Test
    fun closedPlayerDoesNotComeBack() {
        store.save(QueueSnapshot(listOf(track(1), track(2)), 1, 90_000, source, "NEXT"))
        queue.restore()
        queue.saveMoment(95_000, 180_000)
        queue.clear()
        assertEquals(0, player.mediaItemCount)
        assertFalse(store.hasQueue)
        queue.onTrackChanged() // what the service still does while it ends
        queue.saveMoment(99_000, 180_000)
        queue.save()
        assertFalse(store.hasQueue)
        assertEquals(null, queue.restore())
        player.setMediaItem(TrackMediaItems.toMediaItem(track(3)))
        queue.save()
        assertEquals("another song starts from its beginning", 0L, store.load()!!.positionMs)
    }

    @Test
    fun rulesOfTheStartingPoint() {
        assertEquals(90_000L, ResumeRules.positionToSave(90_000, 180_000))
        assertEquals("stopped at the end: from the beginning", 0L, ResumeRules.positionToSave(179_000, 180_000))
        assertEquals("length not known yet", 90_000L, ResumeRules.positionToSave(90_000, -1))
        assertTrue(ResumeRules.mustRestart(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, 60_000))
        assertTrue(ResumeRules.mustRestart(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 60_000))
        assertFalse("already at the start", ResumeRules.mustRestart(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, 40))
        assertFalse("restored or same song", ResumeRules.mustRestart(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, 60_000))
    }

    @Test
    fun broadcastsAreNotSavedAndKeepTheirOwnMoment() {
        val saved = QueueSnapshot(listOf(track(1)), 0, 90_000, source)
        store.save(saved)
        player.setMediaItem(TrackMediaItems.toMediaItem(track(5).copy(live = true)))
        queue.onTrackChanged()
        queue.save()
        assertEquals("the last songs come back", saved, store.load())
        assertFalse(ResumeRules.mustRestart(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 3_580_000, live = true))
    }

    @Test
    fun songsNeverGrowWithABroadcast() {
        queue = PlayQueue(player, store, scope) { _, _ ->
            SearchPage(true, listOf(track(3).copy(live = true), track(4)), false, "")
        }
        store.save(QueueSnapshot(listOf(track(1)), 0, 0, source, "NEXT"))
        queue.restore()
        queue.onTrackChanged()
        val limit = System.currentTimeMillis() + 3_000
        while (player.mediaItemCount < 2 && System.currentTimeMillis() < limit) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf("T1", "T4"), store.load()!!.tracks.map { it.title })
    }

    @Test
    fun queueGrowsNearTheEndWithoutRepeating() {
        store.save(QueueSnapshot(listOf(track(1), track(2), track(3)), 1, 0, source, "NEXT"))
        queue.restore()
        queue.onTrackChanged()
        val limit = System.currentTimeMillis() + 3_000
        while (player.mediaItemCount < 4 && System.currentTimeMillis() < limit) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf("T1", "T2", "T3", "T4"), store.load()!!.tracks.map { it.title })
        assertEquals("", store.load()!!.nextCursor)
    }
}
