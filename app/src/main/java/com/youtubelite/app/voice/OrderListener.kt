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
import com.youtubelite.app.text.InterfaceText
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes what the person says, with the recognizer of Android. Prefers the one inside the phone: it works without
 * internet and the voice stays there. Everything here runs in the main thread, as Android asks.
 */
class OrderListener(private val context: Context) {
    @Volatile
    private var insidePhone = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** Whether a doubtful call can be checked: only inside the phone, because perhaps nobody called. */
    val canConfirm: Boolean get() = takesSound && insidePhone

    val available: Boolean get() = insidePhone || SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * The possible readings, the most likely first; empty if nothing was said. With [sound], it does not use the
     * microphone. [earlyEndMs] can return a settle delay on partial results to execute complete control commands
     * without waiting for the recognizer's full silence timeout. With [confirms], it ends after [DOUBT_MS] if no
     * reading confirmed the call.
     */
    suspend fun listen(
        sound: SoundPipe?,
        earlyEndMs: (List<String>) -> Long?,
        endOfSpeechWaitMs: (List<String>) -> Long,
        confirms: ((List<String>) -> Boolean)? = null
    ): List<String> {
        var heard = listOf<String>()
        var confirmed = confirms == null
        withTimeoutOrNull(LIMIT_MS) {
            recognize(
                sound,
                onReading = {
                    heard = it
                    if (confirms?.invoke(it) == true) confirmed = true
                },
                earlyEndMs = { earlyEndMs(heard) },
                waitAtTheEnd = { endOfSpeechWaitMs(heard) },
                isDoubtful = { !confirmed }
            )
        }
        return heard
    }

    private suspend fun recognize(
        sound: SoundPipe?,
        onReading: (List<String>) -> Unit,
        earlyEndMs: () -> Long?,
        waitAtTheEnd: () -> Long,
        isDoubtful: () -> Boolean
    ) = suspendCancellableCoroutine { waiting ->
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
        val finishEarly = Runnable { end() }
        recognizer.setRecognitionListener(object : Readings(onReading) {
            override fun onPartialResults(partialResults: Bundle?) {
                super.onPartialResults(partialResults)
                main.removeCallbacks(finishEarly)
                earlyEndMs()?.let { main.postDelayed(finishEarly, it) }
            }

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
        if (isDoubtful()) main.postDelayed({ if (isDoubtful()) end() }, DOUBT_MS)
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
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_COMPLETE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_POSSIBLE_MS)
        if (Build.VERSION.SDK_INT >= 33) {
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(InterfaceText.FOREIGN_NAMES))
        }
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
        private const val DOUBT_MS = 4_000L
        private const val SILENCE_COMPLETE_MS = 1_800L
        private const val SILENCE_POSSIBLE_MS = 1_500L
        private val LANGUAGE_MISSING = setOf(12, 13) // ERROR_LANGUAGE_NOT_SUPPORTED and ERROR_LANGUAGE_UNAVAILABLE
    }
}
