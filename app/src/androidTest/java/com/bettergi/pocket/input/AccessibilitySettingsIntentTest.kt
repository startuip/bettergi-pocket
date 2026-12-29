package com.bettergi.pocket.input

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class AccessibilitySettingsIntentTest {
    private val service = ComponentName(
        "com.bettergi.pocket.autoenter",
        "com.bettergi.pocket.input.InputAccessibilityService",
    )

    @Test
    fun detailsPassesTheFlattenedServiceAsAString() {
        val intent = AccessibilitySettings.detailsIntent(service)
        assertEquals("android.settings.ACCESSIBILITY_DETAILS_SETTINGS", intent.action)
        assertEquals(service.flattenToString(), intent.getStringExtra(Intent.EXTRA_COMPONENT_NAME))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
    }

    @Test
    fun vivoListDoesNotStayInHistoryWhenOpeningTheService() {
        val intent = AccessibilitySettings.listIntent(service, "ViVo")
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intent.action)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY, intent.flags)
        assertEquals(service.flattenToString(), intent.getStringExtra(":settings:fragment_args_key"))
    }

    @Test
    fun otherDevicesKeepTheNormalBackStack() {
        val intent = AccessibilitySettings.listIntent(service, "Google")
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
    }

    @Test
    fun restrictedDetailsFallsBackToThePublicListOnce() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val actions = mutableListOf<String?>()
        val context = object : ContextWrapper(null) {
            override fun getPackageName() = service.packageName
            override fun startActivity(intent: Intent) {
                actions.add(intent.action)
                if (actions.size == 1) throw SecurityException("System-only details")
            }
        }
        AccessibilitySettings.open(context)
        assertEquals(listOf("android.settings.ACCESSIBILITY_DETAILS_SETTINGS", Settings.ACTION_ACCESSIBILITY_SETTINGS), actions)
    }
}
