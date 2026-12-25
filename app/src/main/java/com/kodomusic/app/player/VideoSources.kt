package com.kodomusic.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.io.File
import java.io.IOException

/** The video has no list of resolutions, or its song is on the phone: it is played with sound only. */
class NoPictureException : IOException("no picture")

/** Sends each address to who can answer it: the description of the video, its pieces, or the song as always. */
@OptIn(UnstableApi::class)
class MediaRoutes(
    private val description: DataSource,
    private val pieces: DataSource,
    private val songs: DataSource
) : DataSource {
    private var current = songs

    override fun open(dataSpec: DataSpec): Long {
        current = when {
            TrackMediaItems.itag(dataSpec.uri) != null -> pieces
            TrackMediaItems.hasVideo(dataSpec.uri) && !TrackMediaItems.isLive(dataSpec.uri) -> description
            else -> songs
        }
        return current.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)
    override fun getUri(): Uri? = current.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders
    override fun close() = current.close()

    override fun addTransferListener(transferListener: TransferListener) =
        listOf(description, pieces, songs).forEach { it.addTransferListener(transferListener) }

    companion object {
        fun factory(
            resolver: StreamResolver, songs: DataSource.Factory, videos: DataSource.Factory, cache: VideoCache
        ) = DataSource.Factory {
            MediaRoutes(
                ByteArrayDataSource { uri -> resolver.describe(uri).toByteArray() },
                cache.over(videos).createDataSource(),
                songs.createDataSource()
            )
        }
    }
}

/** The last pieces of video seen, on the disk: going back or changing the resolution does not download them again. */
@OptIn(UnstableApi::class)
class VideoCache(private val context: Context) {
    private var opened: SimpleCache? = null

    @Synchronized
    private fun open(): SimpleCache = opened ?: SimpleCache(
        File(context.cacheDir, "video"), LeastRecentlyUsedCacheEvictor(MAX_BYTES), StandaloneDatabaseProvider(context)
    ).also { opened = it }

    /** Opened with the first piece of video: who only listens never pays for it. */
    fun over(upstream: DataSource.Factory) = DataSource.Factory {
        LazySource {
            CacheDataSource.Factory().setCache(open()).setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
        }
    }

    @Synchronized
    fun release() {
        opened?.release()
        opened = null
    }

    private companion object {
        const val MAX_BYTES = 200L * 1024 * 1024
    }
}

@OptIn(UnstableApi::class)
private class LazySource(private val create: () -> DataSource) : DataSource {
    private var source: DataSource? = null
    private val listeners = mutableListOf<TransferListener>()

    override fun open(dataSpec: DataSpec): Long =
        (source ?: create().also { new -> listeners.forEach(new::addTransferListener); source = new }).open(dataSpec)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        source?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = source?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()
    override fun close() {
        source?.close()
    }

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        source?.addTransferListener(transferListener)
    }
}

/** The reserve of [SoundReserve], in seconds, with a limit of memory: the same seconds of video weigh 30 times more. */
@OptIn(UnstableApi::class)
class MediaReserve(private val memory: DefaultAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)) :
    DefaultLoadControl(
        memory, SoundReserve.MIN_MS, SoundReserve.MAX_MS, SoundReserve.TO_START_MS, SoundReserve.TO_GO_ON_MS,
        C.LENGTH_UNSET, true, 0, false
    ) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val more = super.shouldContinueLoading(parameters)
        return more && !isFull(memory.totalBytesAllocated, parameters.bufferedDurationUs)
    }

    companion object {
        const val MAX_BYTES = 40 * 1024 * 1024
        private const val ENOUGH_US = 5_000_000L

        fun isFull(bytes: Int, bufferedUs: Long) = bytes >= MAX_BYTES && bufferedUs >= ENOUGH_US
    }
}
