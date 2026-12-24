package com.youtubelite.app.download

import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadException.Kind
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Download queue: a few songs at a time, each independent of the others. One that fails goes back to
 * the queue with a growing delay, without holding up the rest.
 */
class DownloadEngine(
    private val scope: CoroutineScope,
    private val fetcher: Fetcher,
    private val store: DownloadStore,
    private val network: StateFlow<NetState>,
    private val parallel: () -> Int = { PARALLEL_DOWNLOADS },
    private val wifiOnly: () -> Boolean,
    private val retryDelayMs: (attempt: Int, retryAfterSec: Int) -> Long = DownloadRetry::delayMs,
    private val now: () -> Long = System::currentTimeMillis,
    /** There is work to do: time to make sure the foreground service is running. */
    private val onWork: () -> Unit = {}
) {
    private val lock = Any()
    private var list: List<DownloadTask> = store.load()
    private val jobs = HashMap<String, Job>()

    /** Canceled transfers that are still releasing the partial file. */
    private val closing = HashMap<String, Job>()
    private var started = false
    private var lastPublish = 0L

    private val _tasks = MutableStateFlow(list)
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _progress = MutableStateFlow(summary())
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

    /** Continues what a previous run left and starts following the network. */
    fun start() {
        synchronized(lock) {
            if (!started) {
                started = true
                scope.launch { network.collect { refresh() } }
            }
        }
        wake()
    }

    fun enqueue(tracks: List<TrackItem>, fromPlaylist: Boolean = false): Int {
        val added = synchronized(lock) {
            if (list.none { it.isActive }) list = list.filter { it.state != DownloadState.DONE }
            val wanted = tracks.filter { it.canDownload }.map { DownloadTask(it, fromPlaylist) }.distinctBy { it.id }
            val busy = list.filter { it.isActive }.mapTo(HashSet()) { it.id }
            val fresh = wanted.filter { it.id !in busy }
            val ids = fresh.mapTo(HashSet()) { it.id }
            // One that was paused or had failed goes back to the queue (and reuses the partial file).
            list = list.filter { it.id !in ids } + fresh
            changed()
            fresh.size
        }
        if (added > 0) start()
        return added
    }

    /** Stops everything. With `keepPartial`, resuming continues from where it stopped. */
    fun cancelAll(keepPartial: Boolean) = synchronized(lock) {
        val active = list.filter { it.isActive }.map { it.id }
        active.forEach { release(it, discard = !keepPartial) }
        list = if (keepPartial) list.map { if (it.isActive) it.copy(state = DownloadState.PAUSED, retryAt = 0) else it }
        else list.filterNot { it.isActive }
        changed()
    }

    fun remove(id: String) {
        synchronized(lock) {
            release(id, discard = true)
            list = list.filterNot { it.id == id }
            changed()
        }
        pump()
    }

    fun removeUnfinished() = synchronized(lock) {
        list.filter { it.isUnfinished }.forEach { release(it.id, discard = true) }
        list = list.filterNot { it.isUnfinished }
        changed()
    }

    /** All the paused and failed ones, or just one. */
    fun resume(id: String? = null) {
        synchronized(lock) {
            list = list.map {
                if (it.isUnfinished && (id == null || it.id == id)) {
                    it.copy(state = DownloadState.QUEUED, attempts = 0, retryAt = 0, error = "")
                } else it
            }
            changed()
        }
        start()
    }

    /** Closes the notice: forgets what finished or failed. Paused ones stay, because the person asked to keep them. */
    fun dismiss() = synchronized(lock) {
        list.filter { it.state == DownloadState.FAILED }.forEach { release(it.id, discard = true) }
        list = list.filter { it.isActive || it.state == DownloadState.PAUSED }
        changed()
    }

    /** Settings or network changed. */
    fun refresh() {
        synchronized(lock) {
            // Left Wi-Fi in the middle of a playlist: release and wait, without using up an attempt.
            list.filter { it.state == DownloadState.RUNNING && blockedByWifi(it) }.forEach { task ->
                release(task.id, discard = false)
                update(task.id) { it.copy(state = DownloadState.QUEUED) }
            }
            if (network.value.online) list = list.map { if (it.state == DownloadState.QUEUED) it.copy(retryAt = 0) else it }
            changed()
        }
        pump()
    }

    private fun wake() {
        if (_progress.value.active) onWork()
        pump()
    }

    private fun blockedByWifi(t: DownloadTask) = t.fromPlaylist && wifiOnly() && !network.value.wifi

    private fun pump() {
        val ready = synchronized(lock) {
            if (!started || !network.value.online) return
            val time = now()
            list.asSequence()
                .filter { it.state == DownloadState.QUEUED && it.retryAt <= time && !blockedByWifi(it) }
                .take((parallel() - jobs.size).coerceAtLeast(0))
                .toList()
                .map { task ->
                    val job = scope.launch(Dispatchers.IO, CoroutineStart.LAZY) { run(task) }
                    jobs[task.id] = job
                    update(task.id) { it.copy(state = DownloadState.RUNNING) }
                    job
                }
                .also { if (it.isNotEmpty()) changed() }
        }
        ready.forEach { it.start() }
    }

    private suspend fun CoroutineScope.run(task: DownloadTask) {
        val me = coroutineContext.job
        synchronized(lock) { closing[task.id] }?.join()
        try {
            fetcher.fetch(task) { bytes, total -> moved(me, task.id, bytes, total) }
            finish(me, task.id) { it.copy(state = DownloadState.DONE, error = "") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DownloadException) {
            failed(me, task, e)
        } catch (e: Exception) {
            failed(me, task, DownloadException(Kind.NETWORK, InterfaceText.DOWNLOAD_FAILED, cause = e))
        }
    }

    private fun failed(me: Job, task: DownloadTask, e: DownloadException) {
        // Being offline is not the fault of the song: wait, without using up an attempt.
        val offline = e.kind == Kind.NETWORK && !network.value.online
        val attempts = if (offline) task.attempts else task.attempts + 1
        if (!offline && (e.kind == Kind.PERMANENT || attempts >= DownloadRetry.MAX_ATTEMPTS)) {
            finish(me, task.id) { it.copy(state = DownloadState.FAILED, attempts = attempts, error = e.message.orEmpty()) }
            return
        }
        val wait = retryDelayMs(attempts.coerceAtLeast(1), e.retryAfterSec)
        val alive = finish(me, task.id) {
            it.copy(
                state = DownloadState.QUEUED,
                attempts = attempts,
                retryAt = now() + wait,
                needsOtherSource = e.kind == Kind.BAD_SOURCE,
                error = e.message.orEmpty()
            )
        }
        if (alive) scope.launch {
            delay(wait)
            pump()
        }
    }

    /** False if this job no longer counts (canceled or replaced by another). */
    private fun finish(me: Job, id: String, change: (DownloadTask) -> DownloadTask): Boolean {
        synchronized(lock) {
            if (jobs[id] !== me) return false
            jobs.remove(id)
            update(id, change)
            changed()
        }
        pump()
        return true
    }

    private fun moved(me: Job, id: String, bytes: Long, total: Long) = synchronized(lock) {
        if (jobs[id] !== me) return@synchronized
        update(id) { it.copy(bytes = bytes, total = total) }
        val time = now()
        if (time - lastPublish >= PUBLISH_EVERY_MS) {
            lastPublish = time
            publish()
        }
    }

    private fun release(id: String, discard: Boolean) {
        val job = jobs.remove(id)
        val previous = closing[id]
        if (job == null && previous == null && !discard) return
        job?.cancel()
        val cleanup = scope.launch(Dispatchers.IO, CoroutineStart.LAZY) {
            previous?.join()
            job?.join()
            if (discard) fetcher.discard(id)
        }
        closing[id] = cleanup
        cleanup.invokeOnCompletion { synchronized(lock) { if (closing[id] === cleanup) closing.remove(id) } }
        cleanup.start()
    }

    private fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        list = list.map { if (it.id == id) change(it) else it }
    }

    private fun changed() {
        store.save(list)
        publish()
    }

    private fun publish() {
        _tasks.value = list
        _progress.value = summary()
    }

    private fun summary() = DownloadProgress.of(list, network.value, wifiOnly())

    private companion object {
        const val PUBLISH_EVERY_MS = 400L

        /** More at once makes YouTube refuse, and does not finish a playlist sooner. */
        const val PARALLEL_DOWNLOADS = 2
    }
}
