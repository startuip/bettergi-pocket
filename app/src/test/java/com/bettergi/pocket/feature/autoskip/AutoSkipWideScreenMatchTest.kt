package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.AutomationAction
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.CaptureScale
import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.RecognitionObjectJsonLoadContext
import com.bettergi.pocket.recognition.RecognitionObjectJsonLoader
import com.bettergi.pocket.recognition.area.ReferenceSearch
import com.bettergi.pocket.recognition.ocr.IOcrService
import com.bettergi.pocket.recognition.ocr.OcrResult
import com.bettergi.pocket.recognition.ocr.OcrResultRegion
import com.bettergi.pocket.recognition.opencv.OpenCvRuntime
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import kotlin.math.roundToInt

class AutoSkipWideScreenMatchTest {
    @Test
    fun `talk history expandPercent covers the 2400x1080 hit`() {
        val scale = CaptureScale.fromCaptureSize(NATIVE_WIDTH, NATIVE_HEIGHT)
        val talk = loadObject("TalkHistory", scale.recognitionWidth, scale.recognitionHeight)
        val search = requireSearch(talk, scale)
        assertTrue(
            "TalkHistory ROI ${search.effectiveRoi} should contain $TALK_HIT",
            search.effectiveRoi.contains(TALK_HIT),
        )
    }

    @Test
    fun `chat icon left expandPercent covers the 2400x1080 hits`() {
        val scale = CaptureScale.fromCaptureSize(NATIVE_WIDTH, NATIVE_HEIGHT)
        val chat = loadObject("ChatIcon", scale.recognitionWidth, scale.recognitionHeight)
        val search = requireSearch(chat, scale)
        CHAT_HITS.forEach { hit ->
            assertTrue(
                "ChatIcon ROI ${search.effectiveRoi} should contain $hit",
                search.effectiveRoi.contains(hit),
            )
        }
    }

    @Test
    fun `wide screenshot matches talk history through CaptureContent`() {
        CaptureContent.fromBgr(loadShotBgr(), NATIVE_WIDTH, NATIVE_HEIGHT).use { content ->
            val talk = loadObject(
                "TalkHistory",
                content.captureRectArea.width,
                content.captureRectArea.height,
            )
            val hit = content.find(talk)
            assertTrue("TalkHistory should exist, score=${hit.matchScore}", hit.isExist())
            assertTrue(
                "TalkHistory score ${hit.matchScore} should pass threshold ${talk.threshold}",
                (hit.matchScore ?: 0.0) >= talk.threshold,
            )
            assertTrue(
                "TalkHistory $hit should sit on the list icon $TALK_HIT",
                TALK_HIT.contains(IntRect(hit.x, hit.y, 1, 1)) ||
                    overlapEnough(IntRect(hit.x, hit.y, hit.width, hit.height), TALK_HIT),
            )
        }
    }

    @Test
    fun `wide screenshot matches three chat icons through CaptureContent`() {
        CaptureContent.fromBgr(loadShotBgr(), NATIVE_WIDTH, NATIVE_HEIGHT).use { content ->
            val chat = loadObject(
                "ChatIcon",
                content.captureRectArea.width,
                content.captureRectArea.height,
            ).apply { maxMatchCount = 8 }
            val hits = content.findMulti(chat)
            assertEquals("should find three dialogue options", 3, hits.size)
            hits.forEach { hit ->
                assertTrue(
                    "ChatIcon score ${hit.matchScore} should pass ${chat.threshold}",
                    (hit.matchScore ?: 0.0) >= chat.threshold,
                )
            }
            val top = AutoSkipFeature.selectTopChatIcon(hits)!!
            assertEquals(CHAT_HITS.minOf { it.y }, top.y)
        }
    }

    @Test
    fun `reward wins over greeting and quick skip once per conversation at both scales`() {
        for (scale in listOf(1, 2)) {
            val run = DialogueRun()
            run.menu(scale = scale).use { content ->
                // 同一帧确实也会命中旧逻辑要点的气泡。
                val area = content.captureRectArea
                val chat = loadObject("ChatIcon", area.width, area.height)
                assertTrue(area.exists(chat))
                run.tick(content)
                run.tick(content, 600)
                assertEquals(1, run.clicks.size)
                val click = run.clicks.single()
                assertEquals(801.0 * scale, click.x.toDouble(), 3.0)
                assertEquals(87.0 * scale, click.y.toDouble(), 3.0)
                assertEquals(0, run.ocrCalls)
                run.tick(content, 2500)
                assertEquals(2, run.clicks.size)
            }
        }
    }

    @Test
    fun `disabled expedition with a missing daily reward never falls through to the greeting`() {
        val run = DialogueRun()
        run.settings = run.settings.copy(expeditionEnabled = false)
        run.menu(daily = false).use { content ->
            run.tick(content)
            run.tick(content, 1000)
            assertTrue(run.clicks.isEmpty())
            assertTrue(run.ocrCalls > 0)
        }
        run.menu().use { run.tick(it, 1000) }
        assertEquals(87, run.clicks.single().y)
    }

    @Test
    fun `fallback reads the reward even when icons are obscured and maps coordinates to native pixels`() {
        val run = DialogueRun()
        run.labels = listOf(87 to "領取「每日 委託」獎勵", 137 to "领取「冒险等阶」奖励", 341 to "你好，凯瑟琳。")
        run.menu(daily = false, expedition = false, scale = 2).use { run.tick(it) }
        assertEquals(1, run.ocrCalls)
        val click = run.clicks.single()
        assertEquals(1820.0, click.x.toDouble(), 3.0)
        assertEquals(174.0, click.y.toDouble(), 3.0)
    }

    @Test
    fun `rank reward and greeting or two possible daily rewards must not trigger a click`() {
        for (labels in listOf(
            listOf(137 to "领取「冒险等阶」奖励", 341 to "你好，凯瑟琳。"),
            listOf(87 to "领取每日委托奖励", 137 to "每日委托奖励"),
        )) {
            val run = DialogueRun()
            run.labels = labels
            run.menu(daily = false, expedition = false).use { run.tick(it) }
            assertTrue(run.clicks.isEmpty())
        }
    }

    @Test
    fun `expedition anchors OCR even if the greeting is obscured`() {
        val run = DialogueRun()
        run.labels = listOf(87 to "领取「每日委托」奖励", 137 to "领取「冒险等阶」奖励")
        run.menu(daily = false, greeting = false).use { run.tick(it) }
        assertEquals(87, run.clicks.single().y)
    }

    @Test
    fun `quick skip still advances lines without choices`() {
        val run = DialogueRun()
        run.menu(daily = false, expedition = false, greeting = false).use { run.tick(it) }
        assertTrue(run.quickSkipRequested)
        assertEquals(0, run.ocrCalls)
        assertEquals(640 to 570, run.clicks.single().let { it.x to it.y })
    }

    @Test
    fun `quick polling only follows fresh dialogue with permission and stops when disabled`() {
        val run = DialogueRun()
        fun line(fresh: Boolean = true) {
            run.menu(daily = false, expedition = false, greeting = false).use { run.tick(it, fresh = fresh) }
        }
        run.foreground = false
        line()
        assertFalse(run.quickSkipRequested)
        assertTrue(run.clicks.isEmpty())
        run.foreground = true
        line()
        assertTrue(run.quickSkipRequested)
        line(fresh = false)
        assertFalse(run.quickSkipRequested)
        run.settings = run.settings.copy(quickSkipDialogueEnabled = false)
        val taps = run.clicks.size
        line()
        assertFalse(run.quickSkipRequested)
        assertEquals(taps, run.clicks.size)
    }

    @Test
    fun `discard stale OCR clicks`() {
        val run = DialogueRun()
        run.ocrDelay = 1200L
        run.labels = listOf(87 to "领取「每日委托」奖励")
        run.menu(daily = false).use { run.tick(it) }
        assertTrue(run.clicks.isEmpty())
    }

    @Test
    fun `ordinary story still clicks the top bubble without running OCR`() {
        val run = DialogueRun()
        CaptureContent.fromBgr(loadShotBgr(), NATIVE_WIDTH, NATIVE_HEIGHT, ocrService = run).use { run.tick(it) }
        assertFalse(run.quickSkipRequested)
        assertEquals(0, run.ocrCalls)
        val click = run.clicks.single()
        assertEquals(1512.0, click.x.toDouble(), 3.0)
        assertEquals(530.0, click.y.toDouble(), 3.0)
    }

    @Test
    fun `daily confirmation and popup lead to fresh expedition then collect redispatch and exit`() {
        val run = DialogueRun()
        run.menu().use { run.tick(it) }
        run.page(Triple(640, 250, "是否领取每日委托奖励"), Triple(790, 420, "确认"))
        run.page(Triple(640, 250, "是否领取每日委托奖励"), Triple(790, 420, "确认"))
        run.page(Triple(640, 105, "获得奖励"), Triple(640, 500, "点击空白处关闭"))
        run.menu().use { run.tick(it, 1200) }
        run.page(Triple(150, 530, "全部领取"))
        run.page(Triple(150, 530, "全部领取"))
        run.page(Triple(490, 470, "确定"), Triple(800, 470, "再次派遣"))
        run.expeditionPage()
        run.page(Triple(800, 470, "再次派遣"))
        run.assertTaps(listOf(801 to 87, 790 to 420, 640 to 500, 801 to 188,
            150 to 530, 800 to 470, 1179 to 33))
    }

    private fun afterRedispatch(): DialogueRun = DialogueRun().apply {
        menu(dailyColor = GRAY).use { tick(it) }
        page(Triple(150, 530, "全部领取"))
        page(Triple(800, 470, "再次派遣"))
        assertTaps(listOf(801 to 188, 150 to 530, 800 to 470))
    }

    @Test
    fun `returning to a wide phone dispatch page closes the real X and never recalls`() {
        for ((w, h) in listOf(1280 to 590, 2640 to 1216, 2400 to 1080)) {
            val run = afterRedispatch()
            run.expeditionPage(w, h)
            val close = run.clicks.last()
            assertEquals(4, run.clicks.size)
            assertEquals(w * 1179 / 1280.0, close.x.toDouble(), 3.0)
            assertEquals(h * 33 / 590.0, close.y.toDouble(), 3.0)
            assertTrue(run.logs.last().contains("退出探索派遣"))
        }
    }

    @Test
    fun `delayed return and missing header icon use expedition text with a newly located X`() {
        val run = afterRedispatch()
        run.expeditionPage(elapsed = 3000, close = false)
        run.expeditionPage(elapsed = 1600, header = false, text = true, x = 1160)
        run.assertTaps(listOf(801 to 188, 150 to 530, 800 to 470, 1160 to 33))
    }

    @Test
    fun `folded overlay and empty OCR can close an active expedition at the actual cross`() {
        for ((w, h) in listOf(1280 to 590, 1920 to 885, 2400 to 1080, 2640 to 1216)) {
            val run = afterRedispatch()
            val before = run.ocrCalls
            run.window = GameWindow.UNKNOWN
            run.expeditionPage(w, h, header = false, recall = true)
            assertEquals("active page at ${w}x$h", 4, run.points.size)
            assertEquals(1179 * w / 1280.0, run.points.last().first.toDouble(), 3.0)
            assertEquals(33 * h / 590.0, run.points.last().second.toDouble(), 3.0)
            assertEquals(before, run.ocrCalls)
        }
    }

    @Test
    fun `round cross without arrow tips can move with the expedition panel`() {
        for (shift in listOf(-32, 0, 36)) {
            val run = afterRedispatch()
            run.expeditionPage(header = false, recall = true, symbol = "x", shift = shift)
            run.assertTaps(listOf(801 to 188, 150 to 530, 800 to 470, 1179 + shift to 33))
        }
    }

    @Test
    fun `active card never authorizes tapping an absent dimmed or unrelated cross`() {
        for (missing in listOf("close", "plus", "bar", "recall", "dimmed", "misaligned")) {
            val run = afterRedispatch()
            run.expeditionPage(header = false, recall = missing != "recall", bar = missing != "bar",
                close = missing != "close", dimmed = missing == "dimmed",
                symbol = if (missing == "plus") "+" else "x", x = if (missing == "misaligned") 1090 else 1179)
            assertEquals(missing, 3, run.points.size)
        }
    }

    @Test
    fun `close diagnostics distinguish missing page and missing X without repeating`() {
        val run = afterRedispatch()
        repeat(2) { run.expeditionPage(close = false) }
        repeat(2) { run.expeditionPage(header = false) }
        assertEquals(1, run.logs.count { "未识别右上角关闭按钮" in it })
        assertEquals(1, run.logs.count { "未确认派遣页特征" in it })
        run.expeditionPage(header = false, recall = true)
        assertEquals(4, run.points.size)
    }

    @Test
    fun `only a persistent matching expedition page permits one close retry`() {
        val run = afterRedispatch()
        run.expeditionPage()
        run.expeditionPage(elapsed = 400)
        run.expeditionPage(elapsed = 900, fresh = false)
        assertEquals(4, run.clicks.size)
        run.expeditionPage(elapsed = 300)
        assertEquals(5, run.clicks.size)
        repeat(4) { run.expeditionPage() }
        assertEquals(5, run.clicks.size)
        assertEquals(run.points[3], run.points[4])
        assertTrue(run.logs.any { "重试退出探索派遣" in it })
    }

    @Test
    fun `a generic map close or a manually opened expedition page is never tapped`() {
        val run = afterRedispatch()
        run.page(icon = "map_close.png")
        run.expeditionPage(header = false)
        run.expeditionPage(close = false, text = true)
        assertEquals(3, run.clicks.size)
        val manual = DialogueRun()
        manual.expeditionPage()
        assertTrue(manual.clicks.isEmpty())
    }

    @Test
    fun `world or changed capture ends pending close and later pages stay manual`() {
        for (changed in listOf(true, false)) {
            val run = afterRedispatch()
            run.mainUi = !changed
            val generation = if (changed) 1L else 0L
            run.expeditionPage(generation = generation)
            run.mainUi = false
            run.expeditionPage(generation = generation)
            assertEquals(3, run.clicks.size)
        }
    }

    @Test
    fun `both status and recall can identify the page but only the upper right X can be tapped`() {
        val run = afterRedispatch()
        run.expeditionPage(header = false, statusOnly = true, close = false)
        assertEquals(3, run.points.size)
        run.expeditionPage(header = false, statusOnly = true)
        run.assertTaps(listOf(801 to 188, 150 to 530, 800 to 470, 1179 to 33))
    }

    @Test
    fun `loss of the foreground or accessibility cancels the close even after returning`() {
        for (state in listOf(GameWindow.OTHER, GameWindow.DISCONNECTED)) {
            val run = afterRedispatch()
            run.window = state
            run.expeditionPage()
            run.window = GameWindow.GAME
            run.expeditionPage()
            assertEquals(3, run.points.size)
        }
    }

    @Test
    fun `dimmed controls under a popup must brighten before close`() {
        val run = afterRedispatch()
        run.expeditionPage(dimmed = true)
        assertEquals(3, run.points.size)
        run.expeditionPage()
        run.assertTaps(listOf(801 to 188, 150 to 530, 800 to 470, 1179 to 33))
    }

    @Test
    fun `missing close times out visibly and late frames cannot trigger a tap`() {
        val run = afterRedispatch()
        repeat(10) { run.expeditionPage(close = false) }
        run.expeditionPage()
        assertEquals(3, run.clicks.size)
        assertEquals(1, run.logs.count { "手动关闭" in it })
    }

    @Test
    fun `template buttons also work after daily dialogue exits to the world`() {
        val run = DialogueRun()
        run.menu().use { run.tick(it) }
        run.page(icon = "primogem.png")
        run.mainUi = true
        run.page(Triple(840, 360, "凯瑟琳"))
        run.page(Triple(840, 360, "凯瑟琳"))
        run.mainUi = false
        run.menu().use { run.tick(it, 1200) }
        run.page(icon = "collect.png")
        run.page(icon = "re.png")
        run.assertTaps(listOf(801 to 87, 640 to 491, 840 to 360, 801 to 188,
            120 to 520, 750 to 460))
    }

    @Test
    fun `dispatch only with redispatch disabled clicks OK and never dispatches`() {
        val run = DialogueRun()
        run.settings = run.settings.copy(dailyRewardEnabled = false, redispatchEnabled = false)
        run.menu().use { run.tick(it) }
        run.page(Triple(160, 510, "一鍵領取"))
        run.page(Triple(450, 470, "確定"), Triple(790, 470, "再次派遣"))
        assertEquals(listOf(801 to 188, 160 to 510, 450 to 470), run.points)
        run.expeditionPage()
        run.assertTaps(listOf(801 to 188, 160 to 510, 450 to 470, 1179 to 33))
    }

    @Test
    fun `available expedition is selected by OCR without choosing rank or greeting`() {
        val run = DialogueRun()
        run.labels = listOf(137 to "领取「冒险等阶」奖励", 188 to "探索派遣", 341 to "你好，凯瑟琳。")
        run.menu(daily = false, expedition = false).use { run.tick(it) }
        assertEquals(listOf(860 to 188), run.points)
    }

    @Test
    fun `unrelated and spending confirmations are never accepted`() {
        val run = DialogueRun()
        run.page(Triple(160, 510, "全部领取"))
        run.menu().use { run.tick(it) }
        run.page(Triple(640, 245, "是否继续"), Triple(780, 390, "确定"))
        run.page(Triple(640, 245, "每日委托，消耗原粹树脂"), Triple(780, 390, "确定"))
        run.assertTaps(listOf(801 to 87))
    }

    @Test
    fun `expired or cancelled expedition will not click and invalidates a pending gesture`() {
        for (timeout in listOf(false, true)) {
            val run = DialogueRun()
            run.menu(daily = false).use { run.tick(it) }
            val valid = run.clicks.single().canExecute!!
            assertTrue(valid())
            if (timeout) {
                repeat(11) { run.page() }
            } else {
                run.settings = run.settings.copy(dialogueSession = 1, expeditionEnabled = false)
            }
            assertTrue(!valid())
            run.page(Triple(140, 525, "全部领取"))
            assertEquals(listOf(801 to 188), run.points)
        }
    }

    @Test
    fun `a stale result or switching away from the game cannot dispatch a click`() {
        val run = DialogueRun()
        run.menu(daily = false).use { run.tick(it) }
        run.ocrDelay = 1200
        run.page(Triple(140, 525, "全部领取"))
        run.ocrDelay = 0
        run.foreground = false
        run.page(Triple(140, 525, "全部领取"))
        assertEquals(listOf(801 to 188), run.points)
    }

    @Test
    fun `a dimmed world behind daily rewards does not reopen dialogue prematurely`() {
        val run = DialogueRun()
        run.menu().use { run.tick(it) }
        run.mainUi = true
        run.page(Triple(640, 105, "獲得獎勵"), Triple(640, 445, "確定"))
        run.page(Triple(840, 355, "凯瑟琳"), Triple(835, 420, "凯瑟琳"))
        run.assertTaps(listOf(801 to 87, 640 to 445))
    }

    @Test
    fun `turning both reward options off leaves the guild menu alone`() {
        val run = DialogueRun()
        run.settings = run.settings.copy(dailyRewardEnabled = false, expeditionEnabled = false)
        run.menu().use {
            run.tick(it)
            run.tick(it, 1200L)
        }
        assertTrue(run.clicks.isEmpty())
    }

    @Test
    fun `a cost prompt cannot trigger redispatch and an unknown button stays untouched`() {
        val run = DialogueRun()
        run.menu(daily = false).use { run.tick(it) }
        run.page(Triple(150, 520, "全部领取"))
        run.page(Triple(640, 225, "是否消耗"), Triple(770, 480, "再次派遣"))
        run.page(Triple(750, 480, "确定"))
        run.assertTaps(listOf(801 to 188, 150 to 520))
    }

    @Test
    fun `gray daily and gold expedition selects only expedition at both scales without OCR`() {
        for (scale in listOf(1, 2)) {
            val run = DialogueRun()
            run.menu(scale = scale, dailyColor = GRAY, expeditionColor = Color(233, 192, 71)).use {
                run.tick(it)
            }
            run.assertTaps(listOf(801 * scale to 188 * scale))
            assertEquals(0, run.ocrCalls)
            assertTrue(run.logs.single().contains("每日委托灰字，探索派遣金字"))
            run.page(Triple(150, 530, "全部领取"))
            run.page(Triple(800, 470, "再次派遣"))
            assertEquals(3, run.clicks.size)
        }
    }

    @Test
    fun `neither inactive row nor an unrelated golden rank reward selects the greeting`() {
        val run = DialogueRun()
        run.menu(dailyColor = GRAY, expeditionColor = Color.WHITE, rankColor = GOLD).use {
            run.tick(it)
            run.tick(it, 750)
        }
        assertTrue(run.clicks.isEmpty())
        assertTrue(run.logs.single().contains("每日委托灰字，探索派遣白字"))
        run.menu(dailyColor = GRAY).use { run.tick(it, 750) }
        run.assertTaps(listOf(801 to 188))
    }

    @Test
    fun `golden daily with white expedition does not open another conversation`() {
        val run = DialogueRun()
        run.menu(expeditionColor = Color.WHITE).use { run.tick(it) }
        run.page(Triple(640, 105, "获得奖励"), Triple(640, 500, "点击空白处关闭"))
        run.mainUi = true
        run.page(Triple(840, 360, "凯瑟琳"))
        run.assertTaps(listOf(801 to 87, 640 to 500))
    }

    @Test
    fun `OCR fallback still checks the color of each identified row`() {
        val run = DialogueRun()
        run.labels = listOf(87 to "领取每日委托奖励", 137 to "领取冒险等阶奖励", 188 to "探索派遣")
        run.menu(daily = false, expedition = false, dailyColor = GRAY, expeditionColor = Color.WHITE,
            rankColor = GOLD).use { run.tick(it) }
        assertTrue(run.clicks.isEmpty())
        run.menu(daily = false, expedition = false, dailyColor = GRAY).use { run.tick(it, 650) }
        run.assertTaps(listOf(860 to 188))
    }

    @Test
    fun `unknown color and solid amber background cannot substitute for text`() {
        val run = DialogueRun()
        run.menu(dailyColor = null, expeditionColor = null).use {
            Imgproc.rectangle(it.captureRectArea.srcMat, Point(822.0, 179.0), Point(890.0, 191.0),
                Scalar(45.0, 203.0, 250.0), -1)
            run.tick(it)
        }
        assertTrue(run.clicks.isEmpty())
    }

    @Test
    fun `menu colors tolerate JPEG chroma loss on the gold expedition row`() {
        val run = DialogueRun()
        val jpeg = MatOfByte()
        val params = MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 75)
        try {
            run.menu(dailyColor = GRAY).use {
                assertTrue(Imgcodecs.imencode(".jpg", it.captureRectArea.srcMat, jpeg, params))
            }
            val decoded = Imgcodecs.imdecode(jpeg, Imgcodecs.IMREAD_COLOR)
            CaptureContent.fromBgr(decoded, 1280, 590, ocrService = run).use { run.tick(it) }
            run.assertTaps(listOf(801 to 188))
        } finally {
            params.release()
            jpeg.release()
        }
    }

    @Test
    fun `closed expedition switch does not redirect a gold row to a gray daily`() {
        val run = DialogueRun()
        run.settings = run.settings.copy(expeditionEnabled = false)
        run.menu(dailyColor = GRAY).use { run.tick(it) }
        assertTrue(run.clicks.isEmpty())
        assertTrue(run.logs.single().contains("派遣领奖开关已关闭"))
    }

    @Test
    fun `expedition is rechecked when daily popup closes`() {
        val run = DialogueRun()
        run.menu().use { run.tick(it) }
        run.page(Triple(640, 105, "获得奖励"), Triple(640, 500, "点击空白处关闭"))
        run.menu(dailyColor = GRAY, expeditionColor = Color.WHITE).use { run.tick(it, 1200) }
        run.assertTaps(listOf(801 to 87, 640 to 500))
    }

    @Test
    fun `foreground guard failure is distinct from unavailable rewards and recovers`() {
        val run = DialogueRun()
        run.foreground = false
        run.menu(dailyColor = GRAY).use {
            run.tick(it)
            assertTrue(run.clicks.isEmpty())
            assertTrue(run.logs.single().contains("原神在前台"))
            run.foreground = true
            run.tick(it, 600)
        }
        run.assertTaps(listOf(801 to 188))
    }

    @Test
    fun `daily reward can continue through a floating overlay with a confirmed pair of menu frames`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.menu(expeditionColor = Color.WHITE).use {
            run.tick(it)
            run.tick(it, 500)
            assertTrue(run.clicks.isEmpty())
        }
        run.menu(expeditionColor = Color.WHITE).use { run.tick(it, 500) }
        run.page(Triple(640, 105, "获得奖励"), Triple(640, 445, "确定"))
        run.assertTaps(listOf(801 to 87, 640 to 445))
    }

    @Test
    fun `quick skip requires fresh dialogue behind overlay and cancels on switching apps`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        fun dialogue() = run.menu(daily = false, expedition = false, greeting = false)
        dialogue().use {
            run.tick(it)
            assertFalse(run.quickSkipRequested)
            run.tick(it, 120)
        }
        assertTrue(run.clicks.isEmpty())
        dialogue().use { run.tick(it, 120) }
        assertTrue(run.quickSkipRequested)
        val queued = run.clicks.single().canExecute!!
        assertTrue(queued())
        run.window = GameWindow.OTHER
        assertTrue(!queued())
        dialogue().use { run.tick(it, 120) }
        assertFalse(run.quickSkipRequested)
        assertEquals(1, run.clicks.size)
    }

    @Test
    fun `only consecutive dialogue diamonds use the shorter prompt interval`() {
        val run = DialogueRun()
        run.welcome()
        run.welcome(elapsed = 1_049)
        assertEquals(1, run.clicks.size)
        run.welcome(elapsed = 1)
        assertEquals(2, run.clicks.size)
        run.narrate(elapsed = 1_199)
        assertEquals(2, run.clicks.size)
        run.narrate(elapsed = 1)
        assertFalse(run.quickSkipRequested)
        run.narrate(elapsed = 1_199)
        assertEquals(3, run.clicks.size)
        run.narrate(elapsed = 1)
        run.assertTaps(listOf(640 to 555, 640 to 555, 640 to 549, 640 to 549))
    }

    @Test
    fun `resuming inside scaled dialogue verifies consecutive fresh frames on the new surface`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        fun line(generation: Long) {
            run.menu(daily = false, expedition = false, greeting = false, iconScale = 1.12).use {
                run.tick(it, generation = generation)
            }
        }
        line(1)
        line(3)
        assertTrue(run.clicks.isEmpty())
        line(3)
        run.assertTaps(listOf(640 to 570))
        assertEquals(1, run.logs.count { "点击继续" in it })
        assertEquals(0, run.ocrCalls)
    }

    @Test
    fun `welcome line without a readable history glyph can advance in native coordinates after rotation`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.welcome(2640, 1216, generation = 1)
        run.welcome(2640, 1216, generation = 3)
        assertTrue(run.clicks.isEmpty())
        run.welcome(2640, 1216, generation = 3)
        run.assertTaps(listOf(1320 to 1144))
        assertTrue(run.logs.single().contains("对话菱形"))
        assertEquals(0, run.ocrCalls)
        run.window = GameWindow.OTHER
        assertTrue(!run.clicks.single().canExecute!!.invoke())
    }

    @Test
    fun `continue marker requires complete dialogue and quick skip and never bypasses foreground checks`() {
        for (missing in listOf("controls", "speaker", "subtitle", "diamond")) {
            val run = DialogueRun()
            run.welcome(missing = missing)
            assertTrue(missing, run.clicks.isEmpty())
        }
        for (state in listOf(GameWindow.DISCONNECTED, GameWindow.OTHER)) {
            val run = DialogueRun()
            run.window = state
            repeat(2) { run.welcome() }
            assertTrue(run.clicks.isEmpty())
        }
        val run = DialogueRun()
        run.settings = run.settings.copy(quickSkipDialogueEnabled = false)
        run.welcome()
        assertTrue(run.clicks.isEmpty())
    }

    @Test
    fun `narration and dialogue prompts cannot verify each other under an overlay`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.narrate()
        run.welcome()
        assertTrue(run.clicks.isEmpty())
        run.welcome()
        run.assertTaps(listOf(640 to 555))
    }

    @Test
    fun `unknown package needs two distinct matching menu frames`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.menu(dailyColor = GRAY).use {
            run.tick(it)
            run.tick(it, 450)
            assertTrue(run.clicks.isEmpty())
        }
        run.menu(dailyColor = GRAY).use { run.tick(it, 450) }
        run.page(Triple(150, 530, "全部领取"))
        run.page(Triple(800, 470, "再次派遣"))
        run.assertTaps(listOf(801 to 188, 150 to 530, 800 to 470))
    }

    @Test
    fun `a known other app and a disconnected service always block even a matching menu`() {
        for (state in listOf(GameWindow.OTHER, GameWindow.DISCONNECTED)) {
            val run = DialogueRun()
            run.window = state
            repeat(3) { run.menu(dailyColor = GRAY).use { run.tick(it, 500) } }
            assertTrue(run.clicks.isEmpty())
            assertEquals(1, run.logs.size)
            run.window = GameWindow.GAME
            run.menu(dailyColor = GRAY).use { run.tick(it, 500) }
            run.assertTaps(listOf(801 to 188))
        }
    }

    @Test
    fun `unknown window does not reuse a changed target or a partial menu`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.menu(dailyColor = GRAY).use { run.tick(it) }
        run.menu().use { run.tick(it, 450) }
        repeat(3) { run.menu(expedition = false).use { run.tick(it, 450) } }
        assertTrue(run.clicks.isEmpty())
    }

    @Test
    fun `rejected click retries using new color evidence instead of waiting on wrong page`() {
        val run = DialogueRun()
        run.dispatch = false
        run.menu(dailyColor = GRAY).use { run.tick(it) }
        assertTrue(run.logs.none { "打开探索派遣" in it })
        run.dispatch = true
        run.menu(expeditionColor = Color.WHITE).use { run.tick(it, 500) }
        run.assertTaps(listOf(801 to 188, 801 to 87))
        assertTrue(run.logs.any { "手势未提交" in it })
    }

    @Test
    fun `delayed gesture cannot click after leaving the game and cannot advance prematurely`() {
        val run = DialogueRun()
        run.dispatch = null
        run.menu(dailyColor = GRAY).use { run.tick(it) }
        val request = run.clicks.single()
        run.window = GameWindow.OTHER
        assertTrue(!request.canExecute!!.invoke())
        run.menu().use { run.tick(it, 500) }
        assertEquals(1, run.clicks.size)
        request.onDispatched!!.invoke(false)
        run.window = GameWindow.GAME
        run.dispatch = true
        run.menu(dailyColor = GRAY).use { run.tick(it, 550) }
        run.page(Triple(150, 530, "全部领取"))
        run.assertTaps(listOf(801 to 188, 801 to 188, 150 to 530))
    }

    @Test
    fun `menu fade in does not click the greeting even when OCR misses the first frame`() {
        val run = DialogueRun()
        run.menu(daily = false, expedition = false).use { run.tick(it) }
        assertTrue(run.clicks.isEmpty())
        run.menu(dailyColor = GRAY).use { run.tick(it, 300) }
        run.assertTaps(listOf(801 to 188))
    }

    @Test
    fun `split expedition label is joined on one line without borrowing adjacent rank words`() {
        val run = DialogueRun()
        run.labels = listOf(188 to "探索派遣")
        run.menuWords = listOf(
            OcrResultRegion(IntRect(78, 80, 176, 20), "领取冒险等阶奖励", 1f),
            OcrResultRegion(IntRect(119, 130, 39, 20), "派遣", 1f),
            OcrResultRegion(IntRect(78, 131, 40, 20), "探索", 1f),
        )
        run.menu(daily = false, expedition = false, rankColor = GOLD).use { run.tick(it) }
        run.assertTaps(listOf(860 to 188))
    }

    @Test
    fun `retry neighbor scales for history and menu icons`() {
        for (factor in listOf(0.88, 1.12)) {
            val run = DialogueRun()
            run.menu(dailyColor = GRAY, iconScale = factor).use { run.tick(it) }
            run.assertTaps(listOf(801 to 188))
        }
    }

    @Test
    fun `gold text remains visible through a pale translucent menu background`() {
        val run = DialogueRun()
        run.menu(dailyColor = GRAY, background = Color(120, 124, 128)).use { run.tick(it) }
        run.assertTaps(listOf(801 to 188))
    }

    @Test
    fun `narration continues across dim and bright pages without history quick skip or OCR`() {
        val run = DialogueRun()
        run.settings = run.settings.copy(quickSkipDialogueEnabled = false)
        run.narrate(hint = 12)
        run.narrate(elapsed = 1_100)
        run.assertTaps(listOf(640 to 549))
        run.narrate(elapsed = 100)
        run.assertTaps(listOf(640 to 549, 640 to 549))
        assertEquals(2, run.logs.count { "黑屏旁白" in it })
        assertEquals(0, run.ocrCalls)
    }

    @Test
    fun `narration waits for distinct consecutive frames if foreground is unknown`() {
        val run = DialogueRun()
        run.window = GameWindow.UNKNOWN
        run.narrate(frame = 1)
        run.narrate(frame = 1)
        run.narrate(frame = 2, marker = false)
        run.narrate(frame = 3)
        assertTrue(run.clicks.isEmpty())
        run.narrate(frame = 4, hint = 0)
        run.assertTaps(listOf(640 to 549))
    }

    @Test
    fun `cached frames never repeat a narration tap or confirm an expired observation`() {
        val run = DialogueRun()
        run.narrate(frame = 1)
        run.narrate(frame = 1, elapsed = 1_250)
        run.window = GameWindow.UNKNOWN
        run.narrate(frame = 2)
        run.narrate(frame = 3, elapsed = 1_000)
        assertEquals(1, run.clicks.size)
        run.narrate(frame = 4)
        assertEquals(2, run.clicks.size)
    }

    @Test
    fun `narration cannot click a different app or survive a disabled session`() {
        val run = DialogueRun()
        run.window = GameWindow.DISCONNECTED
        run.narrate()
        run.window = GameWindow.OTHER
        run.narrate()
        run.window = GameWindow.GAME
        run.settings = run.settings.copy(autoSkipEnabled = false)
        run.narrate()
        assertTrue(run.clicks.isEmpty())
        run.settings = run.settings.copy(autoSkipEnabled = true)
        run.narrate()
        val queued = run.clicks.single().canExecute!!
        assertTrue(queued())
        run.window = GameWindow.OTHER
        assertTrue(!queued())
        run.window = GameWindow.GAME
        run.settings = run.settings.copy(dialogueSession = 1)
        assertTrue(!queued())
    }

    @Test
    fun `rejected narration taps retry only on a new matching page and never replace dialogue choices`() {
        val run = DialogueRun()
        run.dispatch = false
        run.narrate()
        assertTrue(run.logs.isEmpty())
        run.dispatch = true
        run.narrate(elapsed = 1_200, marker = false)
        run.narrate()
        run.assertTaps(listOf(640 to 549, 640 to 549))
        assertEquals(1, run.logs.size)
        run.menu(dailyColor = GRAY).use { run.tick(it) }
        run.assertTaps(listOf(640 to 549, 640 to 549, 801 to 188))
    }

    private class DialogueRun : IOcrService, ActionEmitter, AutoSkipEvents {
        val logs = mutableListOf<String>()
        override fun onAutoSkipLog(message: String) { logs.add(message) }
        override fun onTalkHistoryMatched() = Unit
        override fun onChatIconsRecognized(count: Int, topX: Int, topY: Int) = Unit
        override fun onChatIconClicked(x: Int, y: Int) = Unit
        val clicks = mutableListOf<ClickAction>()
        val points get() = clicks.map { it.x to it.y }
        fun assertTaps(expected: List<Pair<Int, Int>>) {
            assertEquals(expected.size, points.size)
            expected.zip(points).forEach { (target, actual) ->
                // 图标从原始帧到识别帧再映回时有像素取整。
                assertEquals(target.first.toDouble(), actual.first.toDouble(), 2.0)
                assertEquals(target.second.toDouble(), actual.second.toDouble(), 2.0)
            }
        }

        var settings = TriggerSettings(true, false, true, true)
        var mainUi = false
        var foreground = true
        var window = GameWindow.GAME
        var dispatch: Boolean? = true
        var menuWords: List<OcrResultRegion>? = null
        private var sequence = 0
        var pageText: List<Triple<Int, Int, String>>? = null
        var labels = emptyList<Pair<Int, String>>()
        var ocrCalls = 0
        var ocrDelay = 0L
        private var time = 10000L
        private val feature = AutoSkipFeature(
            template = { name, area -> loadObject(name, area.width, area.height) },
            events = this, now = { time }, canClick = { true },
            canClaim = { foreground && it == settings.dialogueSession }, mainUi = { mainUi },
            gameWindow = { window },
        )

        var quickSkipRequested = false

        fun tick(content: CaptureContent, elapsed: Long = 100L, generation: Long = 0L, fresh: Boolean = true) {
            time += elapsed
            val tick = FeatureTick(content.scale.captureWidth, content.scale.captureHeight, content, fresh, generation)
            feature.onTick(tick, settings, this)
            quickSkipRequested = tick.quickSkipRequested
        }

        // 按手机截图布局构造无历史图案的欢迎语，验证独立的台词继续标记。
        fun welcome(w: Int = 1280, h: Int = 590, generation: Long = 0, missing: String = "", elapsed: Long = 100L) {
            val frame = Mat(590, 1280, CvType.CV_8UC3, Scalar(87.0, 65.0, 52.0))
            val gold = Scalar(17.0, 191.0, 252.0)
            val white = Scalar.all(238.0)
            if (missing != "controls") for (x in listOf(238.0, 289.0, 340.0)) {
                Imgproc.circle(frame, Point(x, 33.0), 13, white, -1)
            }
            if (missing != "speaker") {
                Imgproc.putText(frame, "NPC", Point(609.0, 447.0), Imgproc.FONT_HERSHEY_SIMPLEX, 1.0, gold, 2)
            }
            if (missing != "subtitle") {
                Imgproc.putText(frame, "WELCOME", Point(564.0, 498.0), Imgproc.FONT_HERSHEY_SIMPLEX, 1.0, white, 2)
                Imgproc.putText(frame, "ADVENTURER", Point(542.0, 524.0), Imgproc.FONT_HERSHEY_SIMPLEX, 1.0, white, 2)
            }
            if (missing != "diamond") {
                val corners = listOf(Point(631.0, 555.0), Point(640.0, 547.0), Point(649.0, 555.0),
                    Point(640.0, 563.0), Point(631.0, 555.0))
                corners.zipWithNext { a, b -> Imgproc.line(frame, a, b, gold, 2) }
            }
            Imgproc.resize(frame, frame, org.opencv.core.Size(w.toDouble(), h.toDouble()))
            CaptureContent.fromBgr(frame, w, h, ++sequence, this).use { tick(it, elapsed, generation) }
        }

        fun narrate(frame: Int = ++sequence, hint: Int = 255, marker: Boolean = true, elapsed: Long = 100) {
            val pixels = NarrationTest.narration(hint = hint, marker = marker)
            CaptureContent.fromBgr(pixels, 1280, 590, frame, this).use { tick(it, elapsed) }
        }

        override fun emit(action: AutomationAction) {
            clicks.add(action as ClickAction)
            dispatch?.let { action.onDispatched?.invoke(it) }
        }

        override fun recognize(mat: Mat): OcrResult {
            ocrCalls++
            time += ocrDelay
            pageText?.let { lines ->
                if (lines.isEmpty()) return OcrResult(emptyList())
                val (left, top) = when (mat.cols()) {
                    870 -> 204 to 53 // 每日委托提示
                    537 -> 665 to 153 // 主界面交互
                    1280 -> 0 to 383 // 全部领取
                    972 -> 153 to 53 // 再次派遣
                    1241 -> 0 to 0 // 探索派遣标题
                    435 -> 844 to 407 // 探险中、召回
                    else -> error("unexpected crop: ${mat.size()}")
                }
                return OcrResult(lines.map { (x, y, text) ->
                    OcrResultRegion(IntRect(x - left - 40, y - top - 10, 80, 20), text, 1f)
                })
            }
            menuWords?.let { return OcrResult(it) }
            val scale = if (mat.cols() > 600) 1.5 else 1.0
            return OcrResult(labels.map { (y, text) ->
                val width = if ("探索派遣" in text) 80 else 180
                val rect = IntRect((78 * scale).toInt(), ((y - 57) * scale).toInt(),
                    (width * scale).toInt(), (20 * scale).toInt())
                OcrResultRegion(rect, text, 1f)
            })
        }

        fun page(vararg lines: Triple<Int, Int, String>, icon: String? = null) {
            val frame = Mat(590, 1280, CvType.CV_8UC3, Scalar.all(45.0))
            if (icon != null) {
                val rect = when (icon) {
                    "primogem.png" -> Rect(417, 250, 46, 49)
                    "collect.png" -> Rect(108, 507, 25, 26)
                    "re.png" -> Rect(738, 447, 25, 26)
                    "map_close.png" -> Rect(1208, 22, 24, 23)
                    else -> error(icon)
                }
                val src = decodeAsset(File(autoSkipDir(), icon))
                val dst = frame.submat(rect)
                Imgproc.resize(src, dst, dst.size())
                dst.release()
                src.release()
            }
            pageText = lines.toList()
            CaptureContent.fromBgr(frame, 1280, 590, ocrService = this).use { tick(it, 1200) }
            pageText = null
        }

        // 关闭按钮来自项目的独立手机裁图。按截图布局放置右下召回，验证不向它派发手势。
        fun expeditionPage(
            w: Int = 1280, h: Int = 590, elapsed: Long = 1200, header: Boolean = true,
            close: Boolean = true, text: Boolean = false, x: Int = 1179, fresh: Boolean = true,
            generation: Long = 0L, iconSize: Int = 55, statusOnly: Boolean = false, dimmed: Boolean = false,
            recall: Boolean = false, bar: Boolean = true, symbol: String? = null, shift: Int = 0,
        ) {
            val frame = Mat(h, w, CvType.CV_8UC3, Scalar.all(43.0))
            val sx = w / 1280.0
            val sy = h / 590.0
            // 位置随屏宽变化，图标内部偏移和尺寸都随屏高缩放。
            fun place(file: File, xAnchor: Int, top: Int, width: Int, height: Int, xOffset: Double = 0.0) {
                val src = decodeAsset(file)
                val dst = frame.submat(Rect((xAnchor * sx - xOffset * sy).roundToInt(), (top * sy).roundToInt(),
                    (width * sy).roundToInt(), (height * sy).roundToInt()))
                try { Imgproc.resize(src, dst, dst.size(), 0.0, 0.0, Imgproc.INTER_AREA) }
                finally { dst.release(); src.release() }
            }
            fun point(px: Int, py: Int) = Point((px + shift) * sx, py * sy)
            val white = Scalar(215.0, 228.0, 237.0)
            val ink = Scalar(63.0, 52.0, 45.0)
            if (header) place(File(autoSkipDir(), "icon_explore.png"), 87, 17, 29, 32)
            else Imgproc.rectangle(frame, Point(80 * sx, 14 * sy), Point(119 * sx, 87 * sy), ink, -1)
            if (close && symbol == null) {
                val crop = File(autoSkipDir(), "../../../../test/resources/recognition/cutout/map-close.png")
                place(crop, x + shift, 33 - iconSize / 2, iconSize, iconSize, 0.54 * iconSize)
            } else if (close) {
                Imgproc.circle(frame, point(x, 33), (18 * sy).roundToInt(), white, -1, Imgproc.LINE_AA)
                val dx = if (symbol == "+") 11 else 8
                val dy = if (symbol == "+") 0 else 8
                Imgproc.line(frame, point(x - dx, 33 - dy), point(x + dx, 33 + dy), ink, (4 * sy).roundToInt())
                Imgproc.line(frame, point(x + dy, 33 - dx), point(x - dy, 33 + dx), ink, (4 * sy).roundToInt())
            }
            if (bar) {
                Imgproc.rectangle(frame, point(909, 442), point(1200, 489), Scalar(74.0, 160.0, 227.0), -1)
                Imgproc.putText(frame, "14:59", point(1090, 470), Imgproc.FONT_HERSHEY_SIMPLEX, 0.65 * sy, white, 2)
            }
            Imgproc.rectangle(frame, point(1006, 528), point(1200, 568), white, -1)
            if (recall) {
                val red = Scalar(90.0, 82.0, 232.0)
                Imgproc.circle(frame, point(1026, 548), (14 * sy).roundToInt(), ink, -1)
                Imgproc.circle(frame, point(1026, 548), (8 * sy).roundToInt(), red, (2 * sy).roundToInt())
                Imgproc.line(frame, point(1021, 554), point(1031, 542), red, (2 * sy).roundToInt())
            }
            if (dimmed) frame.convertTo(frame, -1, 0.52)
            pageText = buildList {
                if (text) add(Triple(179, 33, "探索派遣"))
                if (text || statusOnly) {
                    add(Triple(977, 467, "探險中"))
                    add(Triple(1109, 545, "召回"))
                }
            }
            CaptureContent.fromBgr(frame, w, h, ++sequence, this).use { tick(it, elapsed, generation, fresh) }
            pageText = null
        }

        // 按 1280×590 七行菜单的布局合成，不包含账号信息或截图原件。
        fun menu(
            daily: Boolean = true, expedition: Boolean = true, greeting: Boolean = true, scale: Int = 1,
            dailyColor: Color? = GOLD, expeditionColor: Color? = GOLD, rankColor: Color = Color.WHITE,
            iconScale: Double = 1.0, background: Color = Color(43, 52, 61),
        ): CaptureContent {
            val frame = Mat(590 * scale, 1280 * scale, CvType.CV_8UC3, Scalar.all(45.0))
            fun stamp(name: String, x: Int, y: Int, width: Int, height: Int) {
                val w = Math.round(width * iconScale).toInt()
                val h = Math.round(height * iconScale).toInt()
                val icon = decodeAsset(File(autoSkipDir(), name))
                val dst = frame.submat(Rect(x * scale - w * scale / 2, y * scale - h * scale / 2,
                    w * scale, h * scale))
                Imgproc.resize(icon, dst, dst.size())
                dst.release()
                icon.release()
            }
            fun label(y: Int, text: String, color: Color?) {
                if (color == null) return
                val image = BufferedImage(208 * scale, 26 * scale, BufferedImage.TYPE_3BYTE_BGR)
                val g = image.createGraphics()
                g.color = background
                g.fillRect(0, 0, image.width, image.height)
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g.font = Font("SansSerif", Font.BOLD, 19 * scale)
                g.color = color
                val value = if (g.font.canDisplayUpTo(text) == -1) text else "EXP123456789".take(text.length * 3 / 2)
                g.drawString(value, 0, 20 * scale)
                g.dispose()
                val dst = frame.submat(Rect(820 * scale, (y - 13) * scale, image.width, image.height))
                dst.put(0, 0, (image.raster.dataBuffer as DataBufferByte).data)
                dst.release()
            }
            if (daily || labels.any { it.first == 87 }) label(87, "领取「每日委托」奖励", dailyColor)
            if (daily || expedition || labels.isNotEmpty()) label(137, "领取「冒险等阶」奖励", rankColor)
            if (expedition || labels.any { it.first == 188 }) label(188, "探索派遣", expeditionColor)
            stamp("talk_history.png", 238, 33, 17, 15)
            if (daily) stamp("icon_daily_reward.png", 801, 87, 30, 31)
            if (expedition) stamp("icon_explore.png", 801, 188, 24, 26)
            // 气泡模板只含三个点，实际图标周围还有白色气泡，缩小时边缘也应为白色。
            if (greeting) {
                Imgproc.circle(frame, Point(801.0 * scale, 341.0 * scale), 12 * scale, Scalar.all(253.0), -1)
                stamp("chat_icon.png", 801, 341, 16, 9)
            }
            return CaptureContent.fromBgr(frame, frame.cols(), frame.rows(), frameIndex = ++sequence, ocrService = this)
        }
    }

    private fun requireSearch(
        ro: RecognitionObject,
        scale: CaptureScale,
    ) = ReferenceSearch.tryGetRegion(
        srcWidth = scale.recognitionWidth,
        srcHeight = scale.recognitionHeight,
        roi = ro.regionOfInterest,
        referenceImageSize = ro.referenceImageSize,
        referenceBoundingBox = ro.referenceBoundingBox,
        searchOptions = ro.searchOptions,
        canUseReferenceSearch = true,
        recognitionType = ro.recognitionType,
    ) ?: error("reference search returned null for ${ro.name}")

    companion object {
        private val GOLD = Color(255, 204, 51)
        private val GRAY = Color(152, 153, 154)
        private const val NATIVE_WIDTH = 2400
        private const val NATIVE_HEIGHT = 1080
        private val TALK_HIT = IntRect(334, 37, 25, 21)
        private val CHAT_HITS = listOf(
            IntRect(1198, 417, 24, 14),
            IntRect(1198, 492, 24, 14),
            IntRect(1198, 566, 24, 14),
        )

        @JvmStatic
        @BeforeClass
        fun loadOpenCv() {
            assertTrue("OpenCV failed to load for JVM unit tests", OpenCvRuntime.ensureLoaded())
        }

        private fun loadObject(objectName: String, captureWidth: Int, captureHeight: Int): RecognitionObject {
            val dir = autoSkipDir()
            return RecognitionObjectJsonLoader.load(
                json = File(dir, "Recognition.json").readText(Charsets.UTF_8),
                objectName = objectName,
                context = RecognitionObjectJsonLoadContext(
                    captureWidth = captureWidth,
                    captureHeight = captureHeight,
                    templateLoader = { fileName, _ ->
                        decodeAsset(File(dir, fileName))
                    },
                ),
            )
        }

        private fun loadShotBgr(): Mat = decodeAsset(shotFile())

        private fun decodeAsset(file: File): Mat {
            val bytes = file.readBytes()
            val encoded = Mat(1, bytes.size, CvType.CV_8UC1)
            encoded.put(0, 0, bytes)
            val decoded = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR)
            encoded.release()
            assertTrue("failed to decode ${file.name}", !decoded.empty())
            return decoded
        }

        private fun autoSkipDir(): File {
            return listOf(
                File("src/main/assets/recognition/AutoSkip"),
                File("app/src/main/assets/recognition/AutoSkip"),
            ).first { it.isDirectory }
        }

        private fun shotFile(): File {
            val resource = AutoSkipWideScreenMatchTest::class.java.getResource("/autoskip_2400x1080.jpeg")
            if (resource != null && resource.protocol == "file") {
                return File(resource.toURI())
            }
            return listOf(
                File("src/test/resources/autoskip_2400x1080.jpeg"),
                File("app/src/test/resources/autoskip_2400x1080.jpeg"),
            ).first { it.isFile }
        }

        private fun IntRect.contains(other: IntRect): Boolean {
            return x <= other.x &&
                y <= other.y &&
                x + width >= other.x + other.width &&
                y + height >= other.y + other.height
        }

        private fun overlapEnough(a: IntRect, b: IntRect): Boolean {
            val left = maxOf(a.x, b.x)
            val top = maxOf(a.y, b.y)
            val right = minOf(a.x + a.width, b.x + b.width)
            val bottom = minOf(a.y + a.height, b.y + b.height)
            if (right <= left || bottom <= top) return false
            val inter = (right - left) * (bottom - top)
            val minArea = minOf(a.width * a.height, b.width * b.height).coerceAtLeast(1)
            return inter * 2 >= minArea
        }
    }
}
