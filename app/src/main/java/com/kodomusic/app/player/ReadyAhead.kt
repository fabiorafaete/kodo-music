package com.kodomusic.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.kodomusic.app.data.ExtractResult
import com.kodomusic.app.data.NativeError
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Asks in advance for the addresses of the next Shorts, which the native library then keeps for some minutes. The player only
 * gets the next one ready, and who skips several at once would wait for YouTube at each stop. Used from the main thread.
 */
class ReadyAhead(
    private val scope: CoroutineScope,
    private val background: CoroutineDispatcher = Dispatchers.IO,
    /** Null when there was nothing to ask. */
    private val ask: (String) -> ExtractResult?
) {
    private var waiting = ArrayDeque<String>()
    private val asking = mutableSetOf<String>()
    private val refused = mutableSetOf<String>()
    private var workers = 0

    /** The nearest comes first. What was waiting and is not here any more is not asked. */
    fun follow(urls: List<String>) {
        waiting = ArrayDeque(urls.filter { it !in asking && it !in refused })
        while (workers < AT_ONCE && waiting.isNotEmpty()) work()
    }

    private fun work() {
        workers++
        scope.launch {
            while (true) {
                val url = waiting.removeFirstOrNull() ?: break
                asking += url
                val answer = withContext(background) { runCatching { ask(url) }.getOrNull() }
                asking -= url
                if (answer == null || answer.ok) continue
                // Without internet, or with YouTube asking to slow down, insisting would only make it worse.
                if (NativeError.isTransient(answer.errorCode)) waiting.clear() else refused += url
            }
            workers--
        }
    }

    companion object {
        const val HOW_MANY = 5
        const val AT_ONCE = 2

        /** The addresses that "next" would reach, without going back to the start of the list. */
        @OptIn(UnstableApi::class)
        fun next(player: Player): List<String> {
            val list = player.currentTimeline
            if (list.isEmpty) return emptyList()
            return generateSequence(player.currentMediaItemIndex) { index ->
                list.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                    .takeIf { it != C.INDEX_UNSET }
            }.drop(1).take(HOW_MANY)
                .mapNotNull { player.getMediaItemAt(it).requestMetadata.mediaUri?.toString() }.toList()
        }
    }
}

/**
 * One question for each address at a time: who asks for what is already being asked waits for the same answer. It goes on when
 * somebody gives up waiting, because the others still want it.
 */
class SharedAnswers(
    private val threads: Executor,
    private val ask: (String) -> ExtractResult
) : (String) -> ExtractResult {
    private val running = ConcurrentHashMap<String, FutureTask<ExtractResult>>()

    override fun invoke(url: String): ExtractResult {
        val mine = FutureTask { ask(url) }
        val task = running.putIfAbsent(url, mine) ?: mine.also {
            threads.execute {
                it.run()
                running.remove(url, it)
            }
        }
        return try {
            task.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
