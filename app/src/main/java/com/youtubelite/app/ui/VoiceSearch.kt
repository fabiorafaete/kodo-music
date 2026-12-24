package com.youtubelite.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContract
import java.util.Locale

/**
 * Abre o reconhecimento de voz do Android e devolve o que foi dito (vazio se a pessoa cancelou).
 * Quem usa o microfone é o serviço do sistema, por isso o app não precisa dessa permissão.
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
        /** As opções vêm da mais provável para a menos provável. */
        fun bestMatch(options: List<String>?): String =
            options.orEmpty().map { it.trim().trimEnd('.') }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }
}
