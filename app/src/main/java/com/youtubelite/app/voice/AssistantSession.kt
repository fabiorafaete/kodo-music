package com.youtubelite.app.voice

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What the assistant needs around it to answer one call. */
interface AssistantSurroundings {
    /** Turns the music down, and back up. */
    fun lowerMusic(low: Boolean)

    /** With [afterName], what was said together with the name also counts. */
    suspend fun listen(afterName: Boolean): List<String>

    /** A short sound: the person can speak now. */
    suspend fun signalReady()

    /** A short sound: nothing was heard and the assistant went back to waiting. */
    suspend fun signalEnd()
    suspend fun say(text: String)
}

/**
 * One call of the assistant. "Kodo, pausa" is done at once; "Kodo" alone opens a window to speak. Whatever
 * happens, the music gets its volume back.
 */
class AssistantSession(
    private val around: AssistantSurroundings,
    private val parse: (List<String>) -> VoiceCommand,
    private val execute: suspend (VoiceCommand) -> String
) {
    suspend fun run() {
        around.lowerMusic(true)
        try {
            val command = order() ?: return around.signalEnd()
            val answer = execute(command)
            if (answer.isNotBlank()) around.say(answer)
        } finally {
            withContext(NonCancellable) { around.lowerMusic(false) }
        }
    }

    private suspend fun order(): VoiceCommand? {
        val together = parse(around.listen(afterName = true))
        if (together.action != VoiceAction.NONE) return together
        around.signalReady()
        return parse(around.listen(afterName = false)).takeIf { it.action != VoiceAction.NONE }
    }
}
