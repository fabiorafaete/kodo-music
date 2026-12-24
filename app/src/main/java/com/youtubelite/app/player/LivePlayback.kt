package com.youtubelite.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps a broadcast at the present moment, after a pause, a call or a failure of the network. */
@OptIn(UnstableApi::class)
class LivePlayback(
    private val player: Player,
    private val scope: CoroutineScope,
    private val onRefused: (Uri) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime
) : Player.Listener {
    private var silentSince: Long? = null
    private var errors = 0
    private var reopening: Job? = null

    private val isLive get() = TrackMediaItems.isLive(player.currentMediaItem)

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()

    /** Calls and other apps that take the sound for a moment. */
    override fun onPlaybackSuppressionReasonChanged(reason: Int) = update()

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        reopening?.cancel()
        errors = 0
        if (silentSince != null) silentSince = now()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) return
        errors = 0
        if (!isLive || player.currentTimeline.isEmpty) return
        val present = player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window()).defaultPositionMs
        if (LiveRules.isLate(player.currentPosition, present)) player.seekToDefaultPosition()
    }

    private fun update() {
        val silent = !player.playWhenReady ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (silent) {
            if (silentSince == null) silentSince = now()
            return
        }
        val since = silentSince ?: return
        silentSince = null
        if (!isLive) return
        when (LiveRules.afterPause(now() - since)) {
            LiveRules.Return.JUMP -> player.seekToDefaultPosition()
            LiveRules.Return.REOPEN -> reopen()
        }
    }

    /** False when this is not a broadcast or it cannot be heard any more. */
    fun recover(error: PlaybackException): Boolean {
        if (!isLive) return false
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            reopen()
            return true
        }
        val causes = generateSequence<Throwable>(error) { it.cause }
        val ended = causes.filterIsInstance<StreamUnavailableException>().any { LiveRules.hasEnded(it.code) }
        if (ended) return false
        // Paused, nobody is waiting: "play" opens it again.
        if (!player.playWhenReady) return true
        val wait = LiveRules.reopenDelayMs(++errors) ?: return false
        val refused = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .any { RetryRules.isRefusal(it.responseCode) }
        if (refused) player.currentMediaItem?.localConfiguration?.uri?.let(onRefused)
        reopening?.cancel()
        reopening = scope.launch {
            delay(wait)
            if (isLive && player.playWhenReady) reopen()
        }
        return true
    }

    /** The address expires in a few hours: opening from the start of the process asks for a valid one. */
    private fun reopen() {
        player.stop()
        player.seekToDefaultPosition()
        player.prepare()
    }
}
