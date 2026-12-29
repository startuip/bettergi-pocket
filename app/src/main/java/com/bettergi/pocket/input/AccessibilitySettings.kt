package com.bettergi.pocket.input

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

internal object AccessibilitySettings {
    private const val DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    private const val ARG_KEY = ":settings:fragment_args_key"
    private const val SHOW_ARGS = ":settings:show_fragment_args"

    fun open(context: Context) {
        val component = ComponentName(context, InputAccessibilityService::class.java)
        // 部分系统只允许系统应用直达详情，此时仍走公开的无障碍设置入口。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && launch(context, detailsIntent(component))) return
        if (!launch(context, listIntent(component, Build.MANUFACTURER))) {
            Toast.makeText(context, "请在手机设置中打开无障碍服务", Toast.LENGTH_LONG).show()
        }
    }

    internal fun detailsIntent(component: ComponentName) = Intent(DETAILS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android 设置通过 getStringExtra 读取组件名，传 Parcelable 会退回列表。
        putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
    }

    internal fun listIntent(component: ComponentName, manufacturer: String) =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // vivo X300 从详情返回列表时可能断开服务。只让本次打开的列表离开返回栈。
            if (manufacturer.equals("vivo", ignoreCase = true)) addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
            val highlight = component.flattenToString()
            putExtra(ARG_KEY, highlight)
            putExtra(SHOW_ARGS, Bundle().apply { putString(ARG_KEY, highlight) })
        }

    private fun launch(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
