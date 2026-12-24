package com.youtubelite.app.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.youtubelite.app.data.TrackItem

/** Conversão entre a música do app e o item da fila do player. */
object TrackMediaItems {
    const val SCHEME = "ytlite"
    private const val PARAM_URL = "u"
    private const val KEY_DURATION = "duration"

    fun toMediaItem(track: TrackItem): MediaItem = MediaItem.Builder()
        .setMediaId(track.id.ifBlank { track.url })
        // O endereço final só é buscado na hora de tocar: ele vence em poucas horas.
        .setUri(uriFor(track.url))
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(track.url)).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.channel.ifBlank { null })
                .setArtworkUri(track.thumbnail.ifBlank { null }?.let(Uri::parse))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(Bundle().apply { putString(KEY_DURATION, track.duration) })
                .build()
        )
        .build()

    /** O endereço não atravessa a ligação entre a tela e o serviço; aqui ele é refeito. */
    fun restoreUri(item: MediaItem): MediaItem {
        val url = item.requestMetadata.mediaUri?.toString() ?: return item
        return item.buildUpon().setUri(uriFor(url)).build()
    }

    fun toTrack(item: MediaItem): TrackItem = TrackItem(
        id = item.mediaId.takeIf { it.length == 11 }.orEmpty(),
        title = item.mediaMetadata.title?.toString().orEmpty(),
        url = item.requestMetadata.mediaUri?.toString().orEmpty(),
        duration = item.mediaMetadata.extras?.getString(KEY_DURATION).orEmpty(),
        channel = item.mediaMetadata.artist?.toString().orEmpty(),
        thumbnail = item.mediaMetadata.artworkUri?.toString().orEmpty()
    )

    fun trackUrl(uri: Uri): String? =
        if (uri.scheme == SCHEME) uri.getQueryParameter(PARAM_URL) else null

    private fun uriFor(url: String): Uri =
        Uri.Builder().scheme(SCHEME).authority("track").appendQueryParameter(PARAM_URL, url).build()
}
