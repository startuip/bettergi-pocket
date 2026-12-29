package com.bettergi.pocket.input

import com.bettergi.pocket.genshin.GenshinPackages

internal data class WindowObservation(
    val packageName: String,
    val timeMs: Long,
    val tentative: Boolean = false,
)
internal data class WindowSnapshot(
    val state: GameWindow,
    val eventTimeMs: Long = 0L,
    val tentative: Boolean = false,
)

internal enum class GameWindow {
    GAME, OTHER, UNKNOWN, DISCONNECTED;

    companion object {
        // TYPE_WINDOW_STATE_CHANGED 也会来自游戏工具栏、通知和弹窗。
        // 桌面、Activity 和全屏应用切换仍然立即拦截，临时窗口只允许走画面复核。
        fun tentativeWindow(pkg: String, type: String, fullScreen: Boolean, home: String?): Boolean {
            if (GenshinPackages.isGenshinPackage(pkg) || pkg == home || type.endsWith("Activity")) return false
            return !fullScreen || type.startsWith("android.widget.") || type.startsWith("android.view.") ||
                type.endsWith("Dialog") || type.endsWith("PopupWindow")
        }

        // 用最新一次窗口变化，防止缓存的使用记录覆盖刚发生的切回或切出。
        fun resolve(usage: WindowObservation?, window: WindowObservation?) = snapshot(usage, window).state

        fun snapshot(usage: WindowObservation?, window: WindowObservation?): WindowSnapshot {
            val current = when {
                usage == null -> window
                window == null -> usage
                window.timeMs > usage.timeMs -> window
                else -> usage
            } ?: return WindowSnapshot(UNKNOWN)
            if (current.tentative) {
                // 使用记录明确指出另一应用在前台时，浮层不能降低这条证据的优先级。
                if (usage != null && !GenshinPackages.isGenshinPackage(usage.packageName)) {
                    return WindowSnapshot(OTHER, usage.timeMs)
                }
                return WindowSnapshot(UNKNOWN, current.timeMs, tentative = true)
            }
            val state = if (GenshinPackages.isGenshinPackage(current.packageName)) GAME else OTHER
            return WindowSnapshot(state, current.timeMs)
        }
    }
}
