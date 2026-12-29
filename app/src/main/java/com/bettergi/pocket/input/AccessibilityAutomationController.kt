package com.bettergi.pocket.input

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bettergi.pocket.overlay.OverlayWindowController

class AccessibilityAutomationController(
    private val overlayController: OverlayWindowController,
    private val onWarning: (String) -> Unit,
) : AutomationController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val restorePassthrough = Runnable { overlayController.restoreClickPassthrough() }

    override fun execute(action: AutomationAction) {
        when (action) {
            is ClickAction -> executeClick(action)
        }
    }

    private fun executeClick(action: ClickAction) {
        if (!InputAccessibilityService.isConnected()) {
            action.onDispatched?.invoke(false)
            Log.w(TAG, "skip click, accessibility service is not connected")
            onWarning("无障碍服务未连接，跳过点击 (${action.x}, ${action.y})")
            return
        }
        mainHandler.post {
            if (action.canExecute?.invoke() == false) {
                action.onDispatched?.invoke(false)
                return@post
            }
            val needPassthrough = overlayController.prepareClickPassthrough(action.x, action.y)
            val dispatched = InputAccessibilityService.click(action.x, action.y, action.durationMs)
            action.onDispatched?.invoke(dispatched)
            if (!dispatched) {
                if (needPassthrough) {
                    overlayController.restoreClickPassthrough()
                }
                Log.w(TAG, "dispatchGesture failed at ${action.x},${action.y}")
                onWarning("无障碍手势提交失败 (${action.x}, ${action.y})")
                return@post
            }
            if (needPassthrough) {
                // 每次穿透都要独立归还一次，否则重叠点击会使日志窗口永久不可触摸。
                mainHandler.postDelayed(restorePassthrough, action.durationMs + RESTORE_TOUCH_DELAY_MS)
            }
        }
    }

    private companion object {
        const val TAG = "BetterGI.Input"
        const val RESTORE_TOUCH_DELAY_MS = 40L
    }
}
