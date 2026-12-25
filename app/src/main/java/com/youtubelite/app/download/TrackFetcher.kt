package com.youtubelite.app.download

import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadException.Kind
import com.youtubelite.app.player.RetryRules
import com.youtubelite.app.text.InterfaceText
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Downloads a whole song or throws `DownloadException`. */
interface Fetcher {
    suspend fun fetch(task: DownloadTask, onProgress: (bytes: Long, total: Long) -> Unit)

    /** Deletes what was left half done. */
    fun discard(id: String)
}

/** Delivers the finished file to the destination folder. */
interface Publisher {
    /** False when the content is not an audio that plays to the end. */
    fun isPlayable(file: File, expectedSec: Long): Boolean

    /** Returns the address of the file on the phone. */
    @Throws(IOException::class)
    fun publish(file: File, title: String, type: AudioType): String
}

class TrackFetcher(
    private val extract: (String) -> ExtractResult,
    private val publisher: Publisher,
    private val dir: File,
    private val http: RangeDownloader = RangeDownloader(),
    private val onPublished: (track: TrackItem, uri: String, loudnessDb: Double) -> Unit = { _, _, _ -> }
) : Fetcher {

    override suspend fun fetch(task: DownloadTask, onProgress: (Long, Long) -> Unit) {
        dir.mkdirs()
        val source = resolve(task)
        currentCoroutineContext().ensureActive()

        val part = partOf(task.id)
        val mark = markOf(task.id)
        val address = source.urlAudio.ifBlank { source.urlVideo }
        val fingerprint = fingerprint(address)
        // Resuming only works if the other side has exactly the same file.
        if (!mark.exists() || mark.readText() != fingerprint) {
            part.delete()
            mark.writeText(fingerprint)
        }
        http.download(address, source.headers, part, onProgress)

        val type = AudioFiles.detect(part)
        if (type == null || !publisher.isPlayable(part, source.durationSec)) {
            discard(task.id)
            throw DownloadException(Kind.BAD_SOURCE, InterfaceText.BROKEN_FILE)
        }
        currentCoroutineContext().ensureActive()
        try {
            onPublished(task.track, publisher.publish(part, task.track.title, type), source.loudnessDb)
        } catch (e: IOException) {
            throw DownloadException(Kind.PERMANENT, InterfaceText.CANNOT_WRITE, cause = e)
        }
        discard(task.id)
    }

    override fun discard(id: String) {
        partOf(id).delete()
        markOf(id).delete()
    }

    private fun partOf(id: String) = File(dir, "$id.part")
    private fun markOf(id: String) = File(dir, "$id.src")

    private fun resolve(task: DownloadTask): ExtractResult {
        val url = task.track.url
        val first = extracted(if (task.needsOtherSource) RetryRules.retryUrl(url, task.attempts) else url)
        if (hasGoodAudio(first)) return first
        // Only a video, or the audio for slow connections, came: before downloading it, look for a better one.
        val other = runCatching { extracted(RetryRules.retryUrl(url, task.attempts + 1)) }.getOrNull()
        val found = listOfNotNull(first, other)
        val best = found.find(::hasGoodAudio) ?: found.find { it.urlAudio.isNotBlank() } ?: first
        val address = best.urlAudio.ifBlank { best.urlVideo }
        if (address.isBlank()) throw DownloadException(Kind.PERMANENT, InterfaceText.SONG_UNAVAILABLE)
        if (RetryRules.isHls(address)) {
            throw DownloadException(Kind.PERMANENT, InterfaceText.LIVE_NOT_DOWNLOADABLE)
        }
        return best
    }

    private fun extracted(url: String): ExtractResult {
        val res = extract(url)
        if (res.ok) return res
        val kind = when {
            NativeError.isTransient(res.errorCode) -> Kind.NETWORK
            res.errorCode in RETRY_ELSEWHERE -> Kind.BAD_SOURCE
            else -> Kind.PERMANENT
        }
        val message = NativeError.message(res.errorCode, res.errorDetail).ifBlank { InterfaceText.SONG_UNAVAILABLE }
        throw DownloadException(kind, message, res.retryAfterSec)
    }

    companion object {
        private val RETRY_ELSEWHERE = setOf(
            NativeError.SSL_TLS, NativeError.HTTP_FORBIDDEN, NativeError.CAPTCHA,
            NativeError.PARSE_FAILED, NativeError.INTERNAL
        )

        /** Formats of YouTube with 70 kbps or less. The usual one, 140, is AAC of 128 kbps. */
        private val LOW_RATE = setOf("139", "249", "250", "599", "600")
        private val ITAG = Regex("""[?&]itag=(\d+)""")

        private fun hasGoodAudio(source: ExtractResult): Boolean =
            source.urlAudio.isNotBlank() && ITAG.find(source.urlAudio)?.groupValues?.get(1) !in LOW_RATE

        /** The address changes on every request; format, size and version identify the file. */
        fun fingerprint(address: String): String {
            val query = address.substringAfter('?', "").split('&')
            val parts = listOf("itag", "clen", "lmt").map { key -> query.find { it.startsWith("$key=") }.orEmpty() }
            return if (parts.any { it.startsWith("clen=") }) parts.joinToString("&") else address
        }
    }
}
