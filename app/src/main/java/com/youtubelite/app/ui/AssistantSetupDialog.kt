package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.voice.AssistantService
import com.youtubelite.app.voice.AssistantSetup
import com.youtubelite.app.voice.AssistantVoice
import com.youtubelite.app.voice.Microphone
import com.youtubelite.app.voice.NameDetector
import com.youtubelite.app.voice.NativeVoiceLanguage
import com.youtubelite.app.voice.OrderListener
import com.youtubelite.app.voice.OrderTiming
import com.youtubelite.app.voice.VoiceAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Practice shown the first time the assistant is turned on: the person says the name and the main orders, and knows
 * that the phone hears them.
 */
class AssistantSetupDialog(
    private val activity: ComponentActivity,
    private val onComplete: () -> Unit,
    private val onCancel: () -> Unit
) {
    private val settings by lazy { YoutubeLiteApp.from(activity).settings }
    private val phrases = listOf(
        R.string.assistant_setup_phrase_1,
        R.string.assistant_setup_phrase_2,
        R.string.assistant_setup_phrase_3,
        R.string.assistant_setup_phrase_4,
        R.string.assistant_setup_phrase_5,
        R.string.assistant_setup_phrase_6
    )

    private var job: Job? = null
    private var dialog: AlertDialog? = null
    private var finished = false

    fun show() {
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        val stepView = TextView(activity).apply {
            textSize = 14f
            setPadding(0, 0, 0, pad / 3)
        }
        val phraseView = TextView(activity).apply {
            textSize = 20f
            setPadding(0, 0, 0, pad / 2)
        }
        val statusView = TextView(activity).apply {
            textSize = 15f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(stepView)
            addView(phraseView)
            addView(statusView)
        }

        val built = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.assistant_setup_title)
            .setView(container)
            .setPositiveButton(R.string.assistant_setup_skip) { _, _ ->
                finish(complete = true) { settings.assistantConfigured = true }
            }
            .setNegativeButton(R.string.assistant_setup_cancel) { _, _ ->
                finish(complete = false)
            }
            .setOnCancelListener {
                finish(complete = false)
            }
            .create()
        dialog = built
        built.show()

        job = activity.lifecycleScope.launch {
            val voice = AssistantVoice(activity)
            val listener = OrderListener(activity)
            try {
                for (index in AssistantSetup.STEPS.indices) {
                    val phrase = activity.getString(phrases[index])
                    val prompt = activity.getString(R.string.assistant_setup_say, phrase)
                    stepView.setTextIfChanged(activity.getString(R.string.assistant_setup_step, index + 1, AssistantSetup.STEPS.size))
                    phraseView.setTextIfChanged(prompt)
                    statusView.setTextIfChanged(activity.getString(R.string.assistant_setup_listening))
                    voice.say(prompt)

                    if (AssistantSetup.STEPS[index].kind == AssistantSetup.Kind.WAKE) {
                        waitForWake()
                    } else {
                        waitForCommand(index, listener, voice, statusView, prompt)
                    }
                    statusView.setTextIfChanged(activity.getString(R.string.assistant_setup_heard))
                    voice.signalReady()
                    delay(STEP_PAUSE_MS)
                }
                settings.assistantConfigured = true
                voice.say(activity.getString(R.string.assistant_setup_done))
                finish(complete = true)
            } catch (_: CancellationException) {
                // Dialog dismissed or cancelled.
            } finally {
                voice.close()
            }
        }
    }

    @SuppressLint("MissingPermission") // AssistantSwitch checks RECORD_AUDIO before opening this dialog
    private suspend fun waitForWake() {
        val detector = NameDetector.open(activity.assets.open(AssistantService.MODEL)) ?: return
        val heard = CompletableDeferred<Unit>()
        val microphone = Microphone(activity) { sound ->
            if (detector.push(sound) != null) heard.complete(Unit)
        }
        microphone.start()
        try {
            heard.await()
        } finally {
            microphone.closeAndWait()
            detector.close()
        }
    }

    private suspend fun waitForCommand(
        index: Int,
        listener: OrderListener,
        voice: AssistantVoice,
        statusView: TextView,
        prompt: String
    ) {
        while (true) {
            val readings = listener.listen(
                null,
                earlyEndMs = { r -> if (AssistantSetup.matches(index, NativeVoiceLanguage.parse(r))) 300L else null },
                endOfSpeechWaitMs = { r ->
                    if (NativeVoiceLanguage.parse(r).action == VoiceAction.NONE) 0L else OrderTiming.lastReadingMs(VoiceAction.NEXT)
                }
            )
            val command = NativeVoiceLanguage.parse(readings)
            if (AssistantSetup.matches(index, command)) return
            val retry = activity.getString(R.string.assistant_setup_retry)
            statusView.setTextIfChanged(retry)
            voice.say("$retry. $prompt")
            statusView.setTextIfChanged(activity.getString(R.string.assistant_setup_listening))
        }
    }

    private fun finish(complete: Boolean, onBefore: () -> Unit = {}) {
        if (finished) return
        finished = true
        job?.cancel()
        dialog?.dismiss()
        onBefore()
        if (complete) onComplete() else onCancel()
    }

    private fun TextView.setTextIfChanged(value: CharSequence) {
        if (text != value) text = value
    }

    private companion object {
        const val STEP_PAUSE_MS = 350L
    }
}
