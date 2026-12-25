package com.youtubelite.app.voice

import android.content.Context
import android.media.AudioManager
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.player.PlayerConnection
import com.youtubelite.app.text.InterfaceText
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The assistant moves the same player as the screen, by the same way. */
class AppMusic(private val app: YoutubeLiteApp, private val player: PlayerConnection) : MusicControl {
    override val tracks: List<TrackItem> get() = player.tracks
    override val index: Int get() = player.index
    override val source: ListSource? get() = app.queueStore.load()?.source
    override val positionMs: Long get() = player.timeline.positionMs
    override fun play(found: Found) = player.play(found.tracks, found.index, found.source, found.nextCursor)
    override fun continueWith(found: Found) = player.continueWith(found.tracks, found.source, found.nextCursor)
    override fun playItem(index: Int) = player.playItem(index)
    override fun next() = player.next()
    override fun previous() = player.previous()
    override fun pause() = player.pause()
    override fun resume() = player.resume()
    override fun stop() = player.stop()
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun setShuffle(on: Boolean) = player.setShuffle(on)
}

class AppPhone(
    private val app: YoutubeLiteApp, private val player: PlayerConnection, private val turnOff: () -> Unit
) : PhoneControl {
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val loudest get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    override var volume: Int
        get() = if (player.inTv) player.volume.first else audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / loudest
        set(percent) {
            if (player.inTv) return player.setVolume(percent)
            // At least one step, or "mais alto" would do nothing in phones with few steps.
            val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val wanted = (percent * loudest / 100.0).roundToInt()
            val step = if (wanted == now) (percent - volume).coerceIn(-1, 1) else 0
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (wanted + step).coerceIn(0, loudest), 0)
            } catch (_: SecurityException) {
                // "Do not disturb" does not let apps change it.
            }
        }

    override val connected: Boolean get() = app.session.isConnected

    override suspend fun like(track: TrackItem): String {
        if (!connected) return InterfaceText.CONNECT_TO_LIKE
        if (!track.hasVideoId) return InterfaceText.NO_VALID_SONG
        val result = withContext(Dispatchers.IO) { app.repo.likeTrack(track.id) }
        return when {
            !result.ok -> result.error.ifBlank { InterfaceText.LOAD_FAILED }
            track.video -> InterfaceText.VIDEO_LIKED
            else -> InterfaceText.LIKED
        }
    }

    override suspend fun download(track: TrackItem): String {
        val song = track.copy(video = false) // of a video, the sound is kept
        if (!song.canDownload) return InterfaceText.LIVE_NOT_DOWNLOADABLE
        val queued = suspendCancellableCoroutine { waiting ->
            app.download(listOf(song), playlist = null) { if (waiting.isActive) waiting.resume(it) }
        }
        return if (queued > 0) InterfaceText.DOWNLOAD_STARTED else InterfaceText.ALREADY_DOWNLOADED
    }

    override fun turnAssistantOff() = turnOff()
}

class LibraryCatalog(private val library: DownloadLibrary) : PhoneCatalog {
    override fun songs(): List<DownloadLibrary.Place> = library.everySong()
    override fun playlists(): List<TrackItem> = library.page(ListSource(ListSource.Kind.DOWNLOADED)).items
}
