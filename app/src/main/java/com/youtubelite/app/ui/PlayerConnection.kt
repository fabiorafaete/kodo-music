package com.youtubelite.app.ui

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.PlaybackService
import com.youtubelite.app.player.TrackDuration
import com.youtubelite.app.player.TrackMediaItems
import com.youtubelite.app.text.InterfaceText

data class NowPlaying(
    val track: TrackItem? = null,
    /** The person wants to listen: also true while the audio is still loading. */
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val error: String = ""
)

data class Timeline(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    /** False until the player measures the song: before that a seek would land in the wrong place. */
    val seekable: Boolean = false
)

/** Connection between the screen and the music service. Closing the screen only ends it; the music goes on. */
class PlayerConnection(private val context: Context, private val onChange: (NowPlaying) -> Unit) {

    private val future: ListenableFuture<MediaController> = MediaController.Builder(
        context, SessionToken(context, ComponentName(context, PlaybackService::class.java))
    ).buildAsync()
    private var controller: MediaController? = null
    private var released = false
    private val waiting = mutableListOf<(MediaController) -> Unit>()

    /** In milliseconds, as the player reports. */
    val timeline: Timeline
        get() {
            val c = controller ?: return Timeline()
            val measured = c.duration.coerceAtLeast(0L)
            val listed = c.currentMediaItem?.let(TrackMediaItems::toTrack)?.duration.orEmpty()
            val total = if (c.isCurrentMediaItemLive) 0L else TrackDuration.resolve(measured, listed)
            fun inside(ms: Long) = if (total > 0) ms.coerceIn(0L, total) else ms.coerceAtLeast(0L)
            return Timeline(inside(c.currentPosition), total, inside(c.bufferedPosition), seekable = measured > 0)
        }

    init {
        future.addListener({
            if (released) return@addListener
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = publish(c)
            })
            waiting.forEach { it(c) }
            waiting.clear()
            publish(c)
        }, ContextCompat.getMainExecutor(context))
    }

    fun play(tracks: List<TrackItem>, index: Int, source: ListSource?, nextCursor: String) = run { c ->
        c.setMediaItems(tracks.map(TrackMediaItems::toMediaItem), index, if (tracks[index].live) C.TIME_UNSET else 0L)
        c.sendCustomCommand(PlaybackService.COMMAND_SOURCE, Bundle().apply {
            putString(PlaybackService.ARG_KIND, source?.kind?.name)
            putString(PlaybackService.ARG_QUERY, source?.arg)
            putString(PlaybackService.ARG_CURSOR, nextCursor)
        })
        c.prepare()
        c.play()
    }

    fun togglePlay() = run { c -> if (wantsToPlay(c)) c.pause() else resume(c) }

    fun next() = run { c ->
        c.seekToNextMediaItem()
        resume(c)
    }

    fun previous() = run { c ->
        c.seekToPreviousMediaItem()
        resume(c)
    }

    fun seekTo(ms: Long) = run { it.seekTo(ms) }

    fun stop() = run { it.sendCustomCommand(PlaybackService.COMMAND_STOP, Bundle.EMPTY) }

    fun setAutoNext(enabled: Boolean) = run {
        it.sendCustomCommand(
            PlaybackService.COMMAND_AUTO_NEXT,
            Bundle().apply { putBoolean(PlaybackService.ARG_ENABLED, enabled) }
        )
    }

    fun release() {
        released = true
        waiting.clear()
        MediaController.releaseFuture(future)
        controller = null
    }

    private fun run(action: (MediaController) -> Unit) {
        controller?.let(action) ?: waiting.add(action)
    }

    /** After a stop or an error the player has to be prepared again before playing. */
    private fun resume(c: MediaController) {
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    private fun wantsToPlay(p: Player): Boolean = p.playWhenReady &&
        (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)

    private fun publish(c: MediaController) = onChange(
        NowPlaying(
            track = c.currentMediaItem?.let(TrackMediaItems::toTrack),
            playing = wantsToPlay(c),
            buffering = wantsToPlay(c) && c.playbackState == Player.STATE_BUFFERING,
            error = c.playerError?.let(::playbackReason).orEmpty()
        )
    )
}

/** Why it does not play, in words of the person. The service sends only the messages of the causes, not their classes. */
internal fun playbackReason(error: PlaybackException): String =
    if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    ) InterfaceText.NO_CONNECTION
    else generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }
        .firstOrNull { it in InterfaceText.PLAYBACK_REASONS } ?: InterfaceText.CANNOT_PLAY
