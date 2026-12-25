package com.kodomusic.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.kodomusic.app.tv.TvCast

/**
 * The player that everyone outside the service sees while a video is in a TV: the screens, the notification, the buttons of
 * the headset and the assistant. Their orders go to the TV; the queue is still the one of the phone.
 */
@OptIn(UnstableApi::class)
class TvPlayer(private val phone: Player, private val tv: TvCast, private val leaveTv: () -> Unit) :
    ForwardingSimpleBasePlayer(Settled(phone)) {

    private val casting get() = tv.state != null

    /** The TV changed something. */
    fun refresh() = invalidateState()

    override fun getState(): State {
        val state = super.getState()
        val now = tv.state ?: return state
        if (phone.mediaItemCount == 0) return state
        return state.buildUpon()
            .setAvailableCommands(state.availableCommands.buildUpon().addAll(*ORDERS).build())
            .setPlaylist(Measured(phone.currentTimeline, phone.currentMediaItemIndex, tv.durationMs), phone.currentTracks, phone.mediaMetadata)
            .setPlayerError(null)
            .setPlaybackState(if (now.loading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayWhenReady(now.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            .setContentPositionMs { tv.positionMs }
            .setContentBufferedPositionMs { tv.positionMs }
            .setTotalBufferedDurationMs { 0 }
            .setDeviceInfo(TV)
            .setDeviceVolume(now.volume)
            .setIsDeviceMuted(now.volume == 0)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) =
        inTv({ tv.setPlaying(playWhenReady) }) { super.handleSetPlayWhenReady(playWhenReady) }

    override fun handlePrepare() = inTv({}) { super.handlePrepare() }

    override fun handleStop(): ListenableFuture<*> {
        if (casting) leaveTv()
        return super.handleStop()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = inTv({
        val to = if (positionMs == C.TIME_UNSET) 0L else positionMs
        when (mediaItemIndex) {
            C.INDEX_UNSET -> Unit
            phone.currentMediaItemIndex -> tv.seek(to)
            else -> phone.seekTo(mediaItemIndex, to) // the change of video in the queue is what sends it to the TV
        }
    }) { super.handleSeek(mediaItemIndex, positionMs, seekCommand) }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int) =
        inTv({ tv.setVolume(deviceVolume) }) { super.handleSetDeviceVolume(deviceVolume, flags) }

    override fun handleIncreaseDeviceVolume(flags: Int) =
        inTv({ tv.setVolume((tv.state?.volume ?: 0) + VOLUME_STEP) }) { super.handleIncreaseDeviceVolume(flags) }

    override fun handleDecreaseDeviceVolume(flags: Int) =
        inTv({ tv.setVolume((tv.state?.volume ?: 0) - VOLUME_STEP) }) { super.handleDecreaseDeviceVolume(flags) }

    private inline fun inTv(order: () -> Unit, inPhone: () -> ListenableFuture<*>): ListenableFuture<*> {
        if (!casting) return inPhone()
        order()
        return Futures.immediateVoidFuture()
    }

    /** Just after being stopped, the player still says for a moment that it is loading, and the state above refuses both. */
    private class Settled(phone: Player) : ForwardingPlayer(phone) {
        override fun isLoading(): Boolean =
            super.isLoading() && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
    }

    /** The phone did not open the video, so only the TV knows how long it is. */
    private class Measured(timeline: Timeline, private val index: Int, private val durationMs: Long) :
        ForwardingTimeline(timeline) {
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (windowIndex == index) {
                window.durationUs = if (durationMs > 0) durationMs * 1_000 else C.TIME_UNSET
                window.isSeekable = durationMs > 0
                window.isPlaceholder = false
            }
            return window
        }
    }

    private companion object {
        const val VOLUME_STEP = 2
        val TV: DeviceInfo =
            DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(TvCast.MAX_VOLUME).build()
        val ORDERS = intArrayOf(
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
        )
    }
}
