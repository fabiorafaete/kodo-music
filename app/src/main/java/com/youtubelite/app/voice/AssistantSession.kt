package com.youtubelite.app.voice

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** How the assistant was called. */
enum class Call {
    NAME,

    /** Something that sounds like the name: only what was said tells whether it was. */
    PERHAPS,

    /** The button: there is no name to wait for. */
    BUTTON
}

/** What the assistant needs around it to answer one call. */
interface AssistantSurroundings {
    /** Turns the music down, and back up. */
    fun lowerMusic(low: Boolean)

    /**
     * With [afterName], what was said together with the name also counts. With [confirms], it gives up early when no
     * reading confirms the call.
     */
    suspend fun listen(afterName: Boolean, confirms: ((List<String>) -> Boolean)? = null): List<String>

    /** A short sound: the person can speak now. */
    suspend fun signalReady()

    /** A short sound: nothing was heard and the assistant went back to waiting. */
    suspend fun signalEnd()
    suspend fun say(text: String)
}

/**
 * One call of the assistant. "Kodo, pausa" is done at once; "Kodo" alone opens a window to speak. Whatever
 * happens, the music gets its volume back. A doubtful call changes nothing, not even the volume, before the name is read.
 */
class AssistantSession(
    private val around: AssistantSurroundings,
    private val parse: (List<String>) -> VoiceCommand,
    private val execute: suspend (VoiceCommand) -> String
) {
    private var low = false

    suspend fun run(call: Call) {
        try {
            if (call != Call.PERHAPS) lowerMusic()
            val together = if (call == Call.BUTTON) VoiceCommand(VoiceAction.NONE) else together(call) ?: return
            val command = if (together.action != VoiceAction.NONE) together else window(call) ?: return around.signalEnd()
            val answer = execute(command)
            if (answer.isNotBlank()) around.say(answer)
        } finally {
            if (low) withContext(NonCancellable) { around.lowerMusic(false) }
        }
    }

    private fun lowerMusic() {
        if (!low) around.lowerMusic(true)
        low = true
    }

    /** What was said with the name. Null if nobody called. */
    private suspend fun together(call: Call): VoiceCommand? {
        if (call == Call.NAME) return whole(around.listen(afterName = true))
        val readings = around.listen(afterName = true, ::isNamed)
        return if (isNamed(readings) || low) whole(readings) else null
    }

    private fun isNamed(readings: List<String>) = parse(readings).named.also { if (it) lowerMusic() }

    /** Who stops to think after "toca a playlist" is still speaking: listens once more and joins the two parts. */
    private suspend fun whole(readings: List<String>): VoiceCommand {
        val command = parse(readings)
        if (!OrderTiming.mayGoOn(readings, command.action)) return command
        val rest = around.listen(afterName = false) { it.isNotEmpty() }
        if (rest.isEmpty()) return command
        // The person may also have started again: "toca... toca Djavan".
        return parse(rest).takeIf { it.action != VoiceAction.NONE } ?: parse(rest.map { "${readings.first()} $it" })
    }

    private suspend fun window(call: Call): VoiceCommand? {
        around.signalReady()
        val readings = around.listen(afterName = false)
        val command = whole(readings)
        if (command.action != VoiceAction.NONE) return command
        // Who pressed the button is speaking to the assistant: a name without a verb is what to play.
        if (call != Call.BUTTON || readings.isEmpty() || OrderTiming.mayGoOn(readings, command.action)) return null
        return parse(readings.map { "toca $it" }).takeIf { it.action == VoiceAction.PLAY }
    }
}
