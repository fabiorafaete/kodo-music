package com.kodomusic.app.tv

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What a TV is showing for the app. */
data class TvState(
    val name: String,
    /** The person wants it playing: also true while the TV is still opening the video. */
    val playing: Boolean = true,
    val loading: Boolean = true,
    val positionMs: Long = 0,
    val volume: Int = 0
)

/**
 * Keeps a video in a TV: sends it, and then asks the TV every second what it is doing. The answer rules, so pausing or
 * seeking with the remote control of the TV is seen here as if it were done in the phone.
 */
class TvCast(
    private val scope: CoroutineScope,
    private val events: Events,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    interface Events {
        /** Prepares the video for the TV and returns its address. Runs outside the main thread. */
        fun prepare(id: String): Prepared
        fun onChange()
        /** This video cannot be sent, but the TV is fine: another one may be. */
        fun onUnavailable(failure: Exception)
        /** The video ended by itself. */
        fun onEnded()
        /** Not in the TV any more, by a failure or by someone at the TV. Goes on from [positionMs] if wanted. */
        fun onLeft(positionMs: Long, failure: Throwable?)
    }

    class Prepared(
        val address: String, val title: String, val size: Long, val durationMs: Long, val type: String = "video/mp4"
    )

    private var link: TvLink? = null
    private var video: Job? = null
    private var id = ""
    private var seeking: Job? = null
    private val sending = Mutex()
    private var address = ""
    private var saidAt = 0L

    /** A broadcast has no moments to go to, and after a pause it comes back at the present. */
    private var live = false
    private var orderedAt = NEVER

    var state: TvState? = null
        private set

    /** Of the video in the TV; 0 while it is not known. */
    var durationMs = 0L
        private set

    /** Between two answers of the TV, the time goes on by itself. */
    val positionMs: Long
        get() = state?.let {
            if (it.playing && !it.loading) (it.positionMs + now() - saidAt).let { p -> if (durationMs > 0) minOf(p, durationMs) else p }
            else it.positionMs
        } ?: 0

    fun start(link: TvLink, name: String) {
        this.link = link
        change(TvState(name))
        scope.launch {
            val volume = runCatching { withContext(io) { link.volume() } }.getOrNull() ?: return@launch
            state?.let { change(it.copy(volume = volume)) }
        }
    }

    /** Another video. With [playing] false it is only sent when the person asks to play. */
    fun load(id: String, fromMs: Long, playing: Boolean) {
        val link = link ?: return
        this.id = id
        val before = video
        before?.cancel()
        seeking?.cancel()
        address = ""
        durationMs = 0
        live = false
        state?.let { change(it.copy(playing = playing, loading = playing, positionMs = fromMs)) }
        if (!playing) {
            video = null
            scope.launch(io) {
                before?.join()
                runCatching { link.stop() }
            }
            return
        }
        video = scope.launch {
            before?.join() // orders of two videos must not mix
            // What was playing goes silent at once: the person hears that the order arrived.
            if (before != null) withContext(io) { runCatching { link.pause() } }
            val ready = try {
                withContext(io) { events.prepare(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Alone, for the next video to start its own.
                scope.launch { events.onUnavailable(e) }
                return@launch
            }
            try {
                if (show(link, ready, fromMs)) follow(link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                leave(e)
            }
        }
    }

    /** False when there is nothing to follow, because the person paused a broadcast before it appeared. */
    private suspend fun show(link: TvLink, ready: Prepared, fromMs: Long): Boolean {
        durationMs = ready.durationMs
        live = ready.size == TvFile.ENDLESS
        withContext(io) {
            runCatching { link.stop() } // some TVs refuse a new video over another
            link.load(ready.address, ready.title, ready.type, ready.size, ready.durationMs)
            ensureActive() // it may have waited for the person to allow it at the TV
            link.play()
        }
        address = ready.address
        var waited = 0L
        while (withContext(io) { link.status() }.state != TvStatus.State.PLAYING) {
            if (waited >= OPEN_MS) throw IOException("the TV did not open it")
            delay(OPENING_MS)
            waited += OPENING_MS
        }
        if (live && state?.playing == false) { // TVs do not pause a broadcast
            withContext(io) { link.stop() }
            val stopped = state ?: return false
            if (!stopped.playing) {
                video = null
                said(stopped.copy(loading = false, positionMs = 0))
                return false
            }
            // Asked to play again meanwhile.
            scope.launch { load(id, 0, playing = true) }
            return false
        }
        // Only a TV already playing accepts to go to another moment, which the person may have changed meanwhile.
        val wanted = if (live) 0 else state?.positionMs ?: fromMs
        if (wanted > MIN_SEEK_MS) runCatching { withContext(io) { link.seek(wanted) } }
        if (state?.playing == false) withContext(io) { link.pause() }
        orderedAt = now()
        said(state?.copy(loading = false, positionMs = wanted) ?: return false)
        return true
    }

    private suspend fun follow(link: TvLink) {
        var failures = 0
        while (scope.isActive) {
            delay(ASK_MS)
            val asked = now()
            val status = try {
                withContext(io) { link.status() }.also { failures = 0 }
            } catch (e: IOException) {
                if (++failures >= MAX_FAILURES) throw e
                continue
            }
            // An answer from before the last order would undo it on the screen.
            if (asked - orderedAt < SETTLE_MS) continue
            val before = state ?: return
            when (TvRules.next(before, positionMs, durationMs, status, address)) {
                TvRules.Next.FOLLOW -> said(
                    before.copy(
                        playing = status.state != TvStatus.State.PAUSED, loading = status.state == TvStatus.State.LOADING,
                        positionMs = status.positionMs
                    )
                )
                TvRules.Next.ENDED -> {
                    scope.launch { events.onEnded() } // alone, as above
                    return
                }
                TvRules.Next.LEFT -> return leave(null)
            }
        }
    }

    fun setPlaying(on: Boolean) {
        val before = state ?: return
        if (on && video == null) return load(id, positionMs, playing = true)
        if (!on && live && !before.loading) return load(id, 0, playing = false)
        said(before.copy(playing = on, positionMs = positionMs))
        if (!before.loading) order { if (on) it.play() else it.pause() }
    }

    fun seek(toMs: Long) {
        val before = state ?: return
        if (live) return
        said(before.copy(positionMs = toMs))
        seeking?.cancel()
        if (before.loading || video == null) return
        orderedAt = now()
        // A TV that is still going to a moment ignores another one: of many quick touches only the last is sent.
        seeking = scope.launch {
            delay(GATHER_MS)
            order { it.seek(toMs) }
        }
    }

    fun setVolume(volume: Int) {
        val wanted = volume.coerceIn(0, MAX_VOLUME)
        change((state ?: return).copy(volume = wanted))
        order { it.setVolume(wanted) }
    }

    /** By the person, in the phone. Returns the moment where it was. */
    fun stop(): Long {
        val at = positionMs
        val old = link ?: return at
        val last = video
        forget()
        scope.launch(io) {
            last?.join() // or an order still on its way would play it again
            runCatching { old.stop() }
        }
        return at
    }

    private fun leave(failure: Throwable?) {
        val at = positionMs
        forget()
        events.onLeft(at, failure)
    }

    private fun forget() {
        video?.cancel()
        video = null
        seeking?.cancel()
        link = null
        address = ""
        state = null
    }

    /** One at a time, in the order of the person. One that fails is not repeated: the next answer shows what the TV is really doing. */
    private fun order(what: (TvLink) -> Unit) {
        val link = link ?: return
        orderedAt = now()
        scope.launch {
            sending.withLock { withContext(io) { runCatching { what(link) } } }
            orderedAt = now()
        }
    }

    private fun said(next: TvState) {
        saidAt = now()
        change(next)
    }

    private fun change(next: TvState) {
        state = next
        events.onChange()
    }

    companion object {
        const val MAX_VOLUME = 100
        private const val NEVER = Long.MIN_VALUE / 2
        private const val ASK_MS = 1_000L
        private const val OPENING_MS = 250L
        private const val GATHER_MS = 300L
        private const val SETTLE_MS = 1_500L
        private const val OPEN_MS = 30_000L
        private const val MIN_SEEK_MS = 3_000L
        private const val MAX_FAILURES = 6
    }
}

/** What an answer of the TV means. */
object TvRules {
    enum class Next { FOLLOW, ENDED, LEFT }

    private const val END_MS = 6_000L

    fun next(before: TvState, positionMs: Long, durationMs: Long, status: TvStatus, address: String): Next = when {
        // Another app or another person put something else in the TV.
        status.address.isNotBlank() && address.isNotBlank() && !same(status.address, address) -> Next.LEFT
        status.state != TvStatus.State.STOPPED -> Next.FOLLOW
        before.playing && durationMs > 0 && positionMs >= durationMs - END_MS -> Next.ENDED
        else -> Next.LEFT
    }

    /** Some TVs change how the address is written, but not the secret at its end. */
    private fun same(a: String, b: String) = a.substringAfterLast('/') == b.substringAfterLast('/')
}
