package com.youtubelite.app.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import com.youtubelite.app.data.TrackItem

/** Converts between the song of the app and the item of the player queue. */
object TrackMediaItems {
    const val SCHEME = "ytlite"
    private const val PARAM_URL = "u"
    private const val PARAM_LIVE = "live"
    private const val PARAM_VIDEO = "video"
    private const val PARAM_ITAG = "itag"
    private const val KEY_DURATION = "duration"
    private const val KEY_LIVE = "live"
    private const val KEY_VIDEO = "video"

    fun toMediaItem(track: TrackItem): MediaItem = MediaItem.Builder()
        .setMediaId(track.id.ifBlank { track.url })
        // The final address is only fetched when playing: it expires in a few hours.
        .setUri(uriFor(track.url, track.live))
        .setMimeType(mimeType(track.live))
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(track.url)).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.channel.ifBlank { null })
                .setArtworkUri(track.thumbnail.ifBlank { null }?.let(Uri::parse))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(extras(track.duration, track.live, track.video))
                .build()
        )
        .build()

    /** The address does not cross the connection between screen and service; it is rebuilt here. */
    fun restoreUri(item: MediaItem): MediaItem {
        val url = item.requestMetadata.mediaUri?.toString() ?: return item
        return item.buildUpon().setUri(uriFor(url, isLive(item))).setMimeType(mimeType(isLive(item))).build()
    }

    /** The same song, with or without its picture. */
    fun withVideo(item: MediaItem, on: Boolean): MediaItem {
        val url = item.requestMetadata.mediaUri?.toString() ?: return item
        return item.buildUpon().setUri(uriFor(url, isLive(item), on)).setMimeType(mimeType(isLive(item), on)).build()
    }

    fun hasVideo(uri: Uri?): Boolean = uri?.scheme == SCHEME && uri.getBooleanQueryParameter(PARAM_VIDEO, false)

    /** One of the files of a video. It does not change when the real address expires. */
    fun fileUri(trackUrl: String, itag: Int): Uri =
        uriFor(trackUrl, live = false).buildUpon().appendQueryParameter(PARAM_ITAG, itag.toString()).build()

    fun itag(uri: Uri): Int? = if (uri.scheme == SCHEME) uri.getQueryParameter(PARAM_ITAG)?.toIntOrNull() else null

    fun isLive(item: MediaItem?): Boolean = item?.mediaMetadata?.extras?.getBoolean(KEY_LIVE) == true

    /** The list did not say so, but the address showed that this is a broadcast. */
    fun asLive(item: MediaItem): MediaItem = restoreUri(
        item.buildUpon().setMediaMetadata(
            item.mediaMetadata.buildUpon().setExtras(extras(duration = "", live = true, video = false)).build()
        ).build()
    )

    fun toTrack(item: MediaItem): TrackItem = TrackItem(
        id = item.mediaId.takeIf { it.length == 11 }.orEmpty(),
        title = item.mediaMetadata.title?.toString().orEmpty(),
        url = item.requestMetadata.mediaUri?.toString().orEmpty(),
        duration = item.mediaMetadata.extras?.getString(KEY_DURATION).orEmpty(),
        channel = item.mediaMetadata.artist?.toString().orEmpty(),
        thumbnail = item.mediaMetadata.artworkUri?.toString().orEmpty(),
        live = isLive(item),
        video = item.mediaMetadata.extras?.getBoolean(KEY_VIDEO) == true
    )

    fun trackUrl(uri: Uri): String? =
        if (uri.scheme == SCHEME) uri.getQueryParameter(PARAM_URL) else null

    fun isLive(uri: Uri): Boolean = uri.scheme == SCHEME && uri.getBooleanQueryParameter(PARAM_LIVE, false)

    private fun uriFor(url: String, live: Boolean, video: Boolean = false): Uri =
        Uri.Builder().scheme(SCHEME).authority("track").appendQueryParameter(PARAM_URL, url)
            .apply { if (live) appendQueryParameter(PARAM_LIVE, "true") }
            .apply { if (video) appendQueryParameter(PARAM_VIDEO, "true") }
            .build()

    /** Broadcasts come as an HLS list and videos as a [VideoManifest]: the player only recognizes them by this type. */
    private fun mimeType(live: Boolean, video: Boolean = false): String? = when {
        live -> MimeTypes.APPLICATION_M3U8
        video -> MimeTypes.APPLICATION_MPD
        else -> null
    }

    private fun extras(duration: String, live: Boolean, video: Boolean) = Bundle().apply {
        putString(KEY_DURATION, duration)
        if (live) putBoolean(KEY_LIVE, true)
        if (video) putBoolean(KEY_VIDEO, true)
    }
}
