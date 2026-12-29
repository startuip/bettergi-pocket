package com.bettergi.pocket.input

import org.junit.Assert.assertEquals
import org.junit.Test

class GameWindowTest {
    private val game = "com.miHoYo.Yuanshen"
    private val other = "com.example.launcher"

    @Test
    fun `floating UI is not an app switch but launcher and activities are`() {
        val tools = "com.example.gameassistant"
        assertEquals(true, GameWindow.tentativeWindow(tools, "android.widget.FrameLayout", true, other))
        assertEquals(true, GameWindow.tentativeWindow(tools, "com.example.Panel", false, other))
        assertEquals(false, GameWindow.tentativeWindow(tools, "com.example.MainActivity", false, other))
        assertEquals(false, GameWindow.tentativeWindow(tools, "com.example.Main", true, other))
        assertEquals(false, GameWindow.tentativeWindow(other, "android.widget.FrameLayout", false, other))
        assertEquals(false, GameWindow.tentativeWindow(game, "com.example.Panel", false, other))
    }

    @Test
    fun `overlay cannot override confirmed foreground of a different application`() {
        val overlay = WindowObservation("com.example.floating", 90, tentative = true)
        assertEquals(WindowSnapshot(GameWindow.UNKNOWN, 90, true), GameWindow.snapshot(null, overlay))
        assertEquals(WindowSnapshot(GameWindow.UNKNOWN, 90, true),
            GameWindow.snapshot(WindowObservation(game, 80), overlay))
        assertEquals(GameWindow.OTHER, GameWindow.resolve(WindowObservation(other, 80), overlay))
        assertEquals(GameWindow.GAME, GameWindow.resolve(WindowObservation(game, 100), overlay))
    }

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
