package com.bettergi.pocket.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

class TriggerSettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(TriggerSettings) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var current: TriggerSettings = readFromPrefs()

    fun get(): TriggerSettings = current

    fun addListener(listener: (TriggerSettings) -> Unit) {
        listeners.add(listener)
        mainHandler.post { listener(current) }
    }

    fun removeListener(listener: (TriggerSettings) -> Unit) {
        listeners.remove(listener)
    }

    fun setScreenShareEnabled(enabled: Boolean) {
        update { it.copy(screenShareEnabled = enabled) }
    }

    fun setAutoPickEnabled(enabled: Boolean) {
        update { it.copy(autoPickEnabled = enabled) }
    }

    fun setAutoSkipEnabled(enabled: Boolean) {
        update { it.copy(autoSkipEnabled = enabled) }
    }

    fun setQuickSkipDialogueEnabled(enabled: Boolean) {
        update { it.copy(quickSkipDialogueEnabled = enabled) }
    }

    fun setDailyRewardEnabled(enabled: Boolean) = update { it.copy(dailyRewardEnabled = enabled) }

    fun setExpeditionEnabled(enabled: Boolean) = update { it.copy(expeditionEnabled = enabled) }

    fun setRedispatchEnabled(enabled: Boolean) = update { it.copy(redispatchEnabled = enabled) }

    fun setQuickTeleportEnabled(enabled: Boolean) = update { it.copy(quickTeleportEnabled = enabled) }

    fun setAutoEnterGameEnabled(enabled: Boolean) {
        update { it.copy(autoEnterGameEnabled = enabled) }
    }

    fun setAutoLaunchGenshinEnabled(enabled: Boolean) {
        update { it.copy(autoLaunchGenshinEnabled = enabled) }
    }

    private fun update(transform: (TriggerSettings) -> TriggerSettings) {
        val newValue: TriggerSettings
        synchronized(lock) {
            val old = current
            val next = transform(old)
            val entry = if (next.screenShareEnabled != old.screenShareEnabled ||
                next.autoEnterGameEnabled != old.autoEnterGameEnabled
            ) next.copy(autoEnterSession = old.autoEnterSession + 1) else next
            val dialogue = if (entry.screenShareEnabled != old.screenShareEnabled ||
                entry.autoSkipEnabled != old.autoSkipEnabled || entry.dailyRewardEnabled != old.dailyRewardEnabled ||
                entry.expeditionEnabled != old.expeditionEnabled || entry.redispatchEnabled != old.redispatchEnabled
            ) entry.copy(dialogueSession = old.dialogueSession + 1) else entry
            val updated = if (dialogue.screenShareEnabled != old.screenShareEnabled ||
                dialogue.quickTeleportEnabled != old.quickTeleportEnabled
            ) dialogue.copy(teleportSession = old.teleportSession + 1) else dialogue
            if (updated == old) return
            current = updated
            newValue = updated
            prefs.edit()
                .putBoolean(KEY_SCREEN_SHARE, updated.screenShareEnabled)
                .putBoolean(KEY_AUTO_PICK, updated.autoPickEnabled)
                .putBoolean(KEY_AUTO_SKIP, updated.autoSkipEnabled)
                .putBoolean(KEY_QUICK_SKIP, updated.quickSkipDialogueEnabled)
                .putBoolean(KEY_DAILY, updated.dailyRewardEnabled)
                .putBoolean(KEY_EXPEDITION, updated.expeditionEnabled)
                .putBoolean(KEY_REDISPATCH, updated.redispatchEnabled)
                .putBoolean(KEY_QUICK_TELEPORT, updated.quickTeleportEnabled)
                .putBoolean(KEY_AUTO_ENTER, updated.autoEnterGameEnabled)
                .putBoolean(KEY_AUTO_LAUNCH_GENSHIN, updated.autoLaunchGenshinEnabled)
                .apply()
        }
        listeners.forEach { listener ->
            mainHandler.post { listener(newValue) }
        }
    }

    private fun readFromPrefs(): TriggerSettings = TriggerSettings(
        screenShareEnabled = false,
        autoPickEnabled = prefs.getBoolean(KEY_AUTO_PICK, false),
        autoSkipEnabled = prefs.getBoolean(KEY_AUTO_SKIP, false),
        quickSkipDialogueEnabled = prefs.getBoolean(KEY_QUICK_SKIP, true),
        dailyRewardEnabled = prefs.getBoolean(KEY_DAILY, true),
        expeditionEnabled = prefs.getBoolean(KEY_EXPEDITION, true),
        redispatchEnabled = prefs.getBoolean(KEY_REDISPATCH, true),
        quickTeleportEnabled = prefs.getBoolean(KEY_QUICK_TELEPORT, false),
        autoEnterGameEnabled = prefs.getBoolean(KEY_AUTO_ENTER, false),
        autoLaunchGenshinEnabled = prefs.getBoolean(KEY_AUTO_LAUNCH_GENSHIN, false),
    )

    private companion object {
        const val PREFS_NAME = "trigger_settings"
        const val KEY_SCREEN_SHARE = "screenShareEnabled"
        const val KEY_AUTO_PICK = "autoPickEnabled"
        const val KEY_AUTO_SKIP = "autoSkipEnabled"
        const val KEY_QUICK_SKIP = "quickSkipDialogueEnabled"
        const val KEY_DAILY = "dailyRewardEnabled"
        const val KEY_EXPEDITION = "expeditionEnabled"
        const val KEY_REDISPATCH = "redispatchEnabled"
        const val KEY_QUICK_TELEPORT = "quickTeleportEnabled"
        const val KEY_AUTO_ENTER = "autoEnterGameEnabled"
        const val KEY_AUTO_LAUNCH_GENSHIN = "autoLaunchGenshinEnabled"
    }
}
