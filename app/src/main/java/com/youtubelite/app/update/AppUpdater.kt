package com.youtubelite.app.update

import android.content.Intent
import com.youtubelite.app.download.DownloadException
import com.youtubelite.app.download.DownloadRetry
import com.youtubelite.app.download.RangeDownloader
import com.youtubelite.app.settings.AppSettings
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.security.MessageDigest

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class Available(val release: Release) : UpdateState

    /** The person must allow this app to install packages; then [AppUpdater.download] is called again. */
    data class NeedsPermission(val release: Release) : UpdateState
    data class Downloading(val release: Release, val received: Long = 0, val total: Long = 0) : UpdateState {
        val percent: Int get() = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else 0
    }
    data class Working(val message: String) : UpdateState

    /** Android wants the person to confirm: open [screen]. */
    data class Confirm(val screen: Intent) : UpdateState

    /** The end of something the person asked for, well or not. */
    data class Message(val text: String) : UpdateState
}

/** Whether a downloaded file is a newer version of this very app, signed with the same key. */
fun interface UpdateVerifier {
    fun isTrusted(apk: File): Boolean
}

interface UpdateInstaller {
    val isAllowed: Boolean

    /** The result comes back through [AppUpdater.onInstallResult]. */
    @Throws(IOException::class)
    fun install(apk: File)
}

/**
 * Finds, downloads, checks and installs a new version. Android swaps the app at once or not at all and
 * only accepts the same signing key, so there is nothing to rename or undo here.
 */
class AppUpdater(
    private val scope: CoroutineScope,
    private val currentVersion: String,
    private val source: GitHubReleases,
    private val settings: AppSettings,
    private val dir: File,
    private val verifier: UpdateVerifier,
    private val installer: UpdateInstaller,
    private val http: RangeDownloader = RangeDownloader(),
    private val retryDelayMs: (Int) -> Long = { DownloadRetry.delayMs(it) },
    private val now: () -> Long = System::currentTimeMillis
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    /** On start: silent unless there is something new, and not more than once every few hours. */
    fun checkQuietly() {
        if (now() - settings.lastUpdateCheckMs in 0 until CHECK_EVERY_MS) return
        check(manual = false)
    }

    fun check(manual: Boolean) = start {
        if (manual) _state.value = UpdateState.Checking
        val channel = settings.updateChannel
        val newest = try {
            Release.newest(Release.parseAll(source.list()), channel)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            finish(manual, InterfaceText.UPDATE_CHECK_FAILED)
            return@start
        }
        settings.lastUpdateCheckMs = now()
        val current = SemVer.parse(currentVersion)
        when {
            newest == null || current == null || SemVer.parse(newest.version)!! <= current -> finish(
                manual,
                if (channel == UpdateChannel.STABLE && current?.isPreRelease == true) InterfaceText.UPDATE_CURRENT_ALPHA
                else InterfaceText.UPDATE_CURRENT
            )
            !newest.isComplete -> finish(manual, InterfaceText.UPDATE_INCOMPLETE)
            !manual && newest.version == settings.skippedVersion -> finish(false, "")
            else -> _state.value = UpdateState.Available(newest)
        }
    }

    fun skip(release: Release) {
        settings.skippedVersion = release.version
        dismiss()
    }

    fun dismiss() {
        _state.value = UpdateState.Idle
    }

    fun download(release: Release) {
        // Asked before downloading: on some versions Android closes the app when this changes.
        if (!installer.isAllowed) {
            _state.value = UpdateState.NeedsPermission(release)
            return
        }
        start {
            _state.value = UpdateState.Downloading(release)
            try {
                val apk = fetch(release)
                _state.value = UpdateState.Working(InterfaceText.UPDATE_INSTALLING)
                installer.install(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadException) {
                _state.value = UpdateState.Message(e.message.orEmpty())
            } catch (_: Exception) {
                _state.value = UpdateState.Message(InterfaceText.UPDATE_REFUSED)
            }
        }
    }

    /** What was downloaded stays, and the next attempt continues from there. */
    fun cancel() {
        job?.cancel()
        _state.value = UpdateState.Message(InterfaceText.UPDATE_CANCELED)
    }

    fun onConfirmationNeeded(screen: Intent) {
        _state.value = UpdateState.Confirm(screen)
    }

    /** The confirmation screen is open; the answer comes in [onInstallResult]. */
    fun onConfirmationShown() {
        _state.value = UpdateState.Working(InterfaceText.UPDATE_CONFIRM)
    }

    fun onInstallResult(canceled: Boolean) {
        _state.value = UpdateState.Message(if (canceled) InterfaceText.UPDATE_CANCELED else InterfaceText.UPDATE_REFUSED)
    }

    fun deleteDownloads() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun fetch(release: Release): File {
        dir.mkdirs()
        val file = File(dir, "${release.version}.apk")
        dir.listFiles()?.filter { it != file }?.forEach { it.delete() }

        val sums = attempt { Checksums.parse(source.text(release.checksumsUrl)) }
        val expected = sums.hashes[Release.APK_NAME]
        if (sums.version != release.version || expected == null) throw untrusted(file)

        attempt {
            http.download(release.apkUrl, emptyMap(), file) { bytes, total ->
                val before = _state.value as? UpdateState.Downloading
                val next = UpdateState.Downloading(release, bytes, total)
                if (before != null && before.percent != next.percent || before?.total != total) _state.value = next
            }
        }
        _state.value = UpdateState.Working(InterfaceText.UPDATE_VERIFYING)
        if (sha256(file) != expected || !verifier.isTrusted(file)) throw untrusted(file)
        return file
    }

    private fun untrusted(file: File): DownloadException {
        file.delete()
        return DownloadException(DownloadException.Kind.PERMANENT, InterfaceText.UPDATE_NOT_TRUSTED)
    }

    private suspend fun <T> attempt(work: suspend () -> T): T {
        for (n in 1 until DownloadRetry.MAX_ATTEMPTS) {
            try {
                return work()
            } catch (e: DownloadException) {
                if (e.kind == DownloadException.Kind.PERMANENT) throw e
            } catch (_: IOException) {
                // Unstable network: try again below.
            }
            delay(retryDelayMs(n))
        }
        return try {
            work()
        } catch (e: IOException) {
            throw DownloadException(DownloadException.Kind.NETWORK, InterfaceText.CONNECTION_DROPPED, cause = e)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun finish(manual: Boolean, message: String) {
        _state.value = if (manual) UpdateState.Message(message) else UpdateState.Idle
    }

    /** One thing at a time: a second request while something runs is ignored. */
    @Synchronized
    private fun start(work: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { work() }
    }

    private companion object {
        const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L
    }
}
