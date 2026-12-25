package com.youtubelite.app.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.text.InterfaceText
import com.youtubelite.app.tv.TvDevice

data class NowPlaying(
    val track: TrackItem? = null,
    /** The person wants to listen: also true while the audio is still loading. */
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val error: String = "",
    /** Name of the TV that is showing it; empty in the phone. */
    val tv: String = "",
    /** Name of the TV that is being opened, or empty. */
    val connectingTo: String = ""
)

data class Timeline(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    /** False until the player measures the song: before that a seek would land in the wrong place. */
    val seekable: Boolean = false
)

/** What there is to see. [available] is only false when the song was opened and has no picture. */
data class PictureState(
    val available: Boolean = true,
    /** The first image already appeared. */
    val visible: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val pixelRatio: Float = 1f,
    /** See [VideoQuality.nameOf]. */
    val qualities: List<Int> = emptyList()
)

/** Connection between the screen and the music service. Closing the screen only ends it; the music goes on. */
class PlayerConnection(private val context: Context, private val onChange: (NowPlaying) -> Unit) {

    private val future: ListenableFuture<MediaController> = MediaController.Builder(
        context, SessionToken(context, ComponentName(context, PlaybackService::class.java))
    ).setListener(object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = publish(controller)
    }).buildAsync()
    private var controller: MediaController? = null
    private var released = false
    private var frameOf: String? = null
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
                override fun onRenderedFirstFrame() {
                    frameOf = c.currentMediaItem?.mediaId
                }

                override fun onEvents(player: Player, events: Player.Events) = publish(c)
            })
            waiting.forEach { it(c) }
            waiting.clear()
            publish(c)
        }, ContextCompat.getMainExecutor(context))
    }

    fun play(tracks: List<TrackItem>, index: Int, source: ListSource?, nextCursor: String, asVideo: Boolean = false) = run { c ->
        if (asVideo) showVideo(true) // opened as video at once, instead of changing when the screen appears
        c.setMediaItems(tracks.map(TrackMediaItems::toMediaItem), index, if (tracks[index].live) C.TIME_UNSET else 0L)
        c.shuffleModeEnabled = false // a new list starts in its order
        sendSource(c, source, nextCursor)
        c.prepare()
        c.play()
    }

    private fun sendSource(c: MediaController, source: ListSource?, nextCursor: String) {
        c.sendCustomCommand(PlaybackService.COMMAND_SOURCE, Bundle().apply {
            putString(PlaybackService.ARG_KIND, source?.kind?.name)
            putString(PlaybackService.ARG_QUERY, source?.arg)
            putString(PlaybackService.ARG_CURSOR, nextCursor)
        })
    }

    /** Adds songs after the queue. From now on it grows with [source]. */
    fun continueWith(tracks: List<TrackItem>, source: ListSource?, nextCursor: String) = run { c ->
        val known = (0 until c.mediaItemCount).mapTo(HashSet()) { c.getMediaItemAt(it).mediaId }
        c.addMediaItems(tracks.map(TrackMediaItems::toMediaItem).filter { known.add(it.mediaId) })
        sendSource(c, source, nextCursor)
    }

    /** What is in the queue. Empty until the connection is ready. */
    val tracks: List<TrackItem>
        get() = controller?.let { c -> (0 until c.mediaItemCount).map { TrackMediaItems.toTrack(c.getMediaItemAt(it)) } }
            .orEmpty()

    /** Position in [tracks] of the current song. */
    val index: Int get() = controller?.currentMediaItemIndex ?: 0

    fun togglePlay() = run { c -> if (wantsToPlay(c)) c.pause() else resume(c) }

    fun next() = run { c ->
        c.seekToNextMediaItem()
        resume(c)
    }

    fun previous() = run { c ->
        c.seekToPreviousMediaItem()
        resume(c)
    }

    fun pause() = run { it.pause() }

    fun resume() = run(::resume)

    /** Another song of the queue, from its beginning. */
    fun playItem(index: Int) = run { c ->
        c.seekToDefaultPosition(index)
        resume(c)
    }

    fun seekTo(ms: Long) = run { it.seekTo(ms) }

    fun seekBy(ms: Long) = run { c ->
        val end = c.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + ms).coerceIn(0L, end))
    }

    // --- TV ---

    /** Sends what is playing to [tv], or brings it back to the phone when null. */
    fun showInTv(tv: TvDevice?) = run {
        it.sendCustomCommand(
            PlaybackService.COMMAND_TV,
            Bundle().apply {
                putString(PlaybackService.ARG_TV, tv?.location.orEmpty())
                putString(PlaybackService.ARG_TV_CONNECTING, tv?.name.orEmpty())
            }
        )
    }

    // --- Picture ---

    /** Only the screen that shows the picture asks for it, and only while it is in front. */
    fun showVideo(on: Boolean) = run {
        if (!on) frameOf = null
        it.sendCustomCommand(
            PlaybackService.COMMAND_VIDEO, Bundle().apply { putBoolean(PlaybackService.ARG_ENABLED, on) }
        )
    }

    fun attach(view: SurfaceView) = run { it.setVideoSurfaceView(view) }

    fun detach(view: SurfaceView) = run { it.clearVideoSurfaceView(view) }

    val picture: PictureState
        get() {
            val c = controller ?: return PictureState()
            val groups = c.currentTracks.groups
            val video = groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            val size = c.videoSize
            return PictureState(
                available = groups.isEmpty() || video != null,
                visible = video != null && frameOf == c.currentMediaItem?.mediaId,
                width = size.width, height = size.height, pixelRatio = size.pixelWidthHeightRatio,
                qualities = video?.let { v ->
                    (0 until v.length).map { i -> v.getTrackFormat(i).let { VideoQuality.nameOf(it.id, it.width, it.height) } }
                }.orEmpty().filter { it > 0 }.distinct()
            )
        }

    /** The volume of who is playing, and its maximum. */
    val volume: Pair<Int, Int> get() = controller?.let { it.deviceVolume to it.deviceInfo.maxVolume } ?: (0 to 0)

    /** A TV is showing it, with its own volume. */
    val inTv: Boolean get() = controller?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE

    fun setVolume(volume: Int) = run { it.setDeviceVolume(volume, 0) }

    fun setShuffle(on: Boolean) = run { it.shuffleModeEnabled = on }

    /** Turns the music down while the assistant listens. See [Ducking]. */
    fun lowerVolume(low: Boolean) = run {
        it.sendCustomCommand(
            PlaybackService.COMMAND_LOWER_VOLUME,
            Bundle().apply { putBoolean(PlaybackService.ARG_ENABLED, low) }
        )
    }

    fun stop() = run { it.sendCustomCommand(PlaybackService.COMMAND_STOP, Bundle.EMPTY) }

    /** Stops and empties the queue: the player leaves the screen. */
    fun close() = run { it.sendCustomCommand(PlaybackService.COMMAND_CLOSE, Bundle.EMPTY) }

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

    @OptIn(UnstableApi::class) // the extras of the session
    private fun publish(c: MediaController) {
        val track = c.currentMediaItem?.let(TrackMediaItems::toTrack)
        val video = track?.video == true
        onChange(NowPlaying(
            track = track,
            playing = wantsToPlay(c),
            buffering = wantsToPlay(c) && c.playbackState == Player.STATE_BUFFERING,
            error = c.playerError?.let { InterfaceText.playbackError(playbackReason(it), video) }
                ?: c.sessionExtras.getString(PlaybackService.ARG_TV_ERROR).orEmpty(),
            tv = c.sessionExtras.getString(PlaybackService.ARG_TV).orEmpty(),
            connectingTo = c.sessionExtras.getString(PlaybackService.ARG_TV_CONNECTING).orEmpty()
        ))
    }
}

/** Why it does not play, in words of the person. The service sends only the messages of the causes, not their classes. */
internal fun playbackReason(error: PlaybackException): String =
    if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    ) InterfaceText.NO_CONNECTION
    else generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }
        .firstOrNull { it in InterfaceText.PLAYBACK_REASONS } ?: InterfaceText.CANNOT_PLAY
