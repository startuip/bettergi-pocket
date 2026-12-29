package com.bettergi.pocket.feature.autoenter

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.input.WindowSnapshot
import com.bettergi.pocket.pathing.TaskGate
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.area.Region
import com.bettergi.pocket.recognition.ocr.IOcrService
import com.bettergi.pocket.recognition.ocr.OcrResult
import com.bettergi.pocket.recognition.ocr.OcrResultRegion
import com.bettergi.pocket.recognition.opencv.OpenCvRuntime
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat

class AutoEnterGameFeatureTest {
    private var settings = TriggerSettings(true, false, false, false, autoEnterGameEnabled = true)
    private var time = 0L
    private var foreground = true
    private var inGame = false
    private val clicks = mutableListOf<ClickAction>()
    private val statuses = mutableListOf<EntryStatus>()
    private val logs = mutableListOf<String>()
    private var visible = true
    private var unknown = false
    private var overlay = false
    private var change = 1L
    private var lookups = 0
    private fun snapshot() = if (!visible) null else WindowSnapshot(when {
        unknown || overlay -> GameWindow.UNKNOWN
        foreground -> GameWindow.GAME
        else -> GameWindow.OTHER
    }, change, tentative = overlay)
    private var feature = AutoEnterGameFeature(
        { lookups++; inGame }, { settings }, ::snapshot, logs::add, { time }, statuses::add,
    )

    @Test
    fun onlyCenteredEntryLabelsMatch() {
        fun label(text: String, x: Int = 900, y: Int = 810) = Region(x, y, 120, 30).also { it.text = text }
        fun find(vararg lines: Region) = AutoEnterGameFeature.findEntry(lines.toList(), 1920, 1080)
        for (text in listOf("点击进入", "点 击 进 入 游 戏", "进入游戏", "開始遊戲", "TAP TO BEGIN")) {
            assertNotNull(find(label(text)))
        }
        for (text in listOf("自动进入游戏", "同意并进入游戏", "登录", "确定", "点击进入活动", "购买")) {
            assertNull(find(label(text)))
        }
        assertNull(find(label("进入游戏", x = 200)))
        assertNull(find(label("进入游戏", y = 120)))
        assertNull(find(label("进入游戏"), label("点击进入")))
    }

    @Test
    fun needsBothSwitchesAndStopsAfterFiveMinutes() {
        assertFalse(feature.isEnabled(settings.copy(screenShareEnabled = false)))
        assertFalse(feature.isEnabled(settings.copy(autoEnterGameEnabled = false)))
        assertTrue(feature.isEnabled(settings))
        time = 300_000
        assertFalse(feature.isEnabled(settings))
        assertFalse(feature.isEnabled(settings.copy(autoSkipEnabled = true)))
        assertTrue(feature.isEnabled(settings.copy(autoEnterSession = 1)))
    }

    @Test
    fun clickUsesNativeCoordinatesAndRejectsStaleFrames() {
        tick(1)
        assertEquals(1200 to 810, clicks.single().let { it.x to it.y })
        time = 499
        assertTrue(feature.needsFrame(settings)) // 入口 OCR 冷却期间仍可识别主界面
        time = 500
        tick(1)
        assertEquals(1, clicks.size)
        time = 1_000
        tick(2)
        assertEquals(1, clicks.size)
        time = 2_000
        tick(3)
        assertEquals(2, clicks.size)
    }

    @Test
    fun stopsOnHudAndRearmsOnNewSession() {
        foreground = false
        tick(1)
        foreground = true
        inGame = true
        time += 2_000
        tick(2)
        inGame = false
        time += 2_000
        assertFalse(feature.isEnabled(settings))
        assertTrue(clicks.isEmpty())
        settings = settings.copy(autoEnterSession = 1)
        tick(1)
        assertEquals(1, clicks.size)
    }

    @Test
    fun cancelsOnWindowChangeDuringOcrAndRechecksBeforeDispatch() {
        tick(1) { foreground = false }
        assertTrue(clicks.isEmpty())
        time += 2_000
        foreground = true
        tick(2)
        val guard = requireNotNull(clicks.single().canExecute)
        assertTrue(guard())
        foreground = false
        assertFalse(guard())
        foreground = true
        try {
            TaskGate.exclusiveRunning = true
            assertFalse(guard())
        } finally {
            TaskGate.exclusiveRunning = false
        }
        settings = settings.copy(autoEnterSession = 2)
        assertFalse(guard())
    }

    @Test
    fun nextStageCanBeRecognizedInHalfASecond() {
        tick(1, "开始游戏")
        time = 500
        tick(2, "点击进入")
        assertEquals(2, clicks.size)
    }

    @Test
    fun asyncOcrRetainsCropButNeverQueuesFramesOrClicksStaleResults() {
        val pending = mutableListOf<Runnable>()
        feature = AutoEnterGameFeature({ inGame }, { settings }, ::snapshot, {}, { time }) { pending.add(it) }
        tick(1)
        time = 500
        tick(2)
        assertTrue(clicks.isEmpty())
        assertEquals(1, pending.size)
        pending.removeAt(0).run()
        assertEquals(1200 to 810, clicks.single().let { it.x to it.y })
        time += 200
        tick(3, "开始游戏")
        time += 2_001
        pending.removeAt(0).run()
        assertEquals(1, clicks.size)
        tick(4)
        settings = settings.copy(autoEnterSession = 2)
        pending.removeAt(0).run()
        assertEquals(1, clicks.size)
    }

    @Test
    fun `repeated floating windows do not produce false leave and return logs`() {
        inGame = true
        tick(1)
        overlay = true
        repeat(25) { cycle ->
            change++
            time += 2_000
            tick(2 + cycle * 2)
            time += 200
            tick(3 + cycle * 2)
            time += 1_600
            assertFalse(feature.isEnabled(settings))
        }
        assertEquals(listOf(EntryStatus.FOREGROUND, EntryStatus.PLAYING), statuses)
        assertTrue(logs.none { "已离开" in it || "已回到" in it })
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun `a reused screenshot cannot confirm a floating window and timeout needs no frame`() {
        inGame = true
        tick(1)
        overlay = true
        time = 200
        tick(2)
        time = 400
        tick(2)
        time = 600
        tick(3, fresh = false)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        time = 1_200
        feature.isEnabled(settings)
        assertEquals(EntryStatus.AWAY, statuses.last())
        time += 200
        tick(4)
        assertEquals(EntryStatus.AWAY, statuses.last())
        time += 200
        tick(5)
        assertEquals(EntryStatus.PLAYING, statuses.last())
    }

    @Test
    fun `real app switch preempts a pending overlay check`() {
        inGame = true
        tick(1)
        overlay = true
        time = 200
        tick(2)
        overlay = false
        foreground = false
        time = 400
        feature.isEnabled(settings)
        assertEquals(EntryStatus.AWAY, statuses.last())
        time = 600
        tick(3)
        assertEquals(EntryStatus.AWAY, statuses.last())
    }

    @Test
    fun `leaving to launcher updates even with no frames and returning never rearms entry OCR`() {
        inGame = true
        tick(1)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        time = 200
        foreground = false
        feature.isEnabled(settings)
        assertEquals(EntryStatus.AWAY, statuses.last())
        time = 400
        visible = false
        assertFalse(feature.isEnabled(settings))
        time = 600
        visible = true
        foreground = true
        inGame = false
        tick(2)
        assertEquals(EntryStatus.FOREGROUND, statuses.last())
        assertTrue(clicks.isEmpty())
        time = 800
        inGame = true
        tick(3)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        assertEquals(1, logs.count { "已离开" in it })
        assertEquals(1, logs.count { "已进入游戏" in it })
        assertEquals(1, logs.count { "已回到游戏" in it })
        time = 320_000
        assertFalse(feature.isEnabled(settings))
        assertEquals(3, lookups)
    }

    @Test
    fun `visibility loss invalidates stale frames and entry gestures before returning`() {
        tick(1)
        val guard = clicks.single().canExecute!!
        visible = false
        assertFalse(guard())
        time = 200
        inGame = true
        tick(2)
        assertEquals(EntryStatus.AWAY, statuses.last())
        time = 400
        visible = true
        tick(3, fresh = false)
        assertFalse(guard())
        assertFalse(logs.any { "已进入游戏" in it })
        time = 600
        tick(4)
        assertEquals(EntryStatus.PLAYING, statuses.last())
    }

    @Test
    fun `missing window metadata requires consecutive fresh HUD frames and never authorizes a click`() {
        unknown = true
        tick(1)
        assertTrue(clicks.isEmpty())
        inGame = true
        time = 200
        tick(2)
        time = 400
        tick(2)
        tick(3, fresh = false)
        assertEquals(EntryStatus.WAITING, statuses.last())
        time = 600
        tick(4)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun `prior app record does not hide fresh game footage but a new launcher event wins`() {
        foreground = false
        tick(1)
        time = 200
        inGame = true
        tick(2)
        time = 400
        tick(3)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        time = 600
        change++
        feature.isEnabled(settings)
        assertEquals(EntryStatus.AWAY, statuses.last())
        tick(4, fresh = false)
        assertEquals(EntryStatus.AWAY, statuses.last())
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun `delayed game frames after leaving do not overwrite the background state`() {
        inGame = true
        tick(1)
        foreground = false
        for (index in 2..6) {
            time += 200
            tick(index)
        }
        assertEquals(EntryStatus.AWAY, statuses.last())
        assertEquals(1, lookups)
        foreground = true
        time += 200
        tick(7)
        assertEquals(EntryStatus.PLAYING, statuses.last())
    }

    @Test
    fun `switching away during HUD matching cannot announce entry`() {
        feature = AutoEnterGameFeature({ visible = false; true }, { settings }, ::snapshot,
            logs::add, { time }, statuses::add)
        tick(1)
        assertEquals(EntryStatus.AWAY, statuses.last())
        assertFalse(logs.any { "已进入游戏" in it })
    }

    @Test
    fun `HUD detection preempts delayed entry OCR and discards its result`() {
        val pending = mutableListOf<Runnable>()
        feature = AutoEnterGameFeature({ inGame }, { settings }, ::snapshot, logs::add, { time }, statuses::add) {
            pending.add(it)
        }
        tick(1)
        inGame = true
        time = 200
        tick(2)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        pending.single().run()
        assertTrue(clicks.isEmpty())
        assertFalse(logs.any { "尝试点击" in it })
    }

    @Test
    fun `window change invalidates queued clicks even after switching back`() {
        tick(1)
        val guard = clicks.single().canExecute!!
        assertTrue(guard())
        change += 2
        assertFalse(guard())
    }

    @Test
    fun `OCR polling remains rate limited while checking HUD at shorter intervals`() {
        tick(1, "开始游戏")
        time = 200
        tick(2)
        time = 400
        tick(3)
        assertEquals(1, clicks.size)
        assertEquals(3, lookups)
        time = 600
        tick(4)
        assertEquals(2, clicks.size)
    }

    @Test
    fun `return behind repeated overlay events needs two frames from the same reader and never restarts login`() {
        inGame = true
        tick(1)
        visible = false
        time = 200
        assertFalse(feature.isEnabled(settings))
        assertEquals(EntryStatus.AWAY, statuses.last())
        visible = true
        overlay = true
        time = 6_200
        tick(2, generation = 2)
        time += 200
        change++
        tick(3, generation = 3)
        assertEquals(EntryStatus.WAITING, statuses.last())
        time += 200
        tick(4, fresh = false, generation = 3)
        assertEquals(EntryStatus.WAITING, statuses.last())
        time += 200
        change++
        tick(5, generation = 3)
        assertEquals(EntryStatus.PLAYING, statuses.last())
        assertEquals(1, logs.count { "已回到游戏" in it })
        assertTrue(clicks.isEmpty())
    }

    private fun tick(index: Int, label: String = "点击进入", fresh: Boolean = true, generation: Long = 0, duringOcr: () -> Unit = {}) {
        val ocr = object : IOcrService {
            override fun recognize(mat: Mat): OcrResult {
                assertEquals(640, mat.cols())
                assertEquals(432, mat.rows())
                duringOcr()
                return OcrResult(listOf(OcrResultRegion(IntRect(280, 204, 80, 24), label, 1f)))
            }
        }
        val frame = Mat.zeros(1080, 2400, CvType.CV_8UC3)
        CaptureContent.fromBgr(frame, 2400, 1080, index, ocr).use {
            feature.onTick(FeatureTick(2400, 1080, it, fresh, generation), settings, object : ActionEmitter {
                override fun emit(action: AutomationAction) { clicks.add(action as ClickAction) }
            })
        }
    }

    companion object {
        @BeforeClass @JvmStatic fun init() = assertTrue(OpenCvRuntime.ensureLoaded())
    }
}
