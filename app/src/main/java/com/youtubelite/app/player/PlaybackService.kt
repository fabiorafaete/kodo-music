package com.youtubelite.app.player

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.QueueSnapshot
import com.youtubelite.app.settings.AppSettings
import com.youtubelite.app.settings.GestureMode
import com.youtubelite.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dona da fila. Como nada aqui depende da tela, a música segue (e avança) com o celular bloqueado
 * ou com o app fechado, até a pessoa pausar ou parar.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app by lazy { YoutubeLiteApp.from(this) }
    private val resolver by lazy { StreamResolver(app.repo::extractDirectUrl) }

    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private var source: ListSource? = null
    private var nextCursor = ""
    private var extendJob: Job? = null
    private var failuresInARow = 0
    private var lastReported: String? = null

    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppSettings.KEY_GESTURES) mediaSession?.player = sessionPlayer()
    }

    override fun onCreate() {
        super.onCreate()
        player = buildPlayer()
        player.addListener(PlayerEvents())
        restoreQueue()

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, sessionPlayer())
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .build()
        app.settings.addListener(settingsListener)
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_music_note) }
        )
    }

    private fun sessionPlayer(): Player =
        if (app.settings.gestureMode == GestureMode.VOLUME) VolumeKeyPlayer(player, this) else player

    private fun buildPlayer(): ExoPlayer {
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        // Fast start + smooth streaming buffer tuning for audio-only playback
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(8_000, 30_000, 800, 1_500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
        val sources = DefaultMediaSourceFactory(ResolvingDataSource.Factory(http, resolver))
            .setLoadErrorHandlingPolicy(StreamErrorPolicy(resolver::onRefused))

        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(audioAttrs, true)
            .setLoadControl(loadControl)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // "Anterior" sempre volta uma faixa, em vez de recomeçar a atual.
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .build()
            .apply {
                // Force audio-only track selection so video frames are never decoded
                trackSelectionParameters = TrackSelectionParameters.Builder(this@PlaybackService)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                repeatMode = Player.REPEAT_MODE_ALL
                pauseAtEndOfMediaItems = !app.queueStore.autoNext
            }
    }

    private inner class PlayerEvents : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) onPlaying() else saveQueue()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) applySubtleAudioPolish(player.audioSessionId)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            saveQueue()
            extendQueueIfNeeded()
            if (player.isPlaying) onPlaying()
        }

        override fun onPlayerError(error: PlaybackException) = recover(error)
    }

    private fun onPlaying() {
        failuresInARow = 0
        val item = player.currentMediaItem ?: return
        resolver.onPlaying(item.localConfiguration?.uri)
        if (item.mediaId == lastReported) return
        lastReported = item.mediaId
        scope.launch(Dispatchers.IO) {
            runCatching {
                app.repo.markWatched(item.mediaId, 1.0, 0.0)
                app.session.persistRotated()
            }
        }
    }

    /** Uma música que não abre não pode calar a fila inteira. */
    private fun recover(error: PlaybackException) {
        val hls = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HlsStreamException>().firstOrNull()
        if (hls != null) {
            val index = player.currentMediaItemIndex
            val item = player.currentMediaItem ?: return
            player.replaceMediaItem(
                index, item.buildUpon().setUri(hls.url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            )
            player.prepare()
            return
        }
        failuresInARow++
        val offline = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<StreamUnavailableException>().any { NativeError.isTransient(it.code) }
        if (!offline && app.queueStore.autoNext && failuresInARow <= MAX_SKIPS && player.mediaItemCount > 1) {
            player.seekToNextMediaItem()
            player.prepare()
        } else {
            player.pause()
        }
    }

    /** Perto do fim da lista, busca a página seguinte da mesma origem. */
    private fun extendQueueIfNeeded() {
        val from = source ?: return
        val cursor = nextCursor
        if (cursor.isBlank() || extendJob?.isActive == true) return
        if (player.mediaItemCount - player.currentMediaItemIndex > EXTEND_WHEN_LEFT) return
        if (player.mediaItemCount >= MAX_QUEUE) return
        extendJob = scope.launch {
            val page = withContext(Dispatchers.IO) { app.session.loadPage(from, cursor) }
            if (!page.ok || source != from || nextCursor != cursor) return@launch
            nextCursor = if (page.hasMore) page.nextCursor else ""
            val known = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
            player.addMediaItems(
                page.items.filter { it.isPlayable }.map(TrackMediaItems::toMediaItem)
                    .filter { known.add(it.mediaId) }
            )
            saveQueue()
        }
    }

    private fun saveQueue() {
        val count = player.mediaItemCount
        if (count == 0) return
        app.queueStore.save(
            QueueSnapshot(
                tracks = (0 until count).map { TrackMediaItems.toTrack(player.getMediaItemAt(it)) },
                index = player.currentMediaItemIndex,
                positionMs = player.currentPosition,
                source = source,
                nextCursor = nextCursor
            )
        )
    }

    /** Deixa a última fila pronta, sem tocar: "reproduzir" continua de onde parou. */
    private fun restoreQueue() {
        val saved = app.queueStore.load() ?: return
        source = saved.source
        nextCursor = saved.nextCursor
        player.setMediaItems(saved.tracks.map(TrackMediaItems::toMediaItem), saved.index, saved.positionMs)
    }

    private fun applySubtleAudioPolish(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0 || loudnessEnhancer != null) return
        runCatching {
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                // Gentle +1.2 dB presence without clipping
                setTargetGain(120)
                enabled = true
            }
        }
    }

    private fun stopPlayback() {
        saveQueue()
        player.pause()
        player.stop() // sem player ativo, a notificação sai da barra
        stopSelf()
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (controller.packageName == packageName || session.isMediaNotificationController(controller)) {
                commands.add(COMMAND_STOP).add(COMMAND_AUTO_NEXT).add(COMMAND_SOURCE)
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
                COMMAND_AUTO_NEXT -> {
                    val enabled = args.getBoolean(ARG_ENABLED, true)
                    app.queueStore.autoNext = enabled
                    player.pauseAtEndOfMediaItems = !enabled
                }
                COMMAND_SOURCE -> {
                    source = ListSource.of(args.getString(ARG_KIND).orEmpty(), args.getString(ARG_QUERY).orEmpty())
                    nextCursor = args.getString(ARG_CURSOR).orEmpty()
                    extendJob?.cancel()
                    extendJob = null
                    saveQueue()
                    extendQueueIfNeeded()
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /** App tirado da lista de recentes: se está tocando, continua; se não, encerra. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val active = player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (!active) stopPlayback()
    }

    override fun onDestroy() {
        saveQueue()
        app.settings.removeListener(settingsListener)
        scope.cancel()
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        mediaSession?.release()
        mediaSession = null
        player.release()
        super.onDestroy()
    }

    companion object {
        private const val EXTEND_WHEN_LEFT = 3
        private const val MAX_QUEUE = 500
        private const val MAX_SKIPS = 3

        val COMMAND_STOP = SessionCommand("com.youtubelite.app.STOP", Bundle.EMPTY)
        val COMMAND_AUTO_NEXT = SessionCommand("com.youtubelite.app.AUTO_NEXT", Bundle.EMPTY)
        val COMMAND_SOURCE = SessionCommand("com.youtubelite.app.SOURCE", Bundle.EMPTY)
        const val ARG_ENABLED = "enabled"
        const val ARG_KIND = "kind"
        const val ARG_QUERY = "query"
        const val ARG_CURSOR = "cursor"
    }
}

/** Botão de fone ou Bluetooth com o app fechado: só acorda o serviço se houver o que tocar. */
@OptIn(UnstableApi::class)
class ResumeReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(intent: Intent): Boolean =
        YoutubeLiteApp.instance.queueStore.hasQueue
}
