package com.bettergi.pocket.trigger

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.bettergi.pocket.capture.ScreenCaptureController
import com.bettergi.pocket.capture.VisibilityRecovery
import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.AutomationController
import com.bettergi.pocket.pathing.TaskGate
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.settings.TriggerSettingsRepository

private const val TICK_INTERVAL_MS = 100L
private const val QUICK_SKIP_INTERVAL_MS = 90L

// 识别时间计入轮询周期；慢帧不追赶积压任务。
internal fun nextTickDelayMs(elapsedMs: Long, quickSkipRequested: Boolean, settings: TriggerSettings): Long {
    val quick = quickSkipRequested && settings.screenShareEnabled && settings.autoSkipEnabled &&
        settings.quickSkipDialogueEnabled
    val interval = if (quick) QUICK_SKIP_INTERVAL_MS else TICK_INTERVAL_MS
    return (interval - elapsedMs).coerceAtLeast(16L)
}

class TriggerEngine internal constructor(
    private val settingsRepository: TriggerSettingsRepository,
    private val captureController: ScreenCaptureController,
    private val features: List<TriggerFeature>,
    private val actionController: AutomationController,
    private val visibility: () -> VisibilityRecovery.Mode,
    private val recognizeGame: (CaptureContent) -> Boolean,
    private val inputAllowed: () -> Boolean,
    private val onRecovered: () -> Unit,
    private val onError: (String, Exception) -> Unit,
) {
    private val thread = HandlerThread("TriggerEngine").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        handler.post(tickRunnable)
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
    }

    fun release() {
        stop()
        thread.quitSafely()
    }

    // 识别任务可能在本帧处理结束后才完成。控制器统一在主线程派发手势。
    private val emitter = object : ActionEmitter {
        override fun emit(action: AutomationAction) {
            if (running && !TaskGate.exclusiveRunning) actionController.execute(action)
        }
    }

    private fun actionsFor(generation: Long) = FrameActions(
        { running && !TaskGate.exclusiveRunning && captureController.isCurrent(generation) &&
            inputAllowed() && captureController.isCurrent(generation) }, emitter,
    )

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return

            val settings = settingsRepository.get()
            if (!settings.screenShareEnabled) {
                stop()
                return
            }

            if (!captureController.isRunning()) {
                handler.postDelayed(this, WAIT_CAPTURE_MS)
                return
            }

            val started = SystemClock.uptimeMillis()
            var quickSkipRequested = false
            try {
                // 保留窗口状态轮询。地图追踪仍然独占截图和点击。
                val enabled = features.filter { it.isEnabled(settings) }
                if (TaskGate.exclusiveRunning) {
                    handler.postDelayed(this, WAIT_CAPTURE_MS)
                    return
                }
                val generation = captureController.generation
                val size = captureController.capturedSize()
                // 自动进入在切出后会主动停取帧。即使此拍没有启用的触发器，也要能单独复核。
                val mode = visibility()
                val probe = mode == VisibilityRecovery.Mode.PROBE &&
                    (settings.autoEnterGameEnabled || settings.autoSkipEnabled || settings.quickTeleportEnabled)
                if ((!probe && enabled.isEmpty()) || mode == VisibilityRecovery.Mode.BLOCKED ||
                    size == null || size.first <= size.second) {
                    captureController.discardLatestImages()
                    handler.postDelayed(this, TICK_INTERVAL_MS)
                    return
                }
                val needFrame = probe || enabled.any { it.needsFrame(settings) }
                if (needFrame) {
                    val captured = captureController.acquireTriggerFrame(generation, probe)
                    if (captured != null) {
                        CaptureContent.fromBgr(captured.bgr, captured.width, captured.height, captured.sequence.toInt()).use { content ->
                            if (captured.width <= captured.height) return@use
                            if (probe) {
                                // 两张复核帧都只用于识别。通过后从下一张新帧开始处理自动操作。
                                val matched = recognizeGame(content)
                                if (visibility() == VisibilityRecovery.Mode.PROBE &&
                                    captureController.confirmVisibility(captured, matched)) onRecovered()
                                return@use
                            }
                            val tick = FeatureTick(captured.width, captured.height, content, captured.fresh, captured.generation)
                            val actions = actionsFor(tick.generation)
                            for (feature in enabled) {
                                if (!captureController.isCurrent(tick.generation)) return@use
                                feature.onTick(tick, settings, actions)
                            }
                            if (tick.fresh && tick.gameRecognized) captureController.confirmGameFrame(tick.generation)
                            quickSkipRequested = tick.quickSkipRequested
                        }
                    } else if (!probe) {
                        val tick = FeatureTick(size.first, size.second, content = null, generation = generation)
                        enabled.filterNot { it.needsFrame(settings) }
                            .forEach { it.onTick(tick, settings, actionsFor(generation)) }
                    }
                } else {
                    captureController.discardLatestImages()
                    val tick = FeatureTick(size.first, size.second, content = null, generation = generation)
                    enabled.forEach { it.onTick(tick, settings, actionsFor(generation)) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "recognize frame failed", e)
                onError("画面识别失败", e)
            }

            val elapsed = SystemClock.uptimeMillis() - started
            if (running) handler.postDelayed(this, nextTickDelayMs(elapsed, quickSkipRequested, settingsRepository.get()))
        }
    }

    private companion object {
        const val TAG = "BetterGI.Engine"
        const val WAIT_CAPTURE_MS = 300L
    }
}
