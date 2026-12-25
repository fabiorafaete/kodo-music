package com.kodomusic.app.player

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.kodomusic.app.data.ExtractResult
import com.kodomusic.app.data.NativeError
import com.kodomusic.app.data.VideoStream
import com.kodomusic.app.text.InterfaceText
import com.kodomusic.app.tv.ByteRanges
import com.kodomusic.app.tv.DlnaTv
import com.kodomusic.app.tv.LanHttp
import com.kodomusic.app.tv.LiveStream
import com.kodomusic.app.tv.QuickestSource
import com.kodomusic.app.tv.TvCast
import com.kodomusic.app.tv.TvFile
import com.kodomusic.app.tv.TvServer
import com.kodomusic.app.tv.TvSource
import com.kodomusic.app.tv.TvTrack
import com.kodomusic.app.tv.TvVideo
import com.kodomusic.app.tv.WholeVideo
import java.io.IOException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends to a TV what the queue would play in the phone. The phone brings the video from the internet and gives it to the
 * TV, so it must stay on and in the same Wi-Fi, but may be locked.
 */
@OptIn(UnstableApi::class)
class TvOutput(
    context: Context,
    private val resolver: StreamResolver,
    private val sources: DataSource.Factory,
    private val quality: () -> Int,
    private val events: Events
) {
    interface Events {
        fun onTvChanged()
        /** It is off, or in another network. */
        fun onTvNotFound()
        /** The video was not sent. [forGood]: asking again would not help. */
        fun onTvUnavailable(forGood: Boolean)
        fun onTvEnded()
        /** [reason] in words of the person; empty when someone stopped it at the TV. */
        fun onTvLeft(positionMs: Long, reason: String)
    }

    // Not the scope of the service: closing it must still have time to tell the TV to stop.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var opening: Job? = null
    @Volatile
    private var server: TvServer? = null
    @Volatile
    private var title = ""

    /** The video that comes next, ready before it is asked for. */
    @Volatile
    private var next: Pair<String, Future<Ready>>? = null

    private class Ready(val video: TvFile, val durationMs: Long)

    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kodo:tv").apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION") // the newer mode only works with the screen on
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kodo:tv").apply { setReferenceCounted(false) }

    val cast = TvCast(scope, object : TvCast.Events {
        override fun prepare(id: String) = prepareVideo(id)
        override fun onChange() = events.onTvChanged()
        override fun onEnded() = events.onTvEnded()
        override fun onUnavailable(failure: Exception) {
            Log.w("KodoTv", "not sent: ${failure.javaClass.simpleName} ${(failure as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: ""}")
            events.onTvUnavailable(TvFiles.neverOpens(failure))
        }
        override fun onLeft(positionMs: Long, failure: Throwable?) {
            release()
            events.onTvLeft(positionMs, if (failure == null) "" else InterfaceText.TV_FAILED)
        }
    })

    val active: Boolean get() = cast.state != null

    /**
     * Finds the TV again by its address. [onReady] runs when it can receive the first video, with its name and the moment
     * where the video was in another TV.
     */
    fun open(location: String, onReady: (String, Long?) -> Unit) {
        opening?.cancel()
        opening = scope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    DlnaTv.open(location)?.let { it to TvServer(LanHttp.addressTowards(location)) }
                } catch (_: IOException) {
                    null
                }
            }
            if (found == null) return@launch events.onTvNotFound()
            val (tv, newServer) = found
            val before = if (active) cast.stop() else null
            server?.close()
            server = newServer
            awake.acquire(MAX_HOURS_MS)
            wifi.acquire()
            cast.start(tv.second, tv.first.name)
            onReady(tv.first.name, before)
        }
    }

    fun show(item: MediaItem, fromMs: Long, playing: Boolean) {
        val url = item.requestMetadata.mediaUri?.toString() ?: return
        title = item.mediaMetadata.title?.toString().orEmpty()
        cast.load(url, fromMs, playing)
    }

    /** Called while a video plays, as many times as wanted. */
    fun prepareNext(item: MediaItem) {
        val url = item.requestMetadata.mediaUri?.toString() ?: return
        val key = keyOf(url)
        if (next?.first == key || TrackMediaItems.isLive(item)) return
        next = key to FutureTask { read(url) }.also { Dispatchers.IO.asExecutor().execute(it) }
    }

    private fun keyOf(url: String) = "${quality()} $url"

    /** Back to the phone. Returns the moment where the video was. */
    fun stop(): Long {
        opening?.cancel()
        return cast.stop().also { release() }
    }

    private fun release() {
        next = null
        server?.close()
        server = null
        awake.release()
        wifi.release()
    }

    private fun prepareVideo(trackUrl: String): TvCast.Prepared {
        val name = title
        val early = next?.takeIf { it.first == keyOf(trackUrl) }?.second
        // One that failed before may work now.
        val ready = early?.let { runCatching { it.get() }.getOrNull() } ?: read(trackUrl)
        val address = server?.publish(ready.video) ?: throw IOException("closed")
        return TvCast.Prepared(address, name, ready.video.size, ready.durationMs, ready.video.type)
    }

    private fun read(trackUrl: String): Ready {
        val found = resolver.files(trackUrl)
        if (RetryRules.isHls(found.urlVideo)) {
            val live = LiveStream.open(Broadcast(trackUrl, found), TvFiles.height(quality())) ?: throw NoPictureException()
            return Ready(live, durationMs = 0)
        }
        val source = QuickestSource(Pieces(trackUrl))
        val apart = TvFiles.choose(found.streams, quality())
        val video = when {
            apart != null -> TvVideo.open(track(apart.first), track(apart.second), source)
            TvFiles.whole(found) != null -> WholeVideo(TvFiles.WHOLE, sizeOfWhole(trackUrl), source)
            else -> throw NoPictureException()
        }
        return Ready(video, TvFiles.durationMs(found))
    }

    private fun sizeOfWhole(trackUrl: String): Long {
        val file = sources.createDataSource()
        try {
            return file.open(DataSpec(TrackMediaItems.fileUri(trackUrl, TvFiles.WHOLE))).takeIf { it > 0 }
                ?: throw IOException("unknown size")
        } finally {
            runCatching { file.close() }
        }
    }

    private fun track(s: VideoStream): TvTrack =
        TvTrack(s.itag, TvFiles.range(s.init).second.toInt() + 1, TvFiles.range(s.index).first, TvFiles.range(s.index).second)

    /** The addresses expire in the middle of a long video: a refusal asks for new ones, as in the phone. */
    private inner class Pieces(private val trackUrl: String) : TvSource {
        override fun open(itag: Int, from: Long, size: Long) = open(DataSpec(TrackMediaItems.fileUri(trackUrl, itag), from, size))

        /** Without a place in the [DataSpec], the player does not write its own "Range". */
        override fun openParts(itag: Int, parts: List<ByteRanges.Part>) = open(
            DataSpec(TrackMediaItems.fileUri(trackUrl, itag)).withAdditionalHeaders(mapOf("Range" to ByteRanges.ask(parts)))
        )

        private fun open(spec: DataSpec): DataSourceInputStream {
            val input = DataSourceInputStream(sources.createDataSource(), spec)
            try {
                input.open()
                return input
            } catch (e: IOException) {
                input.close()
                if (e is HttpDataSource.InvalidResponseCodeException && RetryRules.isRefusal(e.responseCode)) {
                    resolver.onRefused(spec.uri)
                }
                throw e
            }
        }
    }

    private inner class Broadcast(private val trackUrl: String, private var found: ExtractResult) : LiveStream.Source {
        private var used = false

        override fun address(): String {
            if (used) {
                resolver.onRefused(TrackMediaItems.fileUri(trackUrl, TvFiles.WHOLE))
                found = resolver.files(trackUrl)
            }
            used = true
            return found.urlVideo
        }

        override fun open(address: String): DataSourceInputStream {
            val spec = DataSpec.Builder().setUri(address).setHttpRequestHeaders(found.headers.filter { it.value.isNotBlank() }).build()
            return DataSourceInputStream(sources.createDataSource(), spec).apply { open() }
        }
    }

    private companion object {
        /** A forgotten TV does not keep the phone awake for days. */
        const val MAX_HOURS_MS = 12 * 60 * 60 * 1_000L
    }
}

/** Which files go to a TV: the formats that all of them open. */
object TvFiles {
    /** The TV cannot change the resolution by itself in the middle, so the automatic choice is one that any Wi-Fi carries. */
    private const val AUTOMATIC = 720

    /** In the place of an itag: the file that has picture and sound. No file of YouTube has this number. */
    const val WHOLE = 0

    /**
     * The address of the file with picture and sound, when there is one. It is all that YouTube gives when it asks for a
     * login and the account of the person opens the video.
     */
    fun whole(found: ExtractResult): String? = found.urlVideo
        .takeIf { found.isMuxed && it.isNotBlank() && found.urlAudio.isBlank() && !RetryRules.isHls(it) }

    fun durationMs(found: ExtractResult): Long {
        val exact = if (found.streams.isEmpty()) VideoManifest.seconds(found.urlVideo) else null
        return ((exact ?: VideoManifest.seconds(found.streams, found.durationSec)) * 1_000).toLong()
    }

    fun choose(streams: List<VideoStream>, wanted: Int): Pair<VideoStream, VideoStream>? {
        val pictures = streams.filter { it.isPicture && it.mime == "video/mp4" && it.codecs.startsWith("avc1") }
        val sound = streams.firstOrNull { !it.isPicture && it.mime == "audio/mp4" && it.codecs.startsWith("mp4a") }
        val names = pictures.map { VideoQuality.nameOf("${it.itag}", it.width, it.height) }
        val index = VideoQuality.pick(names, height(wanted))
        return if (index < 0 || sound == null) null else pictures[index] to sound
    }

    fun height(wanted: Int): Int = if (wanted == VideoQuality.AUTO) AUTOMATIC else wanted

    /** The video itself does not serve, and it was not the internet. */
    fun neverOpens(failure: Exception): Boolean =
        failure is NoPictureException || failure is StreamUnavailableException && !NativeError.isTransient(failure.code)

    /** "741-1200", first and last. */
    fun range(text: String): Pair<Long, Long> {
        val (first, last) = text.split('-').mapNotNull { it.trim().toLongOrNull() }.takeIf { it.size == 2 }
            ?: throw IOException("strange range")
        return first to last
    }
}
