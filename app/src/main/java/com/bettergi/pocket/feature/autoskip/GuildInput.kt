package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.recognition.IntRect
import kotlin.math.abs

/** 主线程只回报手势是否提交成功，领奖流程的状态始终由识别线程推进。 */
internal class GuildInput(
    private val now: () -> Long,
    private val enabled: () -> Boolean,
    private val canClaim: (Long) -> Boolean,
    private val window: () -> GameWindow,
    private val log: (String) -> Unit,
) {
    private class Request(val start: Long, val advance: () -> Unit) {
        @Volatile var accepted: Boolean? = null
    }
    private data class Observation(val frame: Int, val time: Long, val target: IntRect)
    @Volatile private var pending: Request? = null
    private var observation: Observation? = null
    private var inVerifiedFlow = false
    private var lastNotice: String? = null

    fun reset() {
        pending = null
        observation = null
        inVerifiedFlow = false
        lastNotice = null
    }

    fun notice(message: String) {
        if (lastNotice != message) log(message)
        lastNotice = message
    }

    fun waiting(start: Long): Boolean {
        val request = pending ?: return false
        val accepted = request.accepted
        if (accepted == null && start - request.start <= MAX_FRAME_AGE_MS) return true
        pending = null
        if (accepted == true) {
            request.advance()
            inVerifiedFlow = true
            lastNotice = null
        } else {
            notice("手势未提交，重新识别当前画面")
        }
        return false
    }

    fun tap(
        session: Long, frame: Int, start: Long, actions: ActionEmitter, pairedMenu: Boolean = false,
    ): GuildTap = { target, message, advance ->
        val state = window()
        val box = target.toNativeCaptureRect()
        // 部分系统不提供前台包名。仅在两帧都看到对话历史、两个协会入口且金字目标稳定时补证。
        val previous = observation
        val sameTarget = pairedMenu && previous != null && previous.frame != frame &&
            start - previous.time in 80..1_300 &&
            abs(previous.target.centerY - box.centerY) <= box.height / 2 &&
            abs(previous.target.centerX - box.centerX) <= box.height
        val verified = inVerifiedFlow || sameTarget
        val blocked = when {
            state == GameWindow.DISCONNECTED -> "无障碍服务未连接，等待恢复"
            state == GameWindow.OTHER -> "原神不在前台，切回游戏后重试"
            !enabled() || !canClaim(session) -> "请确认原神在前台、共享和自动对话已开启"
            now() - start > MAX_FRAME_AGE_MS -> "领奖识别帧已过期，等待下一帧"
            state == GameWindow.UNKNOWN && !verified -> "未获取前台包名，等待连续两帧确认凯瑟琳菜单"
            else -> null
        }
        if (blocked != null) {
            observation = if (state == GameWindow.UNKNOWN && pairedMenu && now() - start <= MAX_FRAME_AGE_MS)
                Observation(frame, start, box) else null
            if (state == GameWindow.DISCONNECTED || state == GameWindow.OTHER) inVerifiedFlow = false
            notice(blocked)
        } else {
            val request = Request(start, advance)
            pending = request
            val valid = {
                pending === request && now() - start <= MAX_FRAME_AGE_MS && enabled() && canClaim(session) &&
                    when (window()) {
                        GameWindow.GAME -> true
                        GameWindow.UNKNOWN -> verified
                        else -> false
                    }
            }
            val x = box.centerX
            val y = box.centerY
            actions.emit(ClickAction(x, y, canExecute = valid, onDispatched = { accepted ->
                if (accepted && pending === request) log("$message ($x, $y)")
                request.accepted = accepted
            }))
        }
    }

    companion object {
        const val MAX_FRAME_AGE_MS = 900L
    }
}
