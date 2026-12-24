package com.youtubelite.app.download

import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.text.InterfaceText
import java.security.MessageDigest

/** PAUSED: stopped by the person, partial file kept. FAILED: out of attempts, partial file kept. */
enum class DownloadState { QUEUED, RUNNING, PAUSED, FAILED, DONE }

data class DownloadTask(
    val track: TrackItem,
    val fromPlaylist: Boolean = false,
    val state: DownloadState = DownloadState.QUEUED,
    val bytes: Long = 0,
    val total: Long = 0,
    val attempts: Int = 0,
    /** The queue does not try again before this moment. */
    val retryAt: Long = 0,
    /** The previous address was refused or came broken: ask the library for another one. */
    val needsOtherSource: Boolean = false,
    val error: String = ""
) {
    /** Also the name of the temporary file, so only letters, digits, `-` and `_`. */
    val id: String = if (VIDEO_ID.matches(track.id)) track.id else sha1(track.url)

    val isActive: Boolean get() = state == DownloadState.QUEUED || state == DownloadState.RUNNING
    val isUnfinished: Boolean get() = state == DownloadState.PAUSED || state == DownloadState.FAILED

    val fraction: Float get() = when {
        state == DownloadState.DONE -> 1f
        total > 0 -> (bytes.toFloat() / total).coerceIn(0f, 1f)
        else -> 0f
    }

    private companion object {
        val VIDEO_ID = Regex("[\\w-]{11}")
        fun sha1(text: String): String = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/** Summary of the queue, ready for the screen and the notification. */
data class DownloadProgress(
    val active: Boolean = false,
    /** Something is being transferred now; false while waiting for the network or the next attempt. */
    val running: Boolean = false,
    val totalCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val pausedCount: Int = 0,
    val percent: Int = 0,
    val message: String = ""
) {
    val unfinishedCount: Int get() = failedCount + pausedCount

    companion object {
        fun of(tasks: List<DownloadTask>, net: NetState, wifiOnly: Boolean): DownloadProgress {
            if (tasks.isEmpty()) return DownloadProgress()
            val running = tasks.filter { it.state == DownloadState.RUNNING }
            val active = tasks.any { it.isActive }
            val done = tasks.count { it.state == DownloadState.DONE }
            val failed = tasks.count { it.state == DownloadState.FAILED }
            val paused = tasks.count { it.state == DownloadState.PAUSED }
            val n = tasks.size
            val message = when {
                running.size == 1 -> 
                    InterfaceText.downloadingOne((done + failed + paused + 1).coerceAtMost(n), n, running[0].track.title)
                running.isNotEmpty() -> InterfaceText.downloadingMany(running.size, done, n)
                active && !net.online -> InterfaceText.WAITING_NETWORK
                active && wifiOnly && !net.wifi && tasks.none { it.state == DownloadState.QUEUED && !it.fromPlaylist } ->
                    InterfaceText.waitingWifi(done, n)
                active -> InterfaceText.retryingSoon(done, n)
                else -> InterfaceText.downloadSummary(done, failed, paused)
            }
            return DownloadProgress(
                active = active,
                running = running.isNotEmpty(),
                totalCount = n,
                completedCount = done,
                failedCount = failed,
                pausedCount = paused,
                percent = (tasks.sumOf { it.fraction.toDouble() } * 100 / n).toInt().coerceIn(0, 100),
                message = message
            )
        }
    }
}

data class NetState(val online: Boolean, val wifi: Boolean)

/** Why a download did not finish; decides whether and how to try again. */
class DownloadException(
    val kind: Kind,
    message: String,
    val retryAfterSec: Int = 0,
    cause: Throwable? = null
) : Exception(message, cause) {
    enum class Kind {
        /** Unstable network: try again from where it stopped. */
        NETWORK,

        /** Expired or refused address, or a broken file: try another source. */
        BAD_SOURCE,

        /** No point in insisting (video removed, no space, account required). */
        PERMANENT
    }
}

object DownloadRetry {
    const val MAX_ATTEMPTS = 5
    private const val MAX_DELAY_MS = 60_000L

    /** 2, 4, 8, 16... seconds, or what the server asks for, if longer. */
    fun delayMs(attempt: Int, retryAfterSec: Int = 0): Long =
        (1_000L shl attempt.coerceIn(1, 6)).coerceAtLeast(retryAfterSec * 1_000L).coerceAtMost(
            maxOf(MAX_DELAY_MS, retryAfterSec.coerceAtMost(600) * 1_000L)
        )
}
