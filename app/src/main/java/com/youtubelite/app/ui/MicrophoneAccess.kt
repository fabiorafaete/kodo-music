package com.youtubelite.app.ui

import android.Manifest
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.youtubelite.app.R
import com.youtubelite.app.voice.AssistantService

/** What the assistant needs before it listens. Must be created with the activity, as every permission request. */
class MicrophoneAccess(
    private val activity: ComponentActivity,
    private val say: (String) -> Unit,
    private val onRefused: () -> Unit = {},
    private val onAllowed: () -> Unit
) {
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) onAllowed() else refuse(R.string.assistant_microphone_needed)
    }

    fun ask() = when {
        !SpeechRecognizer.isRecognitionAvailable(activity) -> refuse(R.string.assistant_unavailable)
        AssistantService.mayListen(activity) -> onAllowed()
        else -> permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun refuse(reason: Int) {
        onRefused()
        say(activity.getString(reason))
    }
}
