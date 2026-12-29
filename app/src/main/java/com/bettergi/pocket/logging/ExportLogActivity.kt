package com.bettergi.pocket.logging

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bettergi.pocket.PocketApplication
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 仅将日志写入用户在系统文件选择器中指定的本地文档。 */
class ExportLogActivity : AppCompatActivity() {
    private var exporting = false

    private val createDocument = registerForActivityResult(
        object : ActivityResultContracts.CreateDocument("text/plain") {
            override fun createIntent(context: Context, input: String): Intent =
                super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        },
    ) { uri ->
        if (uri != null) {
            exporting = true
            val app = application as PocketApplication
            app.runtimeLog.export(
                openOutput = { app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开文件") },
                done = { result ->
                    ContextCompat.getMainExecutor(app).execute {
                        val text = if (result.isSuccess) "运行日志已导出" else "导出失败，请检查保存位置和剩余空间"
                        Toast.makeText(app, text, Toast.LENGTH_LONG).show()
                        finish()
                    }
                },
            )
        } else finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("exporting", exporting)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            if (savedInstanceState.getBoolean("exporting")) finish()
            return
        }
        val time = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        try {
            createDocument.launch("BetterGI-Pocket-$time.txt")
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "找不到系统文件选择器", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
