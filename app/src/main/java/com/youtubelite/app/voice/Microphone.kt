package com.youtubelite.app.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import androidx.annotation.RequiresPermission
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Listens in its own thread and hands over 80 ms at a time, always in the same direct buffer: nothing is created for the
 * garbage collector while it waits. It asks for the microphone of the phone and never for the one of a Bluetooth device,
 * which would change the music to the quality of a call.
 */
class Microphone(private val context: Context, private val onSound: (ByteBuffer) -> Unit) : Closeable {
    /** Who may listen now. A thread that lost its turn ends by itself. */
    @Volatile
    private var turn: Any? = null

    @Volatile
    private var worker: Thread? = null

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        if (turn != null) return
        val mine = Any()
        turn = mine
        worker = thread(name = "kodo-microphone") { listen { turn === mine } }
    }

    /** Does not wait for the thread, which ends after the current 80 ms. */
    override fun close() {
        turn = null
        worker = null
    }

    /** Stops and waits briefly for [AudioRecord.release] before another recognizer opens the mic (Android 11-12). */
    fun closeAndWait() {
        val running = worker
        close()
        running?.takeIf { it !== Thread.currentThread() }?.let { runCatching { it.join(WAIT_RELEASE_MS) } }
    }

    @SuppressLint("MissingPermission") // start() asks for it
    private fun listen(on: () -> Boolean) {
        Process.setThreadPriority(PRIORITY)
        val sound = NameDetector.soundBuffer(STEP)
        while (on()) {
            val recorder = open()
            if (recorder != null) {
                try {
                    recorder.startRecording()
                    while (on()) {
                        if (recorder.read(sound, STEP * SAMPLE_BYTES) != STEP * SAMPLE_BYTES) break
                        onSound(sound)
                    }
                } catch (_: IllegalStateException) {
                    // Another app took it: tries again below.
                } finally {
                    recorder.release()
                }
            }
            if (on()) Thread.sleep(RETRY_MS)
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun open(): AudioRecord? = try {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(0)
        AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(maxOf(STEP * SAMPLE_BYTES * BUFFERED_STEPS, minBytes))
            .build()
            .apply {
                context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .find { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let(::setPreferredDevice)
            }
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: SecurityException) { // the permission was taken away
        null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val SAMPLE_BYTES = 2

        /** 80 ms, what the native library takes at a time. */
        const val STEP = 1_280

        /**
         * Hearing the name is heavy work and must never compete with the threads that play the music. When it is late,
         * the sound waits in the buffer.
         */
        internal const val PRIORITY = Process.THREAD_PRIORITY_DEFAULT
        internal const val BUFFERED_STEPS = 16
        private const val RETRY_MS = 1_000L
        private const val WAIT_RELEASE_MS = 250L
    }
}
