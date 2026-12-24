package com.youtubelite.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

private const val PRELOAD_US = 10_000_000L

/** The player, set up for music: only audio, long buffers, the next song ready and pauses for calls. */
@OptIn(UnstableApi::class)
fun createMusicPlayer(context: Context, resolver: StreamResolver, autoNext: Boolean): ExoPlayer {
    val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    // Starts with little and then keeps up to 90 s (about 1.5 MB), enough for a tunnel or an elevator.
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(30_000, 90_000, 700, 1_500)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    val http = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(12_000)
    val sources = DefaultMediaSourceFactory(
        ResolvingDataSource.Factory(DefaultDataSource.Factory(context, http), resolver)
    )
        .setLoadErrorHandlingPolicy(StreamErrorPolicy(resolver::onRefused))

    return ExoPlayer.Builder(context, SteadyAudioRenderers(context))
        .setMediaSourceFactory(sources)
        .setAudioAttributes(audioAttrs, true)
        .setLoadControl(loadControl)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        // "Previous" always goes back one track instead of restarting the current one.
        .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
        .build()
        .apply {
            // Force audio-only track selection so video frames are never decoded
            trackSelectionParameters = TrackSelectionParameters.Builder(context)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
            // The start of the next song is ready before it is needed: skipping is immediate.
            preloadConfiguration = ExoPlayer.PreloadConfiguration(PRELOAD_US)
            repeatMode = Player.REPEAT_MODE_ALL
            pauseAtEndOfMediaItems = !autoNext
        }
}

/** Half a second of sound ready at the output: busy moments of the phone do not cut Bluetooth. */
@OptIn(UnstableApi::class)
private class SteadyAudioRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioTrackBufferSizeProvider(
            DefaultAudioTrackBufferSizeProvider.Builder()
                .setMinPcmBufferDurationUs(500_000)
                .setMaxPcmBufferDurationUs(1_000_000)
                .build()
        )
        .build()
}
