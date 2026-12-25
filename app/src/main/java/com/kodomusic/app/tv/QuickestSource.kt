package com.kodomusic.app.tv

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Some connections to the servers are never answered, while another one is in less than a tenth of a second. A video for
 * the TV needs dozens of them, so instead of waiting, a slow one is asked again and the first to open is used.
 */
class QuickestSource(
    private val source: TvSource,
    private val askAgainMs: Long = 400,
    private val threads: ExecutorService = Executors.newCachedThreadPool { Thread(it, "tv-open").apply { isDaemon = true } }
) : TvSource {

    override fun open(itag: Int, from: Long, size: Long): InputStream = quickest { source.open(itag, from, size) }

    override fun openParts(itag: Int, parts: List<ByteRanges.Part>): InputStream =
        quickest { source.openParts(itag, parts) }

    private fun quickest(open: () -> InputStream): InputStream {
        val answers = LinkedBlockingQueue<Result<InputStream>>()
        val taken = AtomicBoolean()
        fun ask() = threads.execute {
            val answer = runCatching(open)
            if (answer.isFailure || taken.compareAndSet(false, true)) answers += answer
            else runCatching { answer.getOrNull()?.close() } // another one was faster
        }
        try {
            for (attempt in 1..ATTEMPTS) {
                ask()
                val wait = if (attempt < ATTEMPTS) askAgainMs * attempt else LAST_MS
                val answer = answers.poll(wait, TimeUnit.MILLISECONDS) ?: continue
                answer.getOrNull()?.let { return it }
                // A failure is an answer too, unless another one opened in the same instant.
                if (!taken.compareAndSet(false, true)) opened(answers)?.let { return it }
                throw answer.exceptionOrNull() as? IOException ?: IOException(answer.exceptionOrNull())
            }
            throw IOException("no answer")
        } finally {
            // Whoever opens from now on closes by itself.
            taken.set(true)
        }
    }

    private fun opened(answers: LinkedBlockingQueue<Result<InputStream>>): InputStream? {
        while (true) (answers.poll(1, TimeUnit.SECONDS) ?: return null).getOrNull()?.let { return it }
    }

    private companion object {
        const val ATTEMPTS = 3
        const val LAST_MS = 15_000L
    }
}
