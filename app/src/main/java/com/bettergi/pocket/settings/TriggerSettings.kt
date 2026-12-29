package com.bettergi.pocket.settings

data class TriggerSettings(
    val screenShareEnabled: Boolean,
    val autoPickEnabled: Boolean,
    val autoSkipEnabled: Boolean,
    val quickSkipDialogueEnabled: Boolean,
    val autoLaunchGenshinEnabled: Boolean = false,
    val autoEnterGameEnabled: Boolean = false,
    // 不持久化。重新共享或重新开启时，旧帧和待执行点击立即失效。
    val autoEnterSession: Long = 0,
    val dailyRewardEnabled: Boolean = true,
    val expeditionEnabled: Boolean = true,
    val redispatchEnabled: Boolean = true,
    val dialogueSession: Long = 0,
    val quickTeleportEnabled: Boolean = false,
    val teleportSession: Long = 0,
)
