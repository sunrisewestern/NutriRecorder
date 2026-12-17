package com.nutrirecorder.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneralPromptTest {
    @Test fun withoutGeneralInstructionsNothingChanges() {
        assertEquals("JOB", GeneralPrompt.compose("JOB", "  ", ""))
        assertEquals("JOB\n\nEXTRA", GeneralPrompt.compose("JOB", "", "EXTRA"))
    }

    @Test fun generalInstructionsComeBetweenTheJobAndTheProvider() {
        val s = GeneralPrompt.compose("JOB", "  Answer in Simplified Chinese.  ", "EXTRA")
        assertTrue(s, s.startsWith("JOB\n\n"))
        assertTrue(s, s.endsWith("<general_instructions>\nAnswer in Simplified Chinese.\n</general_instructions>\n\nEXTRA"))
        // They may not change what the parser reads.
        assertTrue(s, "JSON keys" in s && "grams, kcal and mg" in s)
    }
}
