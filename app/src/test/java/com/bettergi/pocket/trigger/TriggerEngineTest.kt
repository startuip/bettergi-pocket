package com.bettergi.pocket.trigger

import com.bettergi.pocket.settings.TriggerSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class TriggerEngineTest {
    private val settings = TriggerSettings(true, false, true, true)

    @Test fun `only a requested and still enabled quick skip shortens the tick by ten milliseconds`() {
        assertEquals(90L, nextTickDelayMs(0L, true, settings))
        assertEquals(70L, nextTickDelayMs(20L, true, settings))
        assertEquals(80L, nextTickDelayMs(20L, false, settings))
        for (off in listOf(
            settings.copy(quickSkipDialogueEnabled = false),
            settings.copy(autoSkipEnabled = false),
            settings.copy(screenShareEnabled = false),
        )) {
            assertEquals(80L, nextTickDelayMs(20L, true, off))
        }
    }

    @Test fun `slow frames still have a minimum delay`() {
        assertEquals(16L, nextTickDelayMs(80L, true, settings))
        assertEquals(16L, nextTickDelayMs(120L, false, settings))
    }
}
