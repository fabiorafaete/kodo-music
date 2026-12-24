package com.youtubelite.app.ui

import android.Manifest
import android.speech.SpeechRecognizer
import android.widget.CompoundButton
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.voice.AssistantService
import kotlinx.coroutines.launch

/** Turns the assistant on and off, with its microphone. Must be created with the activity, as every permission request. */
class AssistantSwitch(private val activity: ComponentActivity, private val say: (String) -> Unit) {
    private val settings by lazy { YoutubeLiteApp.from(activity).settings }
    private var button: CompoundButton? = null

    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) {
            turnOn()
        } else {
            show()
            say(activity.getString(R.string.assistant_microphone_needed))
        }
    }

    fun attach(button: CompoundButton) {
        this.button = button
        show()
        button.setOnCheckedChangeListener { _, on ->
            when {
                on == settings.assistant -> Unit // only shows what already is
                !on -> turnOff()
                !SpeechRecognizer.isRecognitionAvailable(activity) -> {
                    show()
                    say(activity.getString(R.string.assistant_unavailable))
                }
                AssistantService.mayListen(activity) -> turnOn()
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        activity.lifecycleScope.launch {
            // It can also be turned off by voice or in the notification.
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) { AssistantService.isOn.collect { show() } }
        }
    }

    /** The system may have ended it, and only an app on the screen can open the microphone again. */
    fun resume() {
        if (!settings.assistant) return
        if (AssistantService.mayListen(activity)) AssistantService.start(activity) else turnOff()
    }

    private fun turnOn() {
        if (!settings.assistantConfigured) {
            AssistantSetupDialog(
                activity,
                onComplete = { startListening() },
                onCancel = { show() }
            ).show()
            return
        }
        startListening()
    }

    private fun startListening() {
        settings.assistant = true
        AssistantService.start(activity)
        show()
    }

    private fun turnOff() {
        settings.assistant = false
        AssistantService.stop(activity)
        show()
    }

    private fun show() {
        button?.isChecked = settings.assistant
    }
}
