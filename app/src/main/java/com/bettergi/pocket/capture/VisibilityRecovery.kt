package com.bettergi.pocket.capture

import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.input.WindowSnapshot

/**
 * 单应用投屏切回横屏后，系统可能只通知尺寸变化，漏掉 visible=true。
 * 在采集锁内使用。尺寸和窗口事件只能开启只读复核，不能直接放行点击。
 */
internal class VisibilityRecovery {
    enum class Mode { VISIBLE, BLOCKED, PROBE, RECOVERED }

    var mode = Mode.VISIBLE
        private set
    private var hiddenAt = 0L
    private var returnedToLandscape = false
    private var firstFrame = -1L
    private var firstAt = 0L
    private var lastFresh = 0L
    private var nextProbe = 0L
    private var probeStarted: Long? = null
    var warned = false
        private set

    fun visibility(visible: Boolean, wallTime: Long) {
        hiddenAt = if (visible) 0L else wallTime
        returnedToLandscape = false
        mode = if (visible) Mode.VISIBLE else Mode.BLOCKED
        invalidate()
    }

    fun resized(wasPortrait: Boolean, landscape: Boolean) {
        if (mode == Mode.VISIBLE) return
        returnedToLandscape = landscape && (wasPortrait || returnedToLandscape)
        invalidate()
    }

    private fun invalidate() {
        readerChanged()
        probeStarted = null
        warned = false
        if (mode != Mode.VISIBLE) mode = Mode.BLOCKED
    }

    // 重绑读取器不能拼接新旧两帧，也不能无限延后无画面提示。
    fun readerChanged() {
        firstFrame = -1L
        lastFresh = 0L
        nextProbe = 0L
        if (mode == Mode.RECOVERED) mode = Mode.BLOCKED
    }

    // 窗口时间来自 Android 的墙钟。取帧间隔和复核超时一律用单调时钟。
    fun check(window: WindowSnapshot?): Mode {
        if (mode == Mode.VISIBLE) return mode
        val newGameEvent = window?.state == GameWindow.GAME && window.eventTimeMs > hiddenAt
        if (window == null || window.state == GameWindow.OTHER || window.state == GameWindow.DISCONNECTED ||
            (!returnedToLandscape && !newGameEvent)
        ) {
            invalidate()
            return mode
        }
        if (mode == Mode.BLOCKED) mode = Mode.PROBE
        return mode
    }

    fun probeDue(now: Long): Boolean {
        if (mode != Mode.PROBE || now < nextProbe) return false
        if (probeStarted == null) probeStarted = now
        nextProbe = now + if (warned) 500L else 200L
        return true
    }

    fun shouldWarn(now: Long): Boolean {
        val start = probeStarted ?: return false
        if (mode != Mode.PROBE || warned || now - start < 8_000L) return false
        warned = true
        return true
    }

    fun freshFrame(now: Long) {
        if (mode == Mode.RECOVERED) lastFresh = now
    }

    fun verify(sequence: Long, now: Long, matched: Boolean): Boolean {
        if (mode != Mode.PROBE || sequence <= firstFrame) return false
        if (!matched) {
            firstFrame = -1L
            return false
        }
        if (firstFrame < 0 || now - firstAt > 1_200L) {
            firstFrame = sequence
            firstAt = now
            return false
        }
        if (now - firstAt < 100L) return false
        mode = Mode.RECOVERED
        lastFresh = now
        probeStarted = null
        warned = false
        return true
    }

    // 补证画面后仍需独立的前台证据，不能向后台投屏、未知应用或桌面发送手势。
    fun allowsInput(window: WindowSnapshot?, now: Long, usageConfirmsGame: Boolean): Boolean {
        if (window == null || window.state == GameWindow.OTHER || window.state == GameWindow.DISCONNECTED) return false
        return mode == Mode.VISIBLE || (mode == Mode.RECOVERED && now - lastFresh in 0L..900L &&
            (window.state == GameWindow.GAME || (window.tentative && usageConfirmsGame)))
    }
}
