package com.bettergi.pocket.capture

import com.bettergi.pocket.capture.VisibilityRecovery.Mode
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.input.WindowSnapshot
import org.junit.Assert.*
import org.junit.Test

class VisibilityRecoveryTest {
    private val state = VisibilityRecovery()
    private val game = WindowSnapshot(GameWindow.GAME, 500L)
    private val other = WindowSnapshot(GameWindow.OTHER, 1_800L)
    private val overlay = WindowSnapshot(GameWindow.UNKNOWN, 2_000L, tentative = true)

    private fun resume() {
        state.visibility(false, 1_000L)
        state.resized(wasPortrait = true, landscape = true)
        assertEquals(Mode.PROBE, state.check(game))
    }

    @Test fun missingVisibleCallbackAfterPortraitNeedsTwoNewFrames() {
        // 先收到尺寸回调，后收到不可见，约 53 秒后恢复横屏，始终没有 visible=true。
        state.resized(wasPortrait = false, landscape = false)
        state.visibility(false, 1_000L)
        assertEquals(Mode.BLOCKED, state.check(null))
        assertEquals(Mode.BLOCKED, state.check(game))
        state.resized(wasPortrait = true, landscape = true)
        assertEquals(Mode.PROBE, state.check(game))
        assertTrue(state.probeDue(53_654))
        assertFalse(state.probeDue(53_754))
        assertFalse(state.verify(21, 53_654, true))
        assertFalse(state.allowsInput(game, 53_654, true))
        assertTrue(state.probeDue(53_854))
        assertFalse(state.verify(21, 53_854, true))
        assertTrue(state.verify(22, 54_054, true))
        assertEquals(Mode.RECOVERED, state.check(game))
        assertFalse(state.probeDue(54_254))
        assertTrue(state.allowsInput(game, 54_254, false))
    }

    @Test fun foregroundAloneCannotAuthorizeHiddenOrReusedFrames() {
        state.visibility(false, 1_000)
        assertEquals(Mode.BLOCKED, state.check(game))
        state.resized(wasPortrait = false, landscape = true)
        assertEquals(Mode.BLOCKED, state.check(game))
        assertFalse(state.verify(1, 1_200, true))
        val newEvent = game.copy(eventTimeMs = 1_150)
        assertEquals(Mode.PROBE, state.check(newEvent))
        assertFalse(state.allowsInput(newEvent, 1_200, true))
        assertFalse(state.verify(2, 1_200, true))
        assertFalse(state.verify(2, 1_400, true))
        assertFalse(state.verify(3, 1_600, false))
        assertFalse(state.verify(4, 1_800, true))
        assertFalse(state.verify(5, 3_100, true))
        assertTrue(state.verify(6, 3_300, true))
    }

    @Test fun neverCombinesFramesAcrossChangesOfReaderOrOrientation() {
        resume()
        assertFalse(state.verify(1, 3_000, true))
        state.readerChanged()
        assertFalse(state.verify(2, 3_200, true))
        state.resized(wasPortrait = false, landscape = false)
        assertEquals(Mode.BLOCKED, state.check(null))
        state.resized(wasPortrait = true, landscape = true)
        state.check(game)
        assertFalse(state.verify(3, 3_400, true))
        assertTrue(state.verify(4, 3_600, true))
        state.readerChanged()
        assertFalse(state.allowsInput(game, 3_601, true))
    }

    @Test fun backgroundDisconnectionAndLockImmediatelyInvalidateRecovery() {
        for (blocked in listOf(other, WindowSnapshot(GameWindow.DISCONNECTED), null)) {
            resume()
            state.verify(1, 1_200, true)
            assertTrue(state.verify(2, 1_400, true))
            assertEquals(Mode.BLOCKED, state.check(blocked))
            assertFalse(state.allowsInput(blocked, 1_450, true))
            assertFalse(state.allowsInput(game, 1_450, true))
            assertFalse(state.probeDue(1_600))
            assertFalse(state.verify(3, 1_600, true))
        }
    }

    @Test fun uncertainWindowAllowsRecognitionButNotUnconfirmedInput() {
        resume()
        assertEquals(Mode.PROBE, state.check(overlay))
        state.verify(10, 2_100, true)
        assertTrue(state.verify(11, 2_300, true))
        assertFalse(state.allowsInput(overlay, 2_400, false))
        assertFalse(state.allowsInput(WindowSnapshot(GameWindow.UNKNOWN), 2_400, false))
        assertTrue(state.allowsInput(overlay, 2_400, true))
        assertFalse(state.allowsInput(other, 2_400, true))
        assertFalse(state.allowsInput(game, 3_300, true))
        state.freshFrame(3_350)
        assertTrue(state.allowsInput(game, 3_400, false))
    }

    @Test fun systemVisibilitySupersedesPendingProbeAndNewHideResetsState() {
        resume()
        state.verify(1, 3_000, true)
        state.visibility(true, 3_050)
        assertEquals(Mode.VISIBLE, state.check(game))
        assertFalse(state.verify(2, 3_200, true))
        assertTrue(state.allowsInput(overlay, 3_200, false))
        assertFalse(state.allowsInput(other, 3_200, true))
        state.visibility(false, 3_300)
        assertEquals(Mode.BLOCKED, state.check(game))
    }

    @Test fun stalledReaderWarnsOnceThenAcceptsLateFrames() {
        resume()
        assertTrue(state.probeDue(2_000))
        state.readerChanged()
        assertFalse(state.shouldWarn(9_999))
        assertTrue(state.shouldWarn(10_000))
        assertFalse(state.shouldWarn(13_000))
        assertTrue(state.probeDue(13_000))
        assertFalse(state.probeDue(13_200))
        assertFalse(state.verify(22, 13_000, true))
        assertTrue(state.verify(23, 13_500, true))
        assertFalse(state.warned)
    }
}
