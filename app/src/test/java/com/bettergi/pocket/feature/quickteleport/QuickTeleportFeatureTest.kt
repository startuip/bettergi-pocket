package com.bettergi.pocket.feature.quickteleport

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.pathing.TaskGate
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.opencv.OpenCvRuntime
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat

class QuickTeleportFeatureTest {
    private var settings = TriggerSettings(true, false, false, false, quickTeleportEnabled = true)
    private var window = GameWindow.GAME
    private var time = 0L
    private val confirm = TeleportTarget(TeleportStep.CONFIRM, 1500, 800)
    private val option = TeleportTarget(TeleportStep.OPTION, 1250, 400)
    private var target: TeleportTarget? = confirm
    private val clicks = mutableListOf<ClickAction>()
    private val logs = mutableListOf<String>()
    private var checks = 0
    private val diagnostics = mutableListOf<String>()
    private val feature = QuickTeleportFeature(
        { _, miss -> checks++; target.also { if (it == null) miss("等待列表") } },
        { settings }, { window }, logs::add, diagnostics::add, { time },
    )

    private fun frame(index: Int, elapsed: Long = 300, fresh: Boolean = true, generation: Long = 0) {
        time += elapsed
        CaptureContent.fromBgr(Mat.zeros(1080, 2400, CvType.CV_8UC3), 2400, 1080, index).use {
            feature.onTick(FeatureTick(2400, 1080, it, fresh, generation), settings, object : ActionEmitter {
                override fun emit(action: AutomationAction) { clicks.add(action as ClickAction) }
            })
        }
    }

    @Test fun disabledByDefaultAndDoesNotNeedDialogueOrPathing() {
        assertFalse(feature.isEnabled(TriggerSettings(true, false, false, false)))
        assertFalse(feature.isEnabled(settings.copy(screenShareEnabled = false)))
        assertTrue(feature.isEnabled(settings))
        frame(1)
        val click = clicks.single()
        assertEquals(1875 to 1000, click.x to click.y)
        assertTrue(click.canExecute!!.invoke())
        assertTrue(logs.isEmpty())
        click.onDispatched!!.invoke(true)
        assertTrue(logs.single().contains("点击传送"))
        repeat(7) { frame(2 + it) }
        assertEquals(1, clicks.size)
        target = null
        frame(10, 900)
        target = confirm
        frame(11)
        assertEquals(2, clicks.size)
    }

    @Test fun movingListWaitsForNewStableFramesAndConfirmationIsSeparate() {
        target = option
        frame(1)
        frame(1)
        frame(2, fresh = false)
        assertEquals(1, checks)
        target = option.copy(y = 490)
        frame(3)
        frame(4, 100)
        assertTrue(clicks.isEmpty())
        frame(5, 100)
        assertEquals(612, clicks.single().y)
        clicks.single().onDispatched!!.invoke(true)
        frame(6, 100)
        assertEquals(1, clicks.size)
        target = confirm
        frame(7, fresh = false)
        assertEquals(1, clicks.size)
        frame(8)
        assertEquals(2, clicks.size)
        assertEquals(1000, clicks.last().y)
    }

    @Test fun ignoredWhenInBackgroundOrDisconnectedAndUnknownNeedsTwoFrames() {
        for (state in listOf(GameWindow.OTHER, GameWindow.DISCONNECTED)) {
            window = state
            frame(1)
        }
        assertEquals(0, checks)
        window = GameWindow.UNKNOWN
        frame(2)
        assertTrue(clicks.isEmpty())
        frame(3)
        val guard = clicks.single().canExecute!!
        assertTrue(guard())
        window = GameWindow.OTHER
        assertFalse(guard())
    }

    @Test fun refusesStalePendingActionsAndIndependentToggleSessions() {
        frame(1)
        val guard = clicks.single().canExecute!!
        window = GameWindow.UNKNOWN
        assertFalse(guard())
        window = GameWindow.GAME
        TaskGate.exclusiveRunning = true
        try {
            assertFalse(guard())
            frame(2)
            assertEquals(1, checks)
        } finally { TaskGate.exclusiveRunning = false }
        settings = settings.copy(quickTeleportEnabled = false)
        assertFalse(guard())
        settings = settings.copy(quickTeleportEnabled = true, teleportSession = 2)
        assertFalse(guard())
        frame(3)
        assertEquals(2, clicks.size)
        time += 551
        assertFalse(clicks.last().canExecute!!.invoke())
    }

    @Test fun neverCombinesOptionsAcrossRotationOrSwitchOff() {
        target = option
        frame(1)
        frame(2, generation = 1)
        settings = settings.copy(teleportSession = 2)
        frame(3, generation = 1)
        assertTrue(clicks.isEmpty())
        frame(4, generation = 1)
        assertEquals(1, clicks.size)
    }

    @Test fun failedGestureCanRetryWithoutRapidTaps() {
        frame(1)
        clicks.single().onDispatched!!.invoke(false)
        frame(2)
        frame(3)
        assertEquals(1, clicks.size)
        frame(4)
        assertEquals(2, clicks.size)
    }

    @Test fun acceptedOptionThatStaysVisibleMayRetryOnceAfterTwoNewFrames() {
        target = option
        frame(1)
        frame(2)
        clicks.single().onDispatched!!.invoke(true)
        repeat(4) { frame(3 + it) }
        assertEquals(1, clicks.size)
        frame(7, 200)
        assertEquals(2, clicks.size)
        clicks.last().onDispatched!!.invoke(true)
        assertTrue(logs.last().contains("重试选择传送项"))
        repeat(10) { frame(8 + it) }
        assertEquals(2, clicks.size)
        target = confirm
        frame(18)
        assertEquals(3, clicks.size)
        assertEquals(1000, clicks.last().y)
    }

    @Test fun movingToAnotherListRequiresNewVerificationWithoutWaitingForOldMenu() {
        target = option
        frame(1)
        frame(2)
        clicks.single().onDispatched!!.invoke(true)
        target = option.copy(y = 580)
        frame(3)
        assertEquals(1, clicks.size)
        frame(4)
        assertEquals(725, clicks.last().y)
        window = GameWindow.OTHER
        assertFalse(clicks.last().canExecute!!.invoke())
    }

    @Test fun listDiagnosticsAreRateLimitedAndStayOutOfOverlay() {
        target = null
        repeat(11) { frame(it) }
        assertEquals(2, diagnostics.size)
        assertTrue(logs.isEmpty())
        assertTrue(clicks.isEmpty())
    }

    companion object {
        @BeforeClass @JvmStatic fun init() = assertTrue(OpenCvRuntime.ensureLoaded())
    }
}
