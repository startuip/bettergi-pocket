package com.bettergi.pocket.feature.autoenter

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.input.WindowSnapshot
import com.bettergi.pocket.pathing.TaskGate
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.OcrText
import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import com.bettergi.pocket.trigger.TriggerFeature
import kotlin.math.roundToInt

internal enum class EntryStatus(val title: String) {
    WAITING("等待原神"), FOREGROUND("原神前台"), PLAYING("游戏中"), AWAY("已切出"), TIMEOUT("已超时"),
}

/** 入口 OCR 只运行一轮。成功后保留轻量窗口监听，切回游戏时只重新确认画面。 */
internal class AutoEnterGameFeature(
    private val inGame: (CaptureContent) -> Boolean,
    private val currentSettings: () -> TriggerSettings,
    // 共享内容不可见或手机处于竖屏时返回 null，不能用仍然留在投屏里的横屏画面。
    private val window: () -> WindowSnapshot?,
    private val log: (String) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val onStatus: (EntryStatus) -> Unit = {},
    private val onError: (String, Exception) -> Unit = { _, _ -> },
    private val executor: Executor = Executor { it.run() },
) : TriggerFeature {
    override val key = "AutoEnterGame"
    private var session = -1L
    private var deadline = 0L
    private var nextPoll = 0L
    private var nextCheck = 0L
    private var nextOcr = 0L
    private var lastFrame = -1
    private var captureGeneration = -1L
    private var observed: WindowSnapshot? = null
    private var status: EntryStatus? = null
    private var confirmUntil = 0L
    private var verifyWindowBy = 0L
    private var entered = false
    @Volatile private var epoch = 0L
    @Volatile private var recognizing = false

    // 仅由串行 OCR 任务读写，切换入口文字后无需等待旧按钮的重试冷却。
    private var clickedSession = -1L
    private var clickedLabel = ""
    private var retryAt = 0L

    private fun report(value: EntryStatus, message: String) {
        if (status == value) return
        status = value
        onStatus(value)
        log(message)
    }

    private fun observe(value: WindowSnapshot?) {
        if (status != null && observed == value) return
        val previous = observed
        observed = value
        epoch++
        // 连续的悬浮窗事件会更新时间戳，不要因此丢掉刚刚匹配的第一帧。
        if (previous?.tentative != true || value?.tentative != true) confirmUntil = 0L
        nextCheck = 0L
        nextOcr = 0L
        if (value?.tentative == true && status == EntryStatus.PLAYING) {
            // 临时窗口使排队的点击立即失效。保留显示，等待两张新画面；无帧也必须能超时。
            if (verifyWindowBy == 0L) verifyWindowBy = now() + WINDOW_CHECK_MS
            return
        }
        verifyWindowBy = 0L
        when {
            value == null || value.state == GameWindow.OTHER -> {
                if (entered || previous?.state == GameWindow.GAME || status == EntryStatus.AWAY) {
                    // 切出时投屏管线可能再送来几张旧画面。新的原神窗口事件会立即解除等待。
                    if (value != null) nextCheck = now() + CONFIRM_MS
                    report(EntryStatus.AWAY, if (entered) "已离开原神画面" else "已离开原神画面，暂停自动进入")
                } else {
                    report(EntryStatus.WAITING, "等待原神切到前台")
                }
            }
            status == EntryStatus.PLAYING -> Unit
            entered && value.tentative -> report(EntryStatus.WAITING, "正在重新确认游戏画面")
            value.state == GameWindow.GAME -> report(EntryStatus.FOREGROUND, "原神已在前台，等待游戏画面")
            else -> report(EntryStatus.WAITING, "等待游戏画面，自动点击需要无障碍连接和原神前台确认")
        }
    }

    override fun isEnabled(settings: TriggerSettings): Boolean {
        if (!settings.screenShareEnabled || !settings.autoEnterGameEnabled) return false
        val time = now()
        if (session != settings.autoEnterSession) {
            session = settings.autoEnterSession
            deadline = time + TIMEOUT_MS
            nextPoll = 0L
            lastFrame = -1
            entered = false
            status = null
            observed = null
            verifyWindowBy = 0L
        }
        if (!entered && time >= deadline) {
            report(EntryStatus.TIMEOUT, "自动进入游戏已超时，重新开启可重试")
            return false
        }
        // TriggerEngine 在取帧之前轮询。单应用共享切到桌面后可能完全不再出帧。
        if (time >= nextPoll) {
            nextPoll = time + POLL_MS
            observe(window())
        }
        if (verifyWindowBy != 0L && time >= verifyWindowBy) {
            verifyWindowBy = 0L
            confirmUntil = 0L
            report(EntryStatus.AWAY, "已离开原神画面")
        }
        return (status != EntryStatus.PLAYING || verifyWindowBy != 0L) && observed != null && time >= nextCheck
    }

    override fun onTick(tick: FeatureTick, settings: TriggerSettings, actions: ActionEmitter) {
        val content = tick.content ?: return
        if (!isEnabled(settings) || !tick.fresh) return
        if (captureGeneration != tick.generation) {
            captureGeneration = tick.generation
            epoch++
            lastFrame = -1
            confirmUntil = 0L
        }
        if (content.frameIndex == lastFrame) return
        lastFrame = content.frameIndex
        if (tick.screenWidth <= tick.screenHeight) {
            observe(null)
            return
        }
        val start = now()
        nextCheck = start + POLL_MS
        val before = observed ?: return
        // 不让慢 OCR 或缺失的窗口包名阻塞主界面识别。识别过程中可能已切屏。
        val playing = inGame(content)
        val current = window()
        if (current != before) {
            observe(current)
            return
        }
        val config = currentSettings()
        if (config.autoEnterSession != session || !config.screenShareEnabled || !config.autoEnterGameEnabled) return
        if (playing) {
            // 只有新画面可以补证状态，不能用它授权点击其他应用。
            if (before.state != GameWindow.GAME && start >= confirmUntil) {
                confirmUntil = start + CONFIRM_MS
                return
            }
            tick.gameRecognized = true
            val returning = entered
            verifyWindowBy = 0L
            entered = true
            epoch++
            report(EntryStatus.PLAYING, if (returning) "已回到游戏" else "已进入游戏，本次自动进入结束")
            return
        }
        confirmUntil = 0L
        if (entered || before.state != GameWindow.GAME || recognizing || start < nextOcr) return
        nextOcr = start + INTERVAL_MS
        val area = content.captureRectArea
        val roi = IntRect(area.width / 3, area.height / 2, area.width / 3, area.height / 2)
        // submat 持有像素引用，原帧关闭后仍可读。只允许一个任务在途，不积压旧帧。
        val crop = area.deriveCrop(roi)
        val expiresAt = minOf(deadline, start + RESULT_TTL_MS)
        val requestEpoch = epoch
        recognizing = true
        try {
            executor.execute {
                try {
                    crop.use { recognize(it, area.width, area.height, settings, actions, expiresAt, requestEpoch, before) }
                } catch (e: Exception) {
                    Log.e(key, "入口识别失败", e)
                    onError("入口识别失败", e)
                } finally {
                    recognizing = false
                }
            }
        } catch (_: RejectedExecutionException) {
            crop.close()
            recognizing = false
        }
    }

    private fun recognize(
        crop: ImageRegion, width: Int, height: Int, settings: TriggerSettings,
        actions: ActionEmitter, expiresAt: Long,
        requestEpoch: Long, sourceWindow: WindowSnapshot,
    ) {
        val lines = crop.findMulti(RecognitionObject.ocrThis())
        val target = findEntry(lines, width, height, crop.x, crop.y) ?: return
        val label = OcrText.normalize(target.text).lowercase()
        if (clickedSession == settings.autoEnterSession && label == clickedLabel && now() < retryAt) return
        val (x, y) = target.centerOnNativeCapture()
        // OCR 可能跨越切换应用、停止共享、开始地图追踪等操作，派发手势前再次核对。
        val canClick = {
            val current = currentSettings()
            current.screenShareEnabled && current.autoEnterGameEnabled &&
                current.autoEnterSession == settings.autoEnterSession && now() < expiresAt &&
                !TaskGate.exclusiveRunning && epoch == requestEpoch && window() == sourceWindow
        }
        if (canClick()) {
            clickedSession = settings.autoEnterSession
            clickedLabel = label
            retryAt = now() + RETRY_MS
            actions.emit(ClickAction(x, y, canExecute = canClick, onDispatched = { accepted ->
                if (accepted && epoch == requestEpoch) log("已识别游戏入口，尝试点击")
            }))
        }
    }

    companion object {
        private val HUD_SCALES = doubleArrayOf(1.11, 1.06, 0.94, 1.16)

        // 首次进入时 HUD 标定可能还未刷新。只在左上角尝试手机上常见的图标尺寸。
        internal fun hasPaimon(area: ImageRegion, paimon: RecognitionObject): Boolean {
            if (area.exists(paimon)) return true
            val source = paimon.referenceBoundingBox ?: return false
            val scaled = paimon.clone()
            return HUD_SCALES.any { ratio ->
                scaled.referenceBoundingBox = source.copy(
                    width = (source.width * ratio).roundToInt(),
                    height = (source.height * ratio).roundToInt(),
                )
                val hit = area.find(scaled)
                hit.isExist() && hit.y + hit.height / 2 in area.height / 40..area.height / 12
            }
        }

        private const val POLL_MS = 200L
        private const val WINDOW_CHECK_MS = 900L
        private const val CONFIRM_MS = 1_200L
        private const val INTERVAL_MS = 500L
        private const val RETRY_MS = 2_000L
        private const val RESULT_TTL_MS = 2_000L
        private const val TIMEOUT_MS = 5 * 60_000L
        private val labels = setOf(
            "点击进入", "点击进入游戏", "进入游戏", "开始游戏", "点击任意处进入游戏", "点击屏幕进入游戏", "轻触进入",
            "點擊進入", "點擊進入遊戲", "進入遊戲", "開始遊戲", "點擊任意處進入遊戲", "點擊螢幕進入遊戲", "輕觸進入",
            "taptostart", "taptobegin", "taptoenter", "startgame", "entergame",
        )

        // 仅接受居中的完整按钮文字。多处命中时等待下一帧，避免点到遮罩下的入口。
        internal fun findEntry(
            lines: List<Region>, width: Int, height: Int, offsetX: Int = 0, offsetY: Int = 0,
        ): Region? =
            lines.singleOrNull { line ->
                val rect = line.toRect().offset(offsetX, offsetY)
                rect.centerX in width * 2 / 5..width * 3 / 5 &&
                    rect.centerY in height / 2..height * 97 / 100 &&
                    OcrText.normalize(line.text).lowercase() in labels
            }
    }
}
