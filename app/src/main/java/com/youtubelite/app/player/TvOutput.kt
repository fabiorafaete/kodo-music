package com.youtubelite.app.player

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.youtubelite.app.data.VideoStream
import com.youtubelite.app.text.InterfaceText
import com.youtubelite.app.tv.DlnaTv
import com.youtubelite.app.tv.LanHttp
import com.youtubelite.app.tv.TvCast
import com.youtubelite.app.tv.TvServer
import com.youtubelite.app.tv.TvSource
import com.youtubelite.app.tv.TvTrack
import com.youtubelite.app.tv.TvVideo
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
        fun onTvUnavailable()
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

    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kodo:tv").apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION") // the newer mode only works with the screen on
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kodo:tv").apply { setReferenceCounted(false) }

    val cast = TvCast(scope, object : TvCast.Events {
        override fun prepare(id: String) = prepareVideo(id)
        override fun onChange() = events.onTvChanged()
        override fun onEnded() = events.onTvEnded()
        override fun onUnavailable(failure: Exception) = events.onTvUnavailable()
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

    /** Back to the phone. Returns the moment where the video was. */
    fun stop(): Long {
        opening?.cancel()
        return cast.stop().also { release() }
    }

    private fun release() {
        server?.close()
        server = null
        awake.release()
        wifi.release()
    }

    private fun prepareVideo(trackUrl: String): TvCast.Prepared {
        val name = title
        val (streams, seconds) = resolver.files(trackUrl)
        val (picture, sound) = TvFiles.choose(streams, quality()) ?: throw NoPictureException()
        val video = TvVideo.open(track(picture), track(sound), Pieces(trackUrl))
        val address = server?.publish(video) ?: throw IOException("closed")
        return TvCast.Prepared(address, name, video.size, (seconds * 1_000).toLong())
    }

    private fun track(s: VideoStream): TvTrack =
        TvTrack(s.itag, TvFiles.range(s.init).second.toInt() + 1, TvFiles.range(s.index).first, TvFiles.range(s.index).second)

    /** The addresses expire in the middle of a long video: a refusal asks for new ones, as in the phone. */
    private inner class Pieces(private val trackUrl: String) : TvSource {
        override fun open(itag: Int, from: Long, size: Long): DataSourceInputStream {
            val spec = DataSpec(TrackMediaItems.fileUri(trackUrl, itag), from, size)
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

    private companion object {
        /** A forgotten TV does not keep the phone awake for days. */
        const val MAX_HOURS_MS = 12 * 60 * 60 * 1_000L
    }
}

/** Which files go to a TV: the formats that all of them open. */
object TvFiles {
    /** The TV cannot change the resolution by itself in the middle, so the automatic choice is one that any Wi-Fi carries. */
    private const val AUTOMATIC = 720

    fun choose(streams: List<VideoStream>, wanted: Int): Pair<VideoStream, VideoStream>? {
        val pictures = streams.filter { it.isPicture && it.mime == "video/mp4" && it.codecs.startsWith("avc1") }
        val sound = streams.firstOrNull { !it.isPicture && it.mime == "audio/mp4" && it.codecs.startsWith("mp4a") }
        val names = pictures.map { VideoQuality.nameOf("${it.itag}", it.width, it.height) }
        val index = VideoQuality.pick(names, if (wanted == VideoQuality.AUTO) AUTOMATIC else wanted)
        return if (index < 0 || sound == null) null else pictures[index] to sound
    }

    /** "741-1200", first and last. */
    fun range(text: String): Pair<Long, Long> {
        val (first, last) = text.split('-').mapNotNull { it.trim().toLongOrNull() }.takeIf { it.size == 2 }
            ?: throw IOException("strange range")
        return first to last
    }
}
