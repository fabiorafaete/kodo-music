package com.youtubelite.app

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.datasource.DataSpec
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.data.TrackJson
import com.youtubelite.app.player.HlsStreamException
import com.youtubelite.app.player.LivePlayback
import com.youtubelite.app.player.StreamResolver
import com.youtubelite.app.player.StreamUnavailableException
import com.youtubelite.app.player.TrackMediaItems
import com.youtubelite.app.player.VideoCache
import com.youtubelite.app.player.createMusicPlayer
import com.youtubelite.app.player.trackSource
import com.youtubelite.app.text.InterfaceText
import com.youtubelite.app.player.playbackReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LivePlaybackTest {
    private val song = TrackItem("abcdefghijk", "Rádio", "https://y/watch?v=abcdefghijk", "", "Canal")
    private val radio = song.copy(live = true)

    /** Writes down the commands it receives. A default position is the present moment of a broadcast. */
    private class FakePlayer(private val item: MediaItem) : SimpleBasePlayer(Looper.getMainLooper()) {
        val commands = mutableListOf<String>()
        private var wants = true
        private var playback = STATE_READY

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("a").setMediaItem(item).build()))
            .setPlayWhenReady(wants, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playback).build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = done { wants = playWhenReady }
        override fun handleStop(): ListenableFuture<*> = done { playback = STATE_IDLE; commands += "stop" }
        override fun handlePrepare(): ListenableFuture<*> = done { playback = STATE_BUFFERING; commands += "prepare" }
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> =
            done { commands += if (positionMs == C.TIME_UNSET) "present" else "at $positionMs" }

        private fun done(action: () -> Unit): ListenableFuture<*> = Futures.immediateVoidFuture().also { action() }
    }

    private var clock = 0L
    private val refused = mutableListOf<Uri>()

    private fun start(track: TrackItem): Pair<FakePlayer, LivePlayback> {
        val player = FakePlayer(TrackMediaItems.toMediaItem(track))
        val live = LivePlayback(player, CoroutineScope(Dispatchers.Main.immediate), { refused += it }, { clock })
        player.addListener(live)
        return player to live
    }

    private fun pauseFor(player: Player, ms: Long) {
        player.pause()
        idle()
        clock += ms
        player.play()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun failure(cause: Throwable, code: Int = PlaybackException.ERROR_CODE_IO_UNSPECIFIED) =
        PlaybackException("x", cause, code)

    @Test
    fun playAfterAPauseGoesToThePresent() {
        val (player, _) = start(radio)
        pauseFor(player, 5_000)
        assertEquals(listOf("present"), player.commands)
        player.commands.clear()
        pauseFor(player, 8 * 3_600_000)
        assertEquals("the address may have expired", listOf("stop", "present", "prepare"), player.commands)
    }

    @Test
    fun pausedSongIsLeftAlone() {
        val (player, live) = start(song)
        pauseFor(player, 3_600_000)
        assertFalse(live.recover(failure(IOException())))
        assertTrue(player.commands.toString(), player.commands.isEmpty())
    }

    @Test
    fun failuresReopenTheBroadcastAndEventuallyGiveUp() {
        val (player, live) = start(radio)
        assertTrue(live.recover(failure(IOException(), PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW)))
        assertEquals(listOf("stop", "present", "prepare"), player.commands)
        assertTrue((1..5).all { live.recover(failure(IOException())) })
        assertFalse(live.recover(failure(IOException())))
        val refusal = StreamUnavailableException(NativeError.LOGIN_REQUIRED, "")
        assertTrue("the same station is tried again", start(radio).second.recover(failure(refusal)))
        val ended = StreamUnavailableException(NativeError.NO_MEDIA, "")
        assertFalse("nothing to go back to", start(radio).second.recover(failure(ended)))
    }

    @Test
    fun errorWhilePausedDoesNotChangeTheStation() {
        val (player, live) = start(radio)
        player.pause()
        idle()
        assertTrue(live.recover(failure(IOException())))
        assertTrue(player.commands.isEmpty())
    }

    /** The real player, with a broadcast that keeps the last hour, as many of YouTube do. */
    private fun openFromServer(live: Boolean, check: (Player) -> Unit) {
        val segments = (1..720).joinToString("\n") { "#EXTINF:5.0,\nseg$it.ts" }
        val list = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXT-X-MEDIA-SEQUENCE:1\n$segments\n".toByteArray()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { client ->
                    val lines = client.getInputStream().bufferedReader()
                    val found = ".m3u8" in lines.readLine()
                    while (lines.readLine().isNotEmpty()) Unit
                    val body = if (found) list else ByteArray(0)
                    val head = "HTTP/1.1 ${if (found) 200 else 503} X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().write(head.toByteArray() + body)
                }
            }
        }
        val answer = ExtractResult(true, "", "http://127.0.0.1:${server.localPort}/a.m3u8", false, emptyMap(), "", 0, "")
        val resolver = StreamResolver({ null }, { answer })
        val player = createMusicPlayer(YoutubeLiteApp.instance, resolver, trackSource(YoutubeLiteApp.instance, resolver),
            VideoCache(YoutubeLiteApp.instance), autoNext = true)
        try {
            player.setMediaItem(TrackMediaItems.toMediaItem(radio), if (live) C.TIME_UNSET else 0L)
            player.prepare()
            val limit = System.currentTimeMillis() + 10_000
            while (!player.isCurrentMediaItemLive && System.currentTimeMillis() < limit) {
                Thread.sleep(10)
                idle()
            }
            check(player)
        } finally {
            player.release()
            server.close()
        }
    }

    @Test
    fun aBroadcastStartsAtThePresentAndNotAnHourAgo() {
        openFromServer(live = true) {
            assertTrue("started at ${it.currentPosition}", it.currentPosition in 3_570_000..3_600_000)
            it.seekTo(0L)
            it.seekToDefaultPosition()
            assertTrue("came back to ${it.currentPosition}", it.currentPosition in 3_570_000..3_600_000)
        }
        openFromServer(live = false) { assertEquals("the beginning is an hour ago", 0L, it.currentPosition) }
    }

    @Test
    fun theReasonSaysWhatThePersonCanDo() {
        fun reason(cause: Throwable) = playbackReason(PlaybackException.fromBundle(failure(cause).toBundle()))
        assertEquals(InterfaceText.LOGIN_REQUIRED, reason(StreamUnavailableException(10, InterfaceText.LOGIN_REQUIRED)))
        assertEquals("technical", InterfaceText.CANNOT_PLAY, reason(IOException("Response code: 403")))
        assertEquals(InterfaceText.CANNOT_PLAY, reason(IOException()))
    }

    private fun resolve(track: TrackItem, address: String): DataSpec {
        val answer = ExtractResult(true, "", address, false, emptyMap(), "", 0, "")
        return StreamResolver({ null }, { answer })
            .resolveDataSpec(DataSpec(TrackMediaItems.toMediaItem(track).localConfiguration!!.uri))
    }

    @Test
    fun addressOfABroadcast() {
        val hls = "https://m/api/manifest/hls_playlist/x"
        assertEquals(hls, resolve(radio, hls).uri.toString())
        assertThrows(HlsStreamException::class.java) { resolve(song, hls) }
        val ended = assertThrows(StreamUnavailableException::class.java) { resolve(radio, "https://m/audio.webm") }
        assertEquals(NativeError.NO_MEDIA, ended.code)
    }

    @Test
    fun beingLiveSurvivesTheQueueAndTheFile() {
        val item = TrackMediaItems.toMediaItem(radio)
        assertEquals(radio, TrackMediaItems.toTrack(item))
        assertEquals(item.localConfiguration, TrackMediaItems.restoreUri(item).localConfiguration)
        assertEquals(item.localConfiguration, TrackMediaItems.asLive(TrackMediaItems.toMediaItem(song)).localConfiguration)
        assertFalse(TrackMediaItems.isLive(TrackMediaItems.toMediaItem(song)))
        assertEquals(radio, TrackJson.decode(TrackJson.encode(radio)))
        assertFalse("songs saved by older versions", TrackJson.encode(song).has("live"))
    }
}
