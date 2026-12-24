package com.youtubelite.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContract
import java.util.Locale

/**
 * Opens the Android voice recognition and returns what was said (empty if canceled).
 * The system service uses the microphone, so the app does not need that permission.
 */
class VoiceSearch : ActivityResultContract<String, String>() {

    override fun createIntent(context: Context, input: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PROMPT, input)

    override fun parseResult(resultCode: Int, intent: Intent?): String =
        if (resultCode != Activity.RESULT_OK) ""
        else bestMatch(intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))

    companion object {
        /** The options come from the most to the least likely. */
        fun bestMatch(options: List<String>?): String =
            options.orEmpty().map { it.trim().trimEnd('.') }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }
}
