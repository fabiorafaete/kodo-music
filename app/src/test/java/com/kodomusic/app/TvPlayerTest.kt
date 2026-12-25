package com.kodomusic.app

import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import com.kodomusic.app.data.ExtractResult
import com.kodomusic.app.data.NativeError
import com.kodomusic.app.data.TrackItem
import com.kodomusic.app.data.VideoStream
import com.kodomusic.app.player.NoPictureException
import com.kodomusic.app.player.StreamResolver
import com.kodomusic.app.player.StreamUnavailableException
import com.kodomusic.app.player.TrackMediaItems
import com.kodomusic.app.player.TvFiles
import com.kodomusic.app.player.TvPlayer
import com.kodomusic.app.tv.TvCast
import com.kodomusic.app.tv.TvLink
import com.kodomusic.app.tv.TvStatus
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the notification, the buttons and the assistant see and move while a video is in a TV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvPlayerTest {
    private val orders = mutableListOf<String>()
    private var status = TvStatus(TvStatus.State.PLAYING, 0, 0)
    private val link = object : TvLink {
        override fun load(address: String, title: String, type: String, size: Long, durationMs: Long) { orders += "load $address" }
        override fun play() { orders += "play" }
        override fun pause() { orders += "pause" }
        override fun stop() { orders += "stop" }
        override fun seek(positionMs: Long) { orders += "seek $positionMs" }
        override fun status() = status
        override fun volume() = 20
        override fun setVolume(volume: Int) { orders += "volume $volume" }
    }
    private val phone = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build().apply {
        setMediaItems(listOf("aaaaaaaaaaa", "bbbbbbbbbbb").map {
            TrackMediaItems.toMediaItem(TrackItem(id = it, title = it, url = "https://youtu.be/$it", duration = "1:00"))
        })
    }
    private lateinit var player: TvPlayer
    private val cast: TvCast = TvCast(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), object : TvCast.Events {
        override fun prepare(id: String) = TvCast.Prepared("http://h/$id.mp4", id, 1, 60_000)
        override fun onChange() = player.refresh()
        override fun onUnavailable(failure: Exception) = Unit
        override fun onEnded() = Unit
        override fun onLeft(positionMs: Long, failure: Throwable?) = Unit
    }, Dispatchers.Main) { android.os.SystemClock.uptimeMillis() }

    init {
        player = TvPlayer(phone, cast) { cast.stop() }
    }

    private fun pass(ms: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun start() {
        cast.start(link, "Sala")
        cast.load("a", 5_000, playing = true)
        pass(200)
    }

    private fun answer(video: String, audio: String = "", muxed: Boolean = true) =
        ExtractResult(true, video, audio, muxed, mapOf("User-Agent" to "Test/1"), "", 0, "", durationSec = 60)

    @Test
    fun oneFileWithPictureAndSoundServes() {
        val url = "https://r1/videoplayback?itag=18&dur=61.5"
        assertEquals(url, TvFiles.whole(answer(url)))
        assertEquals(61_500, TvFiles.durationMs(answer(url)))
        assertEquals(60_000, TvFiles.durationMs(answer("https://r1/v")))
        assertNull("a broadcast", TvFiles.whole(answer("https://r1/a.m3u8")))
        assertNull("no sound in it", TvFiles.whole(answer(url, "https://r1/sound", muxed = false)))
        assertNull(TvFiles.whole(answer("")))
        // The same address that the TV asks for, piece by piece.
        val resolver = StreamResolver({ null }, { answer(url) })
        val asked = DataSpec(TrackMediaItems.fileUri("https://youtu.be/aaaaaaaaaaa", TvFiles.WHOLE), 10, 20)
            .withAdditionalHeaders(mapOf("Range" to "bytes=1-2,5-6"))
        val sent = resolver.resolveDataSpec(asked)
        assertEquals(url, sent.uri.toString())
        assertEquals(10L to 20L, sent.position to sent.length)
        assertEquals(mapOf("Range" to "bytes=1-2,5-6", "User-Agent" to "Test/1"), sent.httpRequestHeaders)
    }

    @Test
    fun onlyTheVideoItselfIsSaidNotToServe() {
        assertTrue(TvFiles.neverOpens(NoPictureException()))
        assertTrue(TvFiles.neverOpens(StreamUnavailableException(NativeError.NO_MEDIA, "")))
        assertFalse(TvFiles.neverOpens(StreamUnavailableException(NativeError.NETWORK_TIMEOUT, "")))
        assertFalse("a lost connection", TvFiles.neverOpens(IOException("cut")))
    }

    @After fun close() = phone.release()

    @Test
    fun showsWhatTheTvIsDoing() {
        assertEquals("in the phone it is the same player", Player.STATE_IDLE, player.playbackState)
        start()
        assertTrue(player.isPlaying)
        assertEquals(60_000, player.duration)
        assertTrue(player.isCurrentMediaItemSeekable)
        assertTrue(player.currentPosition in 5_000..5_300)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
        assertEquals(20 to 100, player.deviceVolume to player.deviceInfo.maxVolume)
        assertEquals("the queue is the one of the phone", 2, player.mediaItemCount)
        status = TvStatus(TvStatus.State.PAUSED, 30_000, 60_000)
        pass(3_000)
        assertEquals("paused with the control of the TV", false to 30_000L, player.isPlaying to player.currentPosition)
        assertFalse("the phone stays silent", phone.playWhenReady)
    }

    /** It says so for a moment after being stopped in the middle of a download, as when a broadcast goes to the TV. */
    @Test
    fun phoneStoppedWhileLoadingDoesNotCloseTheApp() {
        val stopping = object : ForwardingPlayer(phone) { override fun isLoading() = true }
        assertEquals(Player.STATE_IDLE, stopping.playbackState)
        val before = TvPlayer(stopping, cast) {}
        assertEquals(Player.STATE_IDLE, before.playbackState)
        assertFalse(before.isLoading)
        cast.start(link, "Sala")
        before.refresh()
        assertEquals(Player.STATE_BUFFERING, before.playbackState)
    }

    @Test
    fun ordersGoToTheTv() {
        start()
        orders.clear()
        player.pause()
        player.seekTo(40_000)
        player.setDeviceVolume(35, 0)
        player.increaseDeviceVolume(0)
        pass(400)
        assertEquals(listOf("pause", "volume 35", "volume 37", "seek 40000"), orders)
        player.seekToNextMediaItem()
        assertEquals("the queue moves, and the service sends the video", 1, phone.currentMediaItemIndex)
        player.stop()
        pass(10)
        assertNull(cast.state)
        assertEquals("stop", orders.last())
    }

    @Test
    fun filesThatEveryTvOpens() {
        fun file(itag: Int, mime: String, codecs: String, height: Int) =
            VideoStream(itag, mime, codecs, 1, height * 16 / 9, height, 30, "0-9", "10-99", "https://x")
        val all = listOf(
            file(134, "video/mp4", "avc1.4d401e", 360), file(136, "video/mp4", "avc1.4d401f", 720),
            file(137, "video/mp4", "avc1.640028", 1080), file(248, "video/webm", "vp9", 1080),
            file(251, "audio/webm", "opus", 0), file(140, "audio/mp4", "mp4a.40.2", 0)
        )
        fun chosen(wanted: Int) = TvFiles.choose(all, wanted)?.let { it.first.itag to it.second.itag }
        assertEquals(136 to 140, chosen(0))
        assertEquals(137 to 140, chosen(1080))
        assertEquals(134 to 140, chosen(480))
        assertNull("only sound", TvFiles.choose(all.filterNot { it.isPicture }, 0))
        assertNull("no sound that the TV knows", TvFiles.choose(all.filter { it.itag != 140 }, 0))
        assertEquals(741L to 1200L, TvFiles.range("741-1200"))
        assertThrows(IOException::class.java) { TvFiles.range("x") }
    }
}
