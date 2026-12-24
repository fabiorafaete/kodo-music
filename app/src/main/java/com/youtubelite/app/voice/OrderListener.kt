package com.youtubelite.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes what the person says, with the recognizer of Android. Prefers the one inside the phone: it works without
 * internet and the voice stays there. Everything here runs in the main thread, as Android asks.
 */
class OrderListener(private val context: Context) {
    private var insidePhone = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    val available: Boolean get() = insidePhone || SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * The possible readings, the most likely first; empty if nothing was said. With [sound], it does not use the
     * microphone. When a pause comes and [isUnfinished] says there is no order yet, it ends at once instead of waiting
     * for a better reading.
     */
    suspend fun listen(sound: SoundPipe?, isUnfinished: (List<String>) -> Boolean): List<String> {
        var heard = listOf<String>()
        withTimeoutOrNull(LIMIT_MS) {
            recognize(sound, { heard = it }, { if (isUnfinished(heard)) 0L else LAST_READING_MS })
        }
        return heard
    }

    private suspend fun recognize(sound: SoundPipe?, onReading: (List<String>) -> Unit, waitAtTheEnd: () -> Long) =
        suspendCancellableCoroutine { waiting ->
            val recognizer = create()
            val main = Handler(Looper.getMainLooper())
            var ended = false
            fun end() {
                if (ended) return
                ended = true
                main.removeCallbacksAndMessages(null)
                recognizer.destroy()
                if (waiting.isActive) waiting.resume(Unit)
            }
            recognizer.setRecognitionListener(object : Readings(onReading) {
                override fun onEndOfSpeech() {
                    // Some recognizers send the last reading as a partial one and take seconds to finish.
                    main.postDelayed(::end, waitAtTheEnd())
                }

                override fun onResults(results: Bundle?) {
                    read(results)
                    end()
                }

                override fun onError(error: Int) {
                    if (error in LANGUAGE_MISSING) insidePhone = false // the next order uses the common one
                    end()
                }
            })
            recognizer.startListening(request(sound))
            waiting.invokeOnCancellation { main.post(::end) }
        }

    private fun create(): SpeechRecognizer =
        if (insidePhone && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)

    private fun request(sound: SoundPipe?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_READINGS)
        if (sound != null && Build.VERSION.SDK_INT >= 33) {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, sound.reader)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Microphone.SAMPLE_RATE)
        }
    }

    /** Keeps the last reading that has text: the final answer may come empty. */
    private abstract class Readings(private val onReading: (List<String>) -> Unit) : RecognitionListener {
        protected fun read(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.filter { it.isNotBlank() }
                ?.takeIf { it.isNotEmpty() }?.let(onReading)
        }

        override fun onPartialResults(partialResults: Bundle?) = read(partialResults)
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        /** From Android 13 on, the app hands over the sound it already has. */
        val takesSound: Boolean get() = Build.VERSION.SDK_INT >= 33

        private const val LANGUAGE = "pt-BR"
        private const val MAX_READINGS = 5
        private const val LIMIT_MS = 10_000L
        private const val LAST_READING_MS = 700L
        private val LANGUAGE_MISSING = setOf(12, 13) // ERROR_LANGUAGE_NOT_SUPPORTED and ERROR_LANGUAGE_UNAVAILABLE
    }
}
