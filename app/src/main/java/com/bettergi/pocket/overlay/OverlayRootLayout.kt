package com.bettergi.pocket.overlay

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/** 在子控件消费事件前暂停计时，避免长按、拖动或滚动时收起悬浮窗。 */
class OverlayRootLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var onIdle: (() -> Unit)? = null
    private val idle = Runnable { onIdle?.invoke() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartIdleTimer()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(idle)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) removeCallbacks(idle)
        val handled = super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
            (action == MotionEvent.ACTION_DOWN && !handled)) {
            restartIdleTimer()
        }
        return handled
    }

    fun restartIdleTimer() {
        removeCallbacks(idle)
        if (isAttachedToWindow) postDelayed(idle, 5_000L)
    }
}
