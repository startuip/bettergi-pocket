package com.bettergi.pocket.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityServiceHealthTest {
    private val fullName = "com.bettergi.pocket/com.bettergi.pocket.input.InputAccessibilityService"
    private val shortName = "com.bettergi.pocket/.input.InputAccessibilityService"

    @Test
    fun `treats settings-on but unbound as disconnected`() {
        assertEquals(
            AccessibilityServiceHealth.State.DISCONNECTED,
            AccessibilityServiceHealth.state(connected = false, listedInSettings = true),
        )
    }

    @Test
    fun `connected wins over the settings listing`() {
        assertEquals(
            AccessibilityServiceHealth.State.CONNECTED,
            AccessibilityServiceHealth.state(connected = true, listedInSettings = true),
        )
    }

    @Test
    fun `a live connection wins even if settings no longer lists the service`() {
        assertEquals(
            AccessibilityServiceHealth.State.CONNECTED,
            AccessibilityServiceHealth.state(connected = true, listedInSettings = false),
        )
    }

    @Test
    fun `release service is distinct from the same class in another installed edition`() {
        val release = "com.bettergi.pocket.autoenter/com.bettergi.pocket.input.InputAccessibilityService"
        assertTrue(AccessibilityServiceHealth.isListed("$fullName:$release", release))
        assertFalse(AccessibilityServiceHealth.isListed("$fullName:$shortName", release))
    }

    @Test
    fun `not listed means disabled`() {
        assertEquals(
            AccessibilityServiceHealth.State.DISABLED,
            AccessibilityServiceHealth.state(connected = false, listedInSettings = false),
        )
    }

    @Test
    fun `matches full and short component names`() {
        assertTrue(AccessibilityServiceHealth.isListed("$shortName:other/service", fullName, shortName))
        assertTrue(AccessibilityServiceHealth.isListed(fullName, fullName, shortName))
        assertFalse(AccessibilityServiceHealth.isListed("other.pkg/.OtherService", fullName, shortName))
        assertFalse(AccessibilityServiceHealth.isListed(null, fullName, shortName))
        assertFalse(AccessibilityServiceHealth.isListed("", fullName, shortName))
    }
}
