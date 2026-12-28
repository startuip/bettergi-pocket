package com.bettergi.pocket.input

import com.bettergi.pocket.genshin.GenshinPackages

internal data class WindowObservation(val packageName: String, val timeMs: Long)
internal data class WindowSnapshot(val state: GameWindow, val eventTimeMs: Long = 0L)

internal enum class GameWindow {
    GAME, OTHER, UNKNOWN, DISCONNECTED;

    companion object {
        // 用最新一次窗口变化，防止缓存的使用记录覆盖刚发生的切回或切出。
        fun resolve(usage: WindowObservation?, window: WindowObservation?) = snapshot(usage, window).state

        fun snapshot(usage: WindowObservation?, window: WindowObservation?): WindowSnapshot {
            val current = when {
                usage == null -> window
                window == null -> usage
                window.timeMs > usage.timeMs -> window
                else -> usage
            } ?: return WindowSnapshot(UNKNOWN)
            val state = if (GenshinPackages.isGenshinPackage(current.packageName)) GAME else OTHER
            return WindowSnapshot(state, current.timeMs)
        }
    }
}
