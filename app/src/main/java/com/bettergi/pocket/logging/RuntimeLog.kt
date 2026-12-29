package com.bettergi.pocket.logging

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** 主进程共用一个串行队列。只在入队时判断开关，导出和轮转不会互相打断。 */
internal class RuntimeLog(
    directory: () -> File,
    private val worker: Executor = Executors.newSingleThreadExecutor { Thread(it, "RuntimeLog") },
    private val fileLimit: Long = 1024L * 1024,
) {
    private class Session(val onFailure: (Exception) -> Unit) {
        var failed = false // 仅写入线程访问
    }

    private val files by lazy {
        val dir = directory()
        List(3) { File(dir, "runtime-$it.log") }
    }
    private val timestamp by lazy { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT) }
    private var session: Session? = null
    private var runId = 0L
    private var filesReady = false // 仅写入线程访问
    private var pending = 0
    private var dropped = 0

    val recording: Boolean
        @Synchronized get() = session != null

    /** 每次助手服务创建时调用一次。与旧写入及导出排在同一队列，开关日志不重置。 */
    @Synchronized
    fun beginRun(onFailure: (Exception) -> Unit) {
        session = null
        runId++
        pending = 0
        dropped = 0
        worker.execute {
            filesReady = false
            try {
                prepareFiles()
            } catch (e: Exception) {
                onFailure(e)
            }
        }
    }

    // 清理失败时保持未就绪，读写都必须先重试，避免把旧内容混进新日志。
    private fun prepareFiles() {
        if (filesReady) return
        for (file in files) {
            if (file.exists() && (!file.isFile || !file.delete())) throw IOException("无法清理上次运行日志")
        }
        filesReady = true
    }

    @Synchronized
    fun start(header: String, onFailure: (Exception) -> Unit) {
        session = Session(onFailure)
        dropped = 0
        record(header)
    }

    @Synchronized
    fun stop() {
        session = null
    }

    fun error(message: String, cause: Exception) {
        if (!recording) return
        // 异常消息可能包含路径或识别原文，只保留类型和位置。
        record("$message ${cause.javaClass.simpleName} @ ${cause.stackTrace.firstOrNull()}", "ERROR")
    }

    @Synchronized
    fun record(message: String, level: String = "INFO") {
        val active = session ?: return
        // 导出目标可能很慢。限制排队的消息数量，避免占用识别线程或无限积压。
        if (pending >= 256) {
            dropped++
            return
        }
        val missed = dropped
        dropped = 0
        val time = System.currentTimeMillis()
        val run = runId
        val text = if (message.length > 8192) message.take(8192) + "…" else message
        pending++
        worker.execute {
            try {
                if (!active.failed) {
                    prepareFiles()
                    val prefix = "[${timestamp.format(Date(time))}]"
                    if (missed > 0) append("$prefix [WARN] 写入繁忙，跳过 $missed 条日志")
                    append("$prefix [$level] $text")
                }
            } catch (e: Exception) {
                active.failed = true
                val notify = synchronized(this) {
                    val current = session === active
                    if (current) session = null
                    current
                }
                if (notify) active.onFailure(e)
            } finally {
                synchronized(this) { if (run == runId) pending-- }
            }
        }
    }

    private fun append(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val current = files.first()
        val dir = checkNotNull(current.parentFile)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建日志目录")
        if (current.length() + bytes.size > fileLimit) {
            val oldest = files.last()
            if (oldest.exists() && !oldest.delete()) throw IOException("无法清理旧日志")
            for (index in files.lastIndex downTo 1) {
                val previous = files[index - 1]
                if (previous.exists() && !previous.renameTo(files[index])) throw IOException("无法轮换日志")
            }
        }
        current.appendBytes(bytes)
    }

    private fun availableFiles(): List<File> {
        prepareFiles()
        return files.asReversed().filter { it.length() > 0L }
    }

    fun hasLogs(done: (Result<Boolean>) -> Unit) {
        worker.execute { done(runCatching { availableFiles().isNotEmpty() }) }
    }

    fun export(openOutput: () -> OutputStream, done: (Result<Unit>) -> Unit) {
        worker.execute {
            done(runCatching {
                val available = availableFiles()
                if (available.isEmpty()) throw IOException("没有本地日志")
                openOutput().buffered().use { output ->
                    available.forEach { file -> file.inputStream().use { it.copyTo(output) } }
                }
            })
        }
    }
}
