package com.youtubelite.app.voice

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Takes the sound of one order to the speech recognizer, which is another app. The microphone never waits for it: if it
 * stops reading, the sound that does not fit is dropped.
 */
class SoundPipe(before: ByteArray) : Closeable {
    private val waiting = ArrayBlockingQueue<ByteArray>(MAX_STEPS)

    @Volatile
    private var open = true

    /** For the recognizer. Closed by [close]. */
    val reader: ParcelFileDescriptor

    init {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        this.reader = reader
        if (before.isNotEmpty()) waiting.offer(before)
        thread(name = "kodo-order") {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writer).use { out ->
                    while (open) waiting.poll(WAIT_MS, TimeUnit.MILLISECONDS)?.let(out::write)
                }
            } catch (_: IOException) {
                open = false // the recognizer heard enough
            }
        }
    }

    fun push(sound: ByteBuffer) {
        if (!open) return
        waiting.offer(ByteArray(sound.capacity()).also { sound.duplicate().apply { clear() }.get(it) })
    }

    override fun close() {
        open = false
        waiting.clear()
        runCatching { reader.close() }
    }

    private companion object {
        const val MAX_STEPS = 150
        const val WAIT_MS = 200L
    }
}
