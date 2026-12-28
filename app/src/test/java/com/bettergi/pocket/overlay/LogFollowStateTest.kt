package com.bettergi.pocket.overlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogFollowStateTest {
    @Test fun historyRemainsStableUntilScrollingBackToBottom() {
        val state = LogFollowState()
        state.rendered()
        state.touching = true
        state.changed()
        assertFalse(state.needsRender)
        state.atBottom = false
        state.touching = false
        repeat(300) { state.changed() }
        assertFalse(state.following)
        assertFalse(state.needsRender)
        state.atBottom = true
        assertTrue(state.needsRender)
        state.rendered()
        assertFalse(state.needsRender)
    }

    @Test fun reopeningResumesFollowingEvenAfterInterruptedDrag() {
        val state = LogFollowState()
        state.rendered()
        state.touching = true
        state.atBottom = false
        state.reset()
        assertTrue(state.following)
        assertTrue(state.needsRender)
    }
}
