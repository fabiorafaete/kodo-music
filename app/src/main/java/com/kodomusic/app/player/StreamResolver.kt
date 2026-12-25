package com.kodomusic.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.kodomusic.app.data.ExtractResult
import com.kodomusic.app.data.NativeError
import com.kodomusic.app.text.InterfaceText
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class StreamUnavailableException(val code: Int, message: String) : IOException(message)

/** The address is an HLS list (live): it needs another reader of the player. */
class HlsStreamException : IOException("HLS")

/** Replaces the internal address of the song with the real one when the player opens it. */
@OptIn(UnstableApi::class)
class StreamResolver(
    /** File of the song on the phone, if it was downloaded. */
    private val localUri: (String) -> String?,
    private val extract: (String) -> ExtractResult,
    /** How loud the downloaded song is, as [ExtractResult.loudnessDb]. */
    private val localLoudness: (String) -> Double = { 0.0 }
) : ResolvingDataSource.Resolver {
    private val refusals = ConcurrentHashMap<String, Int>()
    private val loudness = ConcurrentHashMap<String, Double>()
    private val clearer = ConcurrentHashMap<String, Boolean>()
    private val stale = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var hlsHeaders: Map<String, String> = emptyMap()

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val trackUrl = TrackMediaItems.trackUrl(dataSpec.uri)
            ?: return dataSpec.withAdditionalHeaders(hlsHeaders)
        val itag = TrackMediaItems.itag(dataSpec.uri)
        if (itag == null) localUri(trackUrl)?.let {
            loudness[trackUrl] = localLoudness(trackUrl)
            return dataSpec.buildUpon().setUri(it).build()
        }
        val fresh = stale.contains(trackUrl)
        val res = open(trackUrl)
        if (itag != null) {
            val file = (if (itag == TvFiles.WHOLE) TvFiles.whole(res) else res.streams.find { it.itag == itag }?.url)
                ?: throw StreamUnavailableException(NativeError.NO_MEDIA, InterfaceText.SONG_UNAVAILABLE)
            // What was already there asks for many parts at once. See [TvOutput].
            return dataSpec.withUri(Uri.parse(file)).withAdditionalHeaders(headersOf(res))
        }
        val high = SoundChoice.useHigh(
            before = clearer[trackUrl], available = res.urlAudioHigh.isNotBlank(),
            fromStart = dataSpec.position == 0L, refused = fresh
        )
        clearer[trackUrl] = high
        val address = when {
            TrackMediaItems.hasVideo(dataSpec.uri) && RetryRules.isHls(res.urlVideo) -> res.urlVideo
            high -> res.urlAudioHigh
            else -> res.urlAudio.ifBlank { res.urlVideo }
        }
        if (address.isBlank()) throw StreamUnavailableException(NativeError.NO_MEDIA, InterfaceText.SONG_UNAVAILABLE)
        val headers = headersOf(res)
        val expectsLive = TrackMediaItems.isLive(dataSpec.uri)
        if (RetryRules.isHls(address)) {
            hlsHeaders = headers
            if (!expectsLive) throw HlsStreamException()
        } else if (expectsLive) {
            throw StreamUnavailableException(NativeError.NO_MEDIA, InterfaceText.LIVE_ENDED)
        }
        return dataSpec.buildUpon().setUri(address).setHttpRequestHeaders(headers).build()
    }

    /** The description of a video, with every resolution. See [VideoManifest]. */
    fun describe(uri: Uri): String {
        val trackUrl = TrackMediaItems.trackUrl(uri) ?: throw NoPictureException()
        val res = open(trackUrl)
        if (res.streams.isEmpty() && RetryRules.isHls(res.urlAudio.ifBlank { res.urlVideo })) throw HlsStreamException()
        return VideoManifest.of(
            res.streams, clearerSound = clearer[trackUrl] != false,
            seconds = VideoManifest.seconds(res.streams, res.durationSec)
        ) { TrackMediaItems.fileUri(trackUrl, it).toString() } ?: throw NoPictureException()
    }

    /** Every file of a video. */
    fun files(trackUrl: String): ExtractResult = open(trackUrl)

    private fun open(trackUrl: String): ExtractResult {
        val fresh = stale.contains(trackUrl)
        val res = extract(if (fresh) RetryRules.retryUrl(trackUrl, refusals[trackUrl] ?: 1) else trackUrl)
        if (!res.ok) {
            throw StreamUnavailableException(
                res.errorCode, NativeError.message(res.errorCode, res.errorDetail)
            )
        }
        stale.remove(trackUrl)
        loudness[trackUrl] = res.loudnessDb
        return res
    }

    private fun headersOf(res: ExtractResult) = res.headers.filter { it.key.isNotBlank() && it.value.isNotBlank() }

    /** How loud a song that was already opened is; 0 when unknown. */
    fun loudnessOf(uri: Uri?): Double = uri?.let(TrackMediaItems::trackUrl)?.let(loudness::get) ?: 0.0

    /** The native library keeps the answer: opening this song later does not wait for it. */
    fun warmUp(uri: Uri) {
        TrackMediaItems.trackUrl(uri)?.let(::warmUp)
    }

    /** Null when there was nothing to ask: the song is on the phone. */
    fun warmUp(trackUrl: String): ExtractResult? =
        if (localUri(trackUrl) == null) runCatching { extract(trackUrl) }.getOrNull() else null

    /** The server refused the address: next time, ask for another one instead of the cached one. */
    fun onRefused(uri: Uri) {
        val trackUrl = TrackMediaItems.trackUrl(uri) ?: return
        refusals.merge(trackUrl, 1, Int::plus)
        stale.add(trackUrl)
    }

    fun onPlaying(uri: Uri?) {
        val trackUrl = uri?.let(TrackMediaItems::trackUrl) ?: return
        refusals.remove(trackUrl)
    }
}

/** Which of the two files of a song to play: the clearer one or the usual one, which was checked. */
object SoundChoice {
    /**
     * The player opens the same song many times, each from where it needs. They must be of the same file: only from the
     * start, after a refusal, can it go to the usual one, and then it stays there.
     */
    fun useHigh(before: Boolean?, available: Boolean, fromStart: Boolean, refused: Boolean): Boolean =
        available && before != false && !(refused && fromStart)
}

/** Retry decisions, without Android, so that they can be tested. */
object RetryRules {
    const val MAX_REFUSALS = 3
    /** With waits of up to 15 s, covers several minutes offline (elevator, tunnel, changing Wi-Fi). */
    const val MAX_NETWORK_RETRIES = 30
    private const val MAX_DELAY_MS = 15_000L

    fun networkDelayMs(errorCount: Int): Long? =
        if (errorCount > MAX_NETWORK_RETRIES) null
        else (1_000L shl (errorCount - 1).coerceIn(0, 4)).coerceAtMost(MAX_DELAY_MS)

    fun refusalDelayMs(errorCount: Int): Long? = if (errorCount > MAX_REFUSALS) null else 300L

    fun isRefusal(httpStatus: Int): Boolean = httpStatus in intArrayOf(401, 403, 404, 410)

    /** The native library reads `ytl_alt` as "the last one failed, try another way". */
    fun retryUrl(url: String, attempt: Int): String =
        url + (if ('?' in url) '&' else '?') + "ytl_alt=" + attempt.coerceIn(1, 9)

    fun isHls(url: String): Boolean =
        url.substringBefore('?').contains(".m3u8") || url.contains("/manifest/hls")
}

@OptIn(UnstableApi::class)
class StreamErrorPolicy(private val onRefused: (Uri) -> Unit) : DefaultLoadErrorHandlingPolicy() {

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = info.exception
        val delay = when {
            error is HlsStreamException || error is NoPictureException -> null
            error is StreamUnavailableException ->
                if (NativeError.isTransient(error.code)) RetryRules.networkDelayMs(info.errorCount) else null
            error is HttpDataSource.InvalidResponseCodeException && RetryRules.isRefusal(error.responseCode) -> {
                onRefused(info.loadEventInfo.dataSpec.uri)
                RetryRules.refusalDelayMs(info.errorCount)
            }
            error is HttpDataSource.HttpDataSourceException -> RetryRules.networkDelayMs(info.errorCount)
            else -> return super.getRetryDelayMsFor(info)
        }
        return delay ?: androidx.media3.common.C.TIME_UNSET
    }

    /** A refused address is asked again; without this, the player would only leave that resolution out. */
    override fun getFallbackSelectionFor(
        options: LoadErrorHandlingPolicy.FallbackOptions,
        info: LoadErrorHandlingPolicy.LoadErrorInfo
    ): LoadErrorHandlingPolicy.FallbackSelection? {
        val refused = (info.exception as? HttpDataSource.InvalidResponseCodeException)
            ?.let { RetryRules.isRefusal(it.responseCode) } == true
        return if (refused && info.errorCount <= RetryRules.MAX_REFUSALS) null
        else super.getFallbackSelectionFor(options, info)
    }

    // While another attempt is scheduled, the player waits instead of giving up on the song.
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = RetryRules.MAX_NETWORK_RETRIES
}
