package com.bettergi.pocket.trigger

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.ClickAction
import org.junit.Assert.*
import org.junit.Test

class FrameActionsTest {
    @Test fun rotationInvalidatesQueuedAndLateClicksEvenWhenDimensionsReturnToNormal() {
        var generation = 1
        var allowed = true
        val results = mutableListOf<Boolean>()
        val queued = mutableListOf<ClickAction>()
        val actions = FrameActions({ generation == 1 }, object : ActionEmitter {
            override fun emit(action: AutomationAction) { queued.add(action as ClickAction) }
        })
        val click = ClickAction(640, 570, canExecute = { allowed }, onDispatched = results::add)
        actions.emit(click)
        val guard = queued.single().canExecute!!
        assertTrue(guard())
        allowed = false
        assertFalse(guard())
        allowed = true
        generation = 3
        assertFalse(guard())
        queued.single().onDispatched!!.invoke(false)
        actions.emit(click)
        assertEquals(1, queued.size)
        assertEquals(listOf(false, false), results)
    }
}
