package com.bettergi.pocket.trigger

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.settings.TriggerSettings

/**
 * 一拍触发上下文。[content] 仅在有功能声明 [TriggerFeature.needsFrame] 时才会构建。
 */
class FeatureTick @JvmOverloads constructor(
    val screenWidth: Int,
    val screenHeight: Int,
    val content: CaptureContent?,
    val fresh: Boolean = true,
    val generation: Long = 0L,
) {
    // 只用于停止横屏恢复检测，不能据此放行点击。
    internal var gameRecognized = false
    // 只缩短本帧快跳后的下一次等待，不跨帧保存。
    internal var quickSkipRequested = false
}

// OCR 完成和主线程派发手势都可能晚于旋转。即使切回相同尺寸，也不能再用旧坐标。
internal class FrameActions(
    private val current: () -> Boolean,
    private val delegate: ActionEmitter,
) : ActionEmitter {
    override fun emit(action: AutomationAction) {
        when (action) {
            is ClickAction -> if (current()) {
                delegate.emit(action.copy(canExecute = { current() && action.canExecute?.invoke() != false }))
            } else {
                action.onDispatched?.invoke(false)
            }
        }
    }
}

interface TriggerFeature {
    val key: String

    fun isEnabled(settings: TriggerSettings): Boolean

    /**
     * 本拍是否需要拷贝图像并做 OpenCV。
     * 不需要时引擎只丢弃积压帧，避免全屏 RGBA 拷贝和 Mat 转换。
     */
    fun needsFrame(settings: TriggerSettings): Boolean = isEnabled(settings)

    fun onTick(tick: FeatureTick, settings: TriggerSettings, actions: ActionEmitter)
}
