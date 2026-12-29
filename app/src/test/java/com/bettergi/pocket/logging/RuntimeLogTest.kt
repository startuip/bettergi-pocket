package com.bettergi.pocket.logging

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RuntimeLogTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "logs")
    private val direct = Executor { it.run() }
    private val log = RuntimeLog({ dir }, direct)

    private fun export(source: RuntimeLog = log): String {
        val bytes = ByteArrayOutputStream()
        source.export({ bytes }) { it.getOrThrow() }
        return bytes.toString("UTF-8")
    }

    @Test fun disabledByDefaultAndEmptyExportDoesNotCreateFiles() {
        assertFalse(log.recording)
        log.record("不可记录")
        log.hasLogs { assertFalse(it.getOrThrow()) }
        var opened = false
        log.export({ opened = true; ByteArrayOutputStream() }) { assertTrue(it.isFailure) }
        assertFalse(opened)
        assertFalse(dir.exists())
    }

    @Test fun recordingSurvivesReopenWithoutBackfillingDisabledPeriods() {
        log.record("关闭时")
        log.start("首次开启") { throw it }
        log.record("探索派遣 (387, 1128)", "WARN")
        log.stop()
        log.record("关闭后")
        val reopened = RuntimeLog({ dir }, direct)
        reopened.hasLogs { assertTrue(it.getOrThrow()) }
        reopened.start("重启") { throw it }
        val result = export(reopened)
        assertFalse(result.contains("关闭"))
        assertTrue(result.contains("[WARN] 探索派遣 (387, 1128)"))
        assertTrue(result.matches(Regex("""(?s)\[\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}] \[INFO] 首次开启.*重启\n""")))
    }

    @Test fun fileRotationUsesUtf8BytesAndExportsOldestFirst() {
        val small = RuntimeLog({ dir }, direct, fileLimit = 94)
        small.start("即将被清理的记录") { throw it }
        repeat(5) { small.record("自动进入游戏记录 $it") }
        assertEquals(3, dir.listFiles()!!.size)
        assertTrue(dir.listFiles()!!.all { it.length() in 1L..94L })
        assertEquals(listOf("2","3","4"), export(small).lineSequence()
            .filter { it.isNotBlank() }.map { it.substringAfterLast(' ') }.toList())
    }

    @Test fun queuedEventsAndExportRespectToggleBoundaries() {
        val tasks = ArrayDeque<Runnable>()
        val queued = RuntimeLog({ dir }, { tasks.add(it) })
        queued.start("打开") { throw it }
        queued.record("第一条")
        queued.stop()
        queued.record("关闭中")
        val snapshot = ByteArrayOutputStream()
        queued.export({ snapshot }) { it.getOrThrow() }
        queued.start("再次开启") { throw it }
        assertFalse(dir.exists())
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        assertTrue(snapshot.toString("UTF-8").contains("第一条"))
        assertFalse(snapshot.toString("UTF-8").contains("再次开启"))
        assertTrue(export().contains("再次开启"))
        assertFalse(export().contains("关闭中"))
    }

    @Test fun storageFailureDisablesRecordingAndAllowsRetry() {
        dir.writeText("blocked")
        val failures = mutableListOf<Exception>()
        log.start("启动失败") { failures.add(it) }
        log.record("跳过")
        assertFalse(log.recording)
        assertEquals(1, failures.size)
        assertTrue(dir.delete())
        log.start("恢复记录") { throw it }
        assertTrue(export().contains("恢复记录"))
    }

    @Test fun exportFailureKeepsOriginalsAndRecording() {
        log.start("记录") { throw it }
        log.export({ throw IOException("无法保存") }) { assertTrue(it.isFailure) }
        log.error("画面识别失败", IOException("私人内容"))
        val text = export()
        assertTrue(text.contains("[INFO] 记录"))
        assertTrue(text.contains("[ERROR] 画面识别失败 IOException"))
        assertFalse(text.contains("私人内容"))
    }

    @Test fun slowStorageCannotAccumulateUnboundedTasks() {
        val tasks = ArrayDeque<Runnable>()
        val queued = RuntimeLog({ dir }, { tasks.add(it) })
        queued.start("打开") { throw it }
        repeat(500) { queued.record("消息 $it") }
        assertEquals(256, tasks.size)
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        queued.record("恢复")
        tasks.removeFirst().run()
        assertTrue(export().contains("跳过 245 条日志"))
        assertTrue(export().contains("[INFO] 恢复"))
    }

    @Test fun concurrentProducersExportEveryAcceptedEntryOnce() {
        val writer = Executors.newSingleThreadExecutor()
        val callers = Executors.newFixedThreadPool(4)
        try {
            val async = RuntimeLog({ dir }, writer)
            val expected = (1..200).map { "事件 $it" }
            async.start("记录") { throw it }
            expected.map { message -> callers.submit { async.record(message) } }
                .forEach { it.get(10, TimeUnit.SECONDS) }
            async.stop()
            val bytes = ByteArrayOutputStream()
            val saved = java.util.concurrent.ArrayBlockingQueue<Result<Unit>>(1)
            async.export({ bytes }) { saved.add(it) }
            checkNotNull(saved.poll(10, TimeUnit.SECONDS)).getOrThrow()
            val entries = bytes.toString("UTF-8").lines().filter { "事件" in it }
                .map { it.substringAfter("[INFO] ") }
            assertEquals(expected.sorted(), entries.sorted())
        } finally {
            callers.shutdownNow()
            writer.shutdownNow()
        }
    }
}
