package com.youtubelite.app.voice

/** The phrases of the practice, and which orders count for each one. */
object AssistantSetup {
    enum class Kind { WAKE, COMMAND }

    data class Step(val kind: Kind, val expected: Set<VoiceAction> = emptySet())

    val STEPS: List<Step> = listOf(
        Step(Kind.WAKE),
        Step(Kind.COMMAND, setOf(VoiceAction.NEXT)),
        Step(Kind.COMMAND, setOf(VoiceAction.PREVIOUS)),
        Step(Kind.COMMAND, setOf(VoiceAction.PAUSE, VoiceAction.STOP)),
        Step(Kind.COMMAND, setOf(VoiceAction.RESUME)),
        Step(Kind.COMMAND, setOf(VoiceAction.VOLUME_SET, VoiceAction.VOLUME_UP, VoiceAction.VOLUME_DOWN))
    )

    fun matches(stepIndex: Int, command: VoiceCommand): Boolean =
        STEPS.getOrNull(stepIndex)?.let { step ->
            step.kind == Kind.COMMAND && command.action in step.expected
        } ?: false
}
