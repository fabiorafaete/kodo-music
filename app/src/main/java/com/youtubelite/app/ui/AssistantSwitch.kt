package com.youtubelite.app.ui

import android.widget.CompoundButton
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.voice.AssistantService
import kotlinx.coroutines.launch

/** Turns the assistant on and off, with its microphone. Must be created with the activity, as every permission request. */
class AssistantSwitch(private val activity: ComponentActivity, say: (String) -> Unit) {
    private val settings by lazy { YoutubeLiteApp.from(activity).settings }
    private var button: CompoundButton? = null

    private val microphone = MicrophoneAccess(activity, say, onRefused = ::show, onAllowed = ::turnOn)

    fun attach(button: CompoundButton) {
        this.button = button
        show()
        button.setOnCheckedChangeListener { _, on ->
            when {
                on == settings.assistant -> Unit // only shows what already is
                !on -> turnOff()
                else -> microphone.ask()
            }
        }
        activity.lifecycleScope.launch {
            // It can also be turned off by voice or in the notification.
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) { AssistantService.isOn.collect { show() } }
        }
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
