package com.bettergi.pocket.input

sealed interface AutomationAction

data class ClickAction(
    val x: Int,
    val y: Int,
    val durationMs: Long = 50L,
    val canExecute: (() -> Boolean)? = null,
    // 仅表示无障碍服务是否接受了手势，领取结果仍需从后续画面确认。
    val onDispatched: ((Boolean) -> Unit)? = null,
) : AutomationAction

interface AutomationController {
    fun execute(action: AutomationAction)
}

object NoOpAutomationController : AutomationController {
    override fun execute(action: AutomationAction) = Unit
}

interface ActionEmitter {
    fun emit(action: AutomationAction)
}
