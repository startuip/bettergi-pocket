package com.bettergi.pocket.capture

/**
 * 旋转后 ImageReader 可能持续出帧，但内容仍是旧画面或黑边中的竖屏。
 * 只在恢复横屏时检查，判断结果仅用于重接画面，绝不作为点击依据。
 */
internal class LandscapeRecovery {
    enum class Decision { NONE, RECONNECT, REPORT }

    private var seenLandscape = false
    private var started: Long? = null
    val active get() = started != null
    private var retried = false
    private var firstSample: Int? = null
    private var changed = false
    var description = "等待首帧"
        private set

    fun reset() {
        seenLandscape = false
        started = null
    }

    fun resized(landscape: Boolean, now: Long) {
        // 第一次进入横屏通常还在登录或加载资源，不启动恢复计时。
        started = if (landscape && seenLandscape) now else null
        if (landscape) seenLandscape = true
        retried = false
        clearSamples()
    }

    private fun clearSamples() {
        firstSample = null
        changed = false
        description = "等待首帧"
    }

    fun confirmed(): Boolean {
        val active = started != null
        started = null
        return active
    }

    fun frame(rgba: ByteArray, width: Int, height: Int, now: Long): Decision {
        val since = started ?: return Decision.NONE
        // 仅对稀疏网格做比较，不保存像素或记录指纹。忽略透明度通道。
        var hash = 1
        var lit = 0
        var edges = 0
        for (row in 0 until 12) {
            val y = (2 * row + 1) * height / 24
            for (col in 0 until 24) {
                val x = (2 * col + 1) * width / 48
                val offset = (y * width + x) * 4
                val red = rgba[offset].toInt() and 255
                val green = rgba[offset + 1].toInt() and 255
                val blue = rgba[offset + 2].toInt() and 255
                hash = hash * 31 + (red shl 16) + (green shl 8) + blue
                if (maxOf(red, green, blue) > 15) {
                    lit++
                    if (col < 6 || col >= 18) edges++
                }
            }
        }
        if (firstSample == null) {
            firstSample = hash
            // 若系统首帧返回较慢，先交给识别引擎检查，避免刚恢复就再次重连。
            if (now - since >= 2_000L) {
                started = now
                return Decision.NONE
            }
        }
        if (hash != firstSample) changed = true
        description = when {
            lit < 4 -> "画面接近全黑"
            edges < 4 -> "画面两侧大面积黑边"
            !changed -> "采样画面未变化"
            else -> "画面有变化，尚未匹配游戏界面"
        }
        val elapsed = now - since
        val suspicious = lit < 4 || edges < 4 || !changed
        if (!retried && elapsed >= (if (suspicious) 2_000L else 5_000L)) {
            retried = true
            started = now
            return Decision.RECONNECT
        }
        if (retried && elapsed >= 7_000L) {
            started = null
            return if (suspicious) Decision.REPORT else Decision.NONE
        }
        return Decision.NONE
    }

    fun readerReplaced(now: Long) {
        if (started != null) {
            retried = true
            started = now
            clearSamples()
        }
    }
}
