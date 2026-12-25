package com.kodomusic.app.player

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.content.IntentCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.kodomusic.app.R
import com.kodomusic.app.KodoMusicApp
import com.kodomusic.app.data.ListSource
import com.kodomusic.app.data.NativeError
import com.kodomusic.app.settings.AppSettings
import com.kodomusic.app.text.InterfaceText
import com.kodomusic.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the player and its [PlayQueue]. Nothing here depends on the screen, so the music goes on (and advances) with the
 * phone locked or the app closed, until the person pauses or stops it.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app by lazy { KodoMusicApp.from(this) }
    private val resolver by lazy { 
        val answers = SharedAnswers(Dispatchers.IO.asExecutor(), app.repo::extractDirectUrl)
        StreamResolver(app.library::localUri, answers, app.library::loudnessOf)
    }

    private lateinit var player: ExoPlayer
    private lateinit var queue: PlayQueue
    private var mediaSession: MediaSession? = null
    private lateinit var live: LivePlayback
    private lateinit var speakerSound: SpeakerSound
    private lateinit var picture: Picture
    private val ahead by lazy { ReadyAhead(scope) { resolver.warmUp(it) } }
    private lateinit var tv: TvOutput

    /** Takes the place of [player] in the session while a TV shows the video. */
    private val tvPlayer by lazy { TvPlayer(player, tv.cast, ::leaveTv) }
    private val videoCache by lazy { VideoCache(this) }
    private val volume = SongVolume { player.volume = it }
    private val ducking by lazy { Ducking(scope) { volume.ducking = it } }

    private var failuresInARow = 0
    private var lastReported: String? = null

    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            AppSettings.KEY_SPEAKER_SOUND -> speakerSound.refresh()
            AppSettings.KEY_STEADY_VOLUME -> adjustVolume()
            AppSettings.KEY_SONGS_WITHOUT_VIDEO -> picture.refresh()
            AppSettings.KEY_VIDEO_QUALITY -> picture.chooseQuality()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val songs = trackSource(this, resolver)
        player = createMusicPlayer(this, resolver, songs, videoCache, app.queueStore.autoNext)
        tv = TvOutput(this, resolver, songs, { app.settings.videoQuality }, TvEvents())
        queue = PlayQueue(player, app.queueStore, scope, app::loadPage)
        picture = Picture(
            player,
            allowed = { !tv.active && VideoRules.allowed(queue.source, app.settings.songsWithoutVideo) },
            isOnPhone = { app.library.localUri(it) != null },
            quality = { app.settings.videoQuality }
        )
        player.addListener(PlayerEvents())
        live = LivePlayback(player, scope, resolver::onRefused)
        player.addListener(live)
        speakerSound = SpeakerSound(this) { app.settings.speakerSound }
        speakerSound.attach(player.audioSessionId)
        queue.restore()?.let(::warmUp)

        val openApp = PendingIntent.getActivity(
            this, 0,
            // As the icon of the app does: comes back to the screen that was open, which may be the video.
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .build()
        app.settings.addListener(settingsListener)
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_music_note) }
        )
    }

    private inner class PlayerEvents : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) onPlaying() else if (!tv.active) queue.save()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) = speakerSound.attach(audioSessionId)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val isLive = TrackMediaItems.isLive(mediaItem)
            if (ResumeRules.mustRestart(reason, player.currentPosition, isLive)) player.seekTo(0L)
            adjustVolume()
            queue.onTrackChanged()
            picture.refresh()
            lookAhead()
            if (player.isPlaying) onPlaying()
            if (tv.active) sendToTv(mediaItem)
        }

        /** The song was opened, so its loudness is known, and nothing of it was heard yet. */
        override fun onTracksChanged(tracks: Tracks) {
            adjustVolume()
            picture.chooseQuality()
        }

        override fun onPlayerError(error: PlaybackException) = recover(error)
    }

    // --- TV ---

    private var inTv: String? = null

    private var connectingTo = ""

    private fun watchOnTv(location: String, tvName: String) {
        // Until it answers, the video stays where it is.
        tellTv(tv.cast.state?.name.orEmpty(), "", connecting = tvName)
        player.currentMediaItem?.let(tv::prepareNext) // ready by the time the TV is
        tv.open(location, ::sendTo)
    }

    private fun sendTo(name: String, positionInOther: Long?) {
        val item = player.currentMediaItem ?: return leaveTv()
        val at = positionInOther ?: player.currentPosition
        inTv = item.mediaId
        player.pause()
        player.stop()
        picture.refresh()
        tv.show(item, at, playing = true)
        mediaSession?.player = tvPlayer
        tellTv(name, "")
    }

    /** Another item of the queue. The same one in another form is not a change. */
    private fun sendToTv(item: MediaItem?) {
        if (item == null || item.mediaId == inTv) return
        inTv = item.mediaId
        tv.show(item, player.currentPosition, tv.cast.state?.playing == true)
    }

    /** Goes on in the phone, from the same moment. */
    private fun backToPhone() {
        if (!tv.active) return leaveTv()
        val playing = tv.cast.state?.playing == true
        leaveTv()
        player.prepare()
        player.playWhenReady = playing
    }

    private fun leaveTv() {
        if (tv.active) {
            afterTv(tv.stop(), "")
        } else if (connectingTo.isNotEmpty()) { // the person gave up waiting
            tv.stop()
            tellTv("", "")
        }
    }

    private fun afterTv(positionMs: Long, reason: String) {
        inTv = null
        if (TrackMediaItems.isLive(player.currentMediaItem)) player.seekToDefaultPosition() else player.seekTo(positionMs)
        mediaSession?.player = player
        tellTv("", reason)
        picture.refresh()
        queue.save()
    }

    private fun tellTv(name: String, reason: String, connecting: String = "") {
        connectingTo = connecting
        mediaSession?.setSessionExtras(
            Bundle().apply {
                putString(ARG_TV, name)
                putString(ARG_TV_ERROR, reason)
                putString(ARG_TV_CONNECTING, connecting)
            }
        )
    }

    private inner class TvEvents : TvOutput.Events {
        override fun onTvChanged() {
            val state = tv.cast.state ?: return
            tvPlayer.refresh()
            if (!state.playing || state.loading) return
            onPlaying()
            val next = player.nextMediaItemIndex
            if (next != C.INDEX_UNSET && next != player.currentMediaItemIndex) tv.prepareNext(player.getMediaItemAt(next))
        }

        /** What was playing goes on where it was. */
        override fun onTvNotFound() {
            tellTv(tv.cast.state?.name.orEmpty(), InterfaceText.TV_FAILED)
        }

        /** As a song that does not open: the queue goes on, unless it was the internet. */
        override fun onTvUnavailable(forGood: Boolean) {
            if (!forGood) return afterTv(tv.stop(), InterfaceText.TV_NOT_READY)
            failuresInARow++
            if (app.queueStore.autoNext && failuresInARow <= MAX_SKIPS && player.mediaItemCount > 1) {
                player.seekToNextMediaItem()
            } else {
                afterTv(tv.stop(), InterfaceText.TV_NO_VIDEO)
            }
        }

        override fun onTvEnded() {
            if (!app.queueStore.autoNext) tv.cast.setPlaying(false)
            inTv = null // the same video again, when it is the only one
            if (player.mediaItemCount > 1) player.seekToNextMediaItem() else sendToTv(player.currentMediaItem)
        }

        override fun onTvLeft(positionMs: Long, reason: String) = afterTv(positionMs, reason)
    }

    private fun adjustVolume() {
        val loudness = resolver.loudnessOf(player.currentMediaItem?.localConfiguration?.uri)
        volume.song = if (app.settings.steadyVolume) Loudness.volumeFor(loudness) else 1f
    }

    private var keepingMoment: Job? = null

    private fun keepMoment() {
        if (keepingMoment?.isActive == true) return
        keepingMoment = scope.launch {
            while (true) {
                delay(KEEP_MOMENT_MS)
                if (tv.active) queue.saveMoment(tv.cast.positionMs, tv.cast.durationMs)
                else if (player.isPlaying) queue.saveMoment(player.currentPosition, player.duration)
                else return@launch
            }
        }
    }

    private fun onPlaying() {
        keepMoment()
        failuresInARow = 0
        val item = player.currentMediaItem ?: return
        resolver.onPlaying(item.localConfiguration?.uri)
        if (item.mediaId == lastReported) return
        lastReported = item.mediaId
        if (TrackMediaItems.isLive(item)) return // broadcasts are not kept in the history
        scope.launch(Dispatchers.IO) {
            runCatching {
                app.repo.markWatched(item.mediaId, 1.0, 0.0)
                app.session.persistRotated()
            }
        }
    }

    /** A song that does not open must not silence the whole queue. */
    private fun recover(error: PlaybackException) {
        if (generateSequence<Throwable>(error) { it.cause }.any { it is HlsStreamException }) {
            val index = player.currentMediaItemIndex
            val item = player.currentMediaItem ?: return
            player.replaceMediaItem(index, TrackMediaItems.asLive(item))
            player.seekToDefaultPosition(index)
            player.prepare()
            return
        }
        Log.w(TAG, FailureReport.of(error))
        if (live.recover(error)) return
        val offline = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<StreamUnavailableException>().any { NativeError.isTransient(it.code) }
        if (!offline && picture.giveUp()) return
        failuresInARow++
        if (!offline && app.queueStore.autoNext && failuresInARow <= MAX_SKIPS && player.mediaItemCount > 1) {
            player.seekToNextMediaItem()
            player.prepare()
        } else {
            player.pause()
        }
    }

    /** Shorts are skipped quickly, several at once. Who only listens does not pay for it. */
    private fun lookAhead() {
        val skipping = picture.wanted && queue.source?.kind == ListSource.Kind.SHORTS
        ahead.follow(if (skipping) ReadyAhead.next(player) else emptyList())
    }

    /** Finds the address of the restored song in advance, unless a button already started it. */
    private fun warmUp(address: Uri) {
        scope.launch {
            delay(WARM_UP_AFTER_MS)
            if (player.playbackState == Player.STATE_IDLE) withContext(Dispatchers.IO) { resolver.warmUp(address) }
        }
    }

    private fun stopPlayback() {
        leaveTv()
        queue.save()
        player.pause()
        player.stop() // without an active player the notification goes away
        stopSelf()
    }

    /** Unlike a stop, the song does not wait to be played again. */
    private fun closePlayer() {
        stopPlayback()
        queue.clear()
    }

    private inner class SessionCallback : MediaSession.Callback {
        private val previousButton = PreviousButton(SystemClock::elapsedRealtime)

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent
        ): Boolean {
            val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
            return previousButton.isCopy(key.keyCode, key.action == KeyEvent.ACTION_DOWN)
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (controller.packageName == packageName || session.isMediaNotificationController(controller)) {
                commands.add(COMMAND_STOP).add(COMMAND_AUTO_NEXT).add(COMMAND_SOURCE).add(COMMAND_LOWER_VOLUME)
                    .add(COMMAND_VIDEO).add(COMMAND_TV).add(COMMAND_CLOSE)
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .build()
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> =
            Futures.immediateFuture(mediaItems.map(TrackMediaItems::restoreUri))

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand) {
                COMMAND_STOP -> stopPlayback()
                COMMAND_CLOSE -> closePlayer()
                COMMAND_AUTO_NEXT -> {
                    val enabled = args.getBoolean(ARG_ENABLED, true)
                    app.queueStore.autoNext = enabled
                    player.pauseAtEndOfMediaItems = !enabled
                }
                COMMAND_LOWER_VOLUME -> ducking.lower(args.getBoolean(ARG_ENABLED))
                COMMAND_TV -> args.getString(ARG_TV).let { 
                    if (it.isNullOrBlank()) backToPhone() else watchOnTv(it, args.getString(ARG_TV_CONNECTING).orEmpty())
                }
                COMMAND_VIDEO -> {
                    picture.wanted = args.getBoolean(ARG_ENABLED)
                    lookAhead()
                }
                COMMAND_SOURCE -> {
                    val source = ListSource.of(args.getString(ARG_KIND).orEmpty(), args.getString(ARG_QUERY).orEmpty())
                    queue.setSource(source, args.getString(ARG_CURSOR).orEmpty())
                    picture.refresh()
                    lookAhead()
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /** App removed from recents: if it is playing, go on; otherwise end. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val active = tv.active || player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (!active) stopPlayback()
    }

    override fun onDestroy() {
        leaveTv()
        queue.save()
        app.settings.removeListener(settingsListener)
        scope.cancel()
        speakerSound.release()
        mediaSession?.release()
        mediaSession = null
        player.release()
        videoCache.release()
        super.onDestroy()
    }

    companion object {
        const val TAG = "KodoPlayback"
        private const val MAX_SKIPS = 3
        private const val WARM_UP_AFTER_MS = 800L
        private const val KEEP_MOMENT_MS = 10_000L

        val COMMAND_STOP = SessionCommand("com.kodomusic.app.STOP", Bundle.EMPTY)
        val COMMAND_AUTO_NEXT = SessionCommand("com.kodomusic.app.AUTO_NEXT", Bundle.EMPTY)
        val COMMAND_SOURCE = SessionCommand("com.kodomusic.app.SOURCE", Bundle.EMPTY)
        val COMMAND_LOWER_VOLUME = SessionCommand("com.kodomusic.app.LOWER_VOLUME", Bundle.EMPTY)
        val COMMAND_VIDEO = SessionCommand("com.kodomusic.app.VIDEO", Bundle.EMPTY)
        val COMMAND_TV = SessionCommand("com.kodomusic.app.TV", Bundle.EMPTY)
        val COMMAND_CLOSE = SessionCommand("com.kodomusic.app.CLOSE", Bundle.EMPTY)
        const val ARG_ENABLED = "enabled"
        const val ARG_KIND = "kind"
        const val ARG_QUERY = "query"
        const val ARG_CURSOR = "cursor"

        /** Where the TV is, in the command, and its name, in the extras of the session. Empty for the phone. */
        const val ARG_TV = "tv"
        const val ARG_TV_ERROR = "tv_error"
        const val ARG_TV_CONNECTING = "tv_connecting"
    }
}

/** Headset or Bluetooth button with the app closed: only wakes the service if there is something to play. */
@OptIn(UnstableApi::class)
class ResumeReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(intent: Intent): Boolean =
        KodoMusicApp.instance.queueStore.hasQueue
}
