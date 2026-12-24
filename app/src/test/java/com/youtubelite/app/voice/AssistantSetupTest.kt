package com.youtubelite.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantSetupTest {
    @Test
    fun hasSixStrategicSteps() {
        assertEquals(6, AssistantSetup.STEPS.size)
        assertEquals(AssistantSetup.Kind.WAKE, AssistantSetup.STEPS.first().kind)
    }

    @Test
    fun matchesExpectedCommandForEachStep() {
        assertFalse(AssistantSetup.matches(0, VoiceCommand(VoiceAction.NEXT)))
        assertTrue(AssistantSetup.matches(1, VoiceCommand(VoiceAction.NEXT)))
        assertTrue(AssistantSetup.matches(2, VoiceCommand(VoiceAction.PREVIOUS)))
        assertTrue(AssistantSetup.matches(3, VoiceCommand(VoiceAction.PAUSE)))
        assertTrue(AssistantSetup.matches(3, VoiceCommand(VoiceAction.STOP)))
        assertTrue(AssistantSetup.matches(4, VoiceCommand(VoiceAction.RESUME)))
        assertTrue(AssistantSetup.matches(5, VoiceCommand(VoiceAction.VOLUME_SET, number = 50)))
        assertFalse(AssistantSetup.matches(1, VoiceCommand(VoiceAction.PAUSE)))
    }
}
