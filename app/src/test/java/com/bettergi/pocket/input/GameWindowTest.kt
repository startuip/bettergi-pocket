package com.bettergi.pocket.input

import org.junit.Assert.assertEquals
import org.junit.Test

class GameWindowTest {
    private val game = "com.miHoYo.Yuanshen"
    private val other = "com.example.launcher"

    @Test
    fun `new accessibility event overrides cached usage after returning or leaving`() {
        assertEquals(GameWindow.GAME, GameWindow.resolve(WindowObservation(other, 80), WindowObservation(game, 90)))
        assertEquals(GameWindow.OTHER, GameWindow.resolve(WindowObservation(game, 80), WindowObservation(other, 90)))
    }

    @Test
    fun `new usage event beats a stale accessibility window`() {
        assertEquals(GameWindow.OTHER, GameWindow.resolve(WindowObservation(other, 120), WindowObservation(game, 90)))
        assertEquals(GameWindow.GAME, GameWindow.resolve(WindowObservation(game, 120), WindowObservation(other, 90)))
    }

    @Test
    fun `absence of evidence is distinct from a known other app`() {
        assertEquals(GameWindow.UNKNOWN, GameWindow.resolve(null, null))
        assertEquals(GameWindow.GAME, GameWindow.resolve(null, WindowObservation(game, 90)))
        assertEquals(GameWindow.OTHER, GameWindow.resolve(WindowObservation(other, 100), null))
    }
}
