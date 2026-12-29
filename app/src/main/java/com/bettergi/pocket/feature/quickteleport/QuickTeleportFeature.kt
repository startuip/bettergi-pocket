package com.bettergi.pocket.feature.quickteleport

import android.os.SystemClock
import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.pathing.TaskGate
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import com.bettergi.pocket.trigger.TriggerFeature
import kotlin.math.abs

internal class QuickTeleportFeature(
    private val detect: (ImageRegion, (String) -> Unit) -> TeleportTarget?,
    private val currentSettings: () -> TriggerSettings,
    private val gameWindow: () -> GameWindow,
    private val log: (String) -> Unit,
    private val diagnostic: (String) -> Unit = {},
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : TriggerFeature {
    override val key = "quickTeleport"

    private class Request(val target: TeleportTarget, val started: Long, val retry: Boolean) {
        @Volatile var accepted: Boolean? = null
    }

    private var session = -1L
    private var generation = -1L
    private var lastFrame: Int? = null
    private var lastSeen = 0L
    private var nextCheck = 0L
    private var candidate: TeleportTarget? = null
    private var firstSeen = 0L
    private var nextDiagnostic = 0L
    @Volatile private var request: Request? = null

    override fun isEnabled(settings: TriggerSettings): Boolean =
        settings.screenShareEnabled && settings.quickTeleportEnabled &&
            (session != settings.teleportSession || now() >= nextCheck)

    override fun onTick(tick: FeatureTick, settings: TriggerSettings, actions: ActionEmitter) {
        if (!isEnabled(settings) || TaskGate.exclusiveRunning) return
        if (session != settings.teleportSession || generation != tick.generation) {
            reset()
            session = settings.teleportSession
            generation = tick.generation
        }
        val content = tick.content ?: return
        if (!tick.fresh || lastFrame == content.frameIndex) return
        lastFrame = content.frameIndex
        val start = now()
        nextCheck = start + 300
        val window = gameWindow()
        if (tick.screenWidth <= tick.screenHeight || !allowed(window)) {
            reset()
            return
        }
        val area = content.captureRectArea
        val target = detect(area) { reason ->
            if (start >= nextDiagnostic) {
                diagnostic("快速传送：$reason")
                nextDiagnostic = start + 3_000
            }
        }
        if (target == null) {
            candidate = null
            // 短暂淡出或漏检不能导致同一按钮被连续点击。
            if (start - lastSeen > 650) request = null
            return
        }
        tick.gameRecognized = true
        fun samePlace(other: TeleportTarget) = other.step == target.step &&
            abs(other.x - target.x) <= area.height / 70 && abs(other.y - target.y) <= area.height / 70
        var retry = false
        val previous = request
        if (previous != null) {
            when (previous.accepted) {
                null -> if (start - previous.started <= MAX_AGE) return
                true -> if (previous.target.step == target.step && start - lastSeen <= 1200 &&
                    (target.step == TeleportStep.CONFIRM || samePlace(previous.target))
                ) {
                    // 系统接受手势不等于游戏收到了点击。只对仍在原处的列表重试一次，绝不连按传送按钮。
                    if (target.step != TeleportStep.OPTION || previous.retry || start - previous.started < 1200) {
                        lastSeen = start
                        return
                    }
                    retry = true
                }
                false -> if (start - previous.started < 800) return
            }
            if (!retry) request = null
        }

        // 列表动画和临时浮层都要用不同的新帧复核。普通传送面板可直接确认。
        val prior = candidate
        val stable = prior != null && samePlace(prior) && start - lastSeen <= 800
        lastSeen = start
        if (!stable) {
            candidate = target
            firstSeen = start
        }
        val verified = stable && start - firstSeen >= 200
        if ((target.step == TeleportStep.OPTION || window == GameWindow.UNKNOWN) && !verified) {
            nextCheck = start + 200
            return
        }
        val (x, y) = area.derive(target.x, target.y).centerOnNativeCapture()
        if (x !in 0 until tick.screenWidth || y !in 0 until tick.screenHeight || now() - start > MAX_AGE) return
        val current = Request(target, start, retry)
        request = current
        candidate = null
        // 选择列表项后只在后续新帧查找真正的传送按钮，不按固定坐标连点。
        if (target.step == TeleportStep.OPTION) nextCheck = now() + 100
        actions.emit(ClickAction(x, y, canExecute = {
            val latest = currentSettings()
            request === current && now() - start <= MAX_AGE && !TaskGate.exclusiveRunning &&
                latest.screenShareEnabled && latest.quickTeleportEnabled &&
                latest.teleportSession == settings.teleportSession && allowed(gameWindow(), verified)
        }, onDispatched = { accepted ->
            current.accepted = accepted
            val action = when {
                target.step == TeleportStep.CONFIRM -> "点击传送"
                retry -> "重试选择传送项"
                else -> "选择传送项"
            }
            if (accepted) log("快速传送：$action ($x, $y)") else log("快速传送：手势未提交")
        }))
    }

    private fun allowed(window: GameWindow, allowUnknown: Boolean = true) =
        window == GameWindow.GAME || (allowUnknown && window == GameWindow.UNKNOWN)

    private fun reset() {
        lastFrame = null
        nextDiagnostic = 0L
        candidate = null
        request = null
    }

    private companion object {
        const val MAX_AGE = 550L
    }
}
