package com.kodomusic.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

private const val PRELOAD_US = 10_000_000L

/**
 * How much sound is kept ready. A song starts with little and then keeps up to 90 s (about 1.5 MB), enough for a tunnel or
 * an elevator.
 */
object SoundReserve {
    /** Below this it downloads again: a silent server and the attempts after it must fit without being heard. */
    const val MIN_MS = 60_000
    const val MAX_MS = 90_000
    const val TO_START_MS = 700

    /** After running out, one longer wait instead of many cuts in a row. */
    const val TO_GO_ON_MS = 4_000
}

/** Opens the internal addresses of songs and videos. */
@OptIn(UnstableApi::class)
fun trackSource(
    context: Context, resolver: StreamResolver, quickMs: Int = QuickConnectSource.QUICK_MS
): DataSource.Factory =
    ResolvingDataSource.Factory(DefaultDataSource.Factory(context, QuickConnectSource.factory(quickMs)), resolver)

/** The player, set up for music: only audio until [Picture] asks for more, long buffers, the next song ready and pauses for calls. */
@OptIn(UnstableApi::class)
fun createMusicPlayer(
    context: Context, resolver: StreamResolver, songs: DataSource.Factory, videoCache: VideoCache, autoNext: Boolean
): ExoPlayer {
    val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    val sources = DefaultMediaSourceFactory(
        MediaRoutes.factory(resolver, songs, trackSource(context, resolver, QuickConnectSource.VIDEO_MS), videoCache)
    )
        .setLoadErrorHandlingPolicy(StreamErrorPolicy(resolver::onRefused))

    return ExoPlayer.Builder(context, SteadyAudioRenderers(context))
        .setMediaSourceFactory(sources)
        .setAudioAttributes(audioAttrs, true)
        .setLoadControl(MediaReserve())
        .setHandleAudioBecomingNoisy(true)
        .setDeviceVolumeControlEnabled(true) // the volume bar of the video screen
        .setWakeMode(C.WAKE_MODE_NETWORK)
        // "Previous" always goes back one track instead of restarting the current one.
        .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
        .build()
        .apply {
            // Audio only, so video frames are never decoded while the video screen is closed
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
