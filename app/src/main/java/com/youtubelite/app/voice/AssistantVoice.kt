package com.youtubelite.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.youtubelite.app.R
import java.io.Closeable
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** The sounds and the sentences of the assistant. They play over the music, which is already low, without stopping it. */
class AssistantVoice(context: Context) : Closeable {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val sounds = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attributes).build()
    private val loaded = MutableStateFlow(emptySet<Int>())

    init {
        sounds.setOnLoadCompleteListener { _, sound, _ -> loaded.update { it + sound } }
    }

    private val ready = sounds.load(context, R.raw.assistant_ready, 1)
    private val end = sounds.load(context, R.raw.assistant_end, 1)
    private var speaks = false
    private val speech: TextToSpeech = TextToSpeech(context) { status -> speaks = status == TextToSpeech.SUCCESS }

    suspend fun signalReady() = play(ready)
    suspend fun signalEnd() = play(end)

    private suspend fun play(sound: Int) {
        // The button may be the first use: a sound that is not ready would not play, and the person waits for it.
        withTimeoutOrNull(LOAD_MS) { loaded.first { sound in it } }
        sounds.play(sound, 1f, 1f, 1, 0, 1f)
        delay(SOUND_MS)
    }

    /** Returns when the sentence ends. Without a voice in the phone, says nothing. */
    suspend fun say(text: String) {
        if (!speaks) return
        speech.setAudioAttributes(attributes)
        speech.setLanguage(Locale.forLanguageTag("pt-BR"))
        withTimeoutOrNull(LIMIT_MS) {
            suspendCancellableCoroutine { waiting ->
                speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    private fun finish() {
                        if (waiting.isActive) waiting.resume(Unit)
                    }

                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) = finish()

                    @Deprecated("Still called by old engines")
                    override fun onError(id: String?) = finish()
                    override fun onError(id: String?, code: Int) = finish()
                })
                if (speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kodo") != TextToSpeech.SUCCESS) waiting.resume(Unit)
            }
        }
        if (speech.isSpeaking) speech.stop()
    }

    override fun close() {
        sounds.release()
        speech.shutdown()
    }

    private companion object {
        const val SOUND_MS = 220L
        const val LOAD_MS = 1_000L
        const val LIMIT_MS = 20_000L
    }
}
