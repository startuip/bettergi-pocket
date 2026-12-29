package com.bettergi.pocket.feature.quickteleport

import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.opencv.OpenCvRuntime
import org.junit.After
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.roundToInt

class QuickTeleportVisionTest {
    private val dir = if (File("src/main/assets").isDirectory) File("src") else File("app/src")
    private val assets = dir.resolve("main/assets/recognition")
    private val options = assets.resolve("QuickTeleport/options")
    private val templates = mutableListOf<Mat>()
    private val vision = QuickTeleportVision({ name ->
        val folder = if (name.startsWith("options/")) "QuickTeleport" else "Pathing"
        Imgcodecs.imread(assets.resolve("$folder/$name").path, Imgcodecs.IMREAD_GRAYSCALE).also {
            assertFalse(it.empty())
            templates.add(it)
        }
    }, { options.list()!!.toList() })

    @After fun release() = templates.forEach { it.release() }

    private fun paste(frame: Mat, file: File, x: Int, y: Int, scale: Double) {
        val sample = Imgcodecs.imread(file.path)
        assertFalse(sample.empty())
        val roi = frame.submat(Rect(x, y, (sample.cols() * scale).roundToInt(), (sample.rows() * scale).roundToInt()))
        try {
            Imgproc.resize(sample, roi, roi.size(), 0.0, 0.0, Imgproc.INTER_AREA)
        } finally {
            roi.release()
            sample.release()
        }
    }

    private fun crop(frame: Mat, name: String, x: Int, y: Int, scale: Double) =
        paste(frame, dir.resolve("test/resources/pathing/phone-hud/$name.png"), x, y, scale)

    private fun detect(frame: Mat): TeleportTarget? =
        CaptureContent.fromBgr(frame, frame.cols(), frame.rows()).use { content ->
            val area = content.captureRectArea
            val hit = vision.detect(area) ?: return null
            val (x, y) = area.derive(hit.x, hit.y).centerOnNativeCapture()
            hit.copy(x = x, y = y)
        }

    @Test fun independentTabletCropsAndWidePhoneInsetsLandOnNativeButton() {
        for ((w, h, inset) in listOf(Triple(3040, 1904, 0), Triple(2640, 1216, 95), Triple(2400, 1080, 90),
            Triple(1280, 590, 46))) {
            val scale = h / 1904.0 * if (inset == 0) 1.0 else 1.11
            val frame = Mat.zeros(h, w, CvType.CV_8UC3)
            if (w == 2400) {
                paste(frame, dir.resolve("test/resources/recognition/cutout/map-settings.png"), 100, 955, 1.0)
            } else {
                crop(frame, "map-settings", inset, h - (354 * scale).roundToInt(), scale)
            }
            crop(frame, "teleport-button", w - inset - (1040 * scale).roundToInt(), h - (224 * scale).roundToInt(), scale)
            val hit = detect(frame)
            assertNotNull("button on ${w}x$h", hit)
            assertEquals(TeleportStep.CONFIRM, hit!!.step)
            assertEquals(w - inset - 886 * scale, hit.x.toDouble(), 5.0)
            assertEquals(h - 143 * scale, hit.y.toDouble(), 5.0)
        }
    }

    @Test fun mapRecoveryRequiresControlsOnBothSides() {
        fun isMap(left: Boolean, right: Boolean): Boolean {
            val frame = Mat.zeros(1904, 3040, CvType.CV_8UC3)
            if (left) crop(frame, "map-settings", 0, 1550, 1.0)
            if (right) crop(frame, "map-close", 2500, 0, 1.0)
            return CaptureContent.fromBgr(frame, 3040, 1904).use { vision.isMap(it.captureRectArea) }
        }
        assertFalse(isMap(false, true))
        assertFalse(isMap(true, false))
        assertTrue(isMap(true, true))
        assertTrue(templates.size <= 4)
    }

    @Test fun requiresMapControlsAndActualButton() {
        fun panel(knob: Boolean, positive: Boolean): TeleportTarget? {
            val frame = Mat.zeros(1904, 3040, CvType.CV_8UC3)
            if (knob) crop(frame, "zoom-knob", 30, 680, 1.0)
            crop(frame, if (positive) "teleport-button" else "teleport-button-negative", 2000, 1680, 1.0)
            return detect(frame)
        }
        assertNull(panel(false, true))
        assertNull(panel(true, false))
        assertEquals(TeleportStep.CONFIRM, panel(true, true)?.step)
        assertTrue(templates.size <= 4)
    }

    // 列表测试使用合成行，验证几何筛选和排序。按钮与地图控件来自独立的真机裁图。
    private fun listFrame(rows: List<String?>, close: Boolean = false, dark: Boolean = true): Mat {
        val frame = Mat(1080, 1920, CvType.CV_8UC3, Scalar.all(157.0))
        val s = 1080.0 / 1904
        crop(frame, "map-settings", 0, 1080 - (354 * s).roundToInt(), s)
        if (close) crop(frame, "map-close", 1920 - (540 * s).roundToInt(), 0, s)
        for ((i, icon) in rows.withIndex()) {
            val y = 400 + i * 80
            if (dark) Imgproc.rectangle(frame, Point(1200.0, y - 35.0), Point(1550.0, y + 35.0), Scalar.all(58.0), -1)
            if (icon != null) paste(frame, options.resolve("$icon.png"), 1220, y - 20, 1.0)
            Imgproc.putText(frame, "Waypoint", Point(1280.0, y + 8.0), Imgproc.FONT_HERSHEY_SIMPLEX, 0.9, Scalar.all(252.0), 2)
        }
        return frame
    }

    @Test fun topmostRecognizedRowWinsRegardlessOfTemplateOrder() {
        val target = detect(listFrame(listOf(null, "StatueOfTheSeven", "TeleportWaypoint")))
        assertEquals(TeleportStep.OPTION, target?.step)
        assertEquals(480.0, target!!.y.toDouble(), 5.0)
        assertTrue(target.x in 1280..1450)
        assertEquals(26, options.list()!!.size)
    }

    @Test fun rejectsOrdinaryMapIsolatedLabelsAndUnknownIcons() {
        val rows = listOf("TeleportWaypoint", "Domain")
        assertNull(detect(listFrame(rows, close = true)))
        assertNull(detect(listFrame(rows, dark = false)))
        assertNull(detect(listFrame(rows.take(1))))
        assertNull(detect(listFrame(listOf(null, null))))
    }

    @Test fun scaledListSkipsUnknownTopRowAndUsesDomain() {
        val frame = listFrame(listOf(null, "Domain", "TeleportWaypoint"))
        val scaled = Mat(720, 1280, CvType.CV_8UC3)
        try {
            Imgproc.resize(frame, scaled, scaled.size(), 0.0, 0.0, Imgproc.INTER_AREA)
        } finally { frame.release() }
        val target = detect(scaled)
        assertEquals(TeleportStep.OPTION, target?.step)
        assertEquals(320.0, target!!.y.toDouble(), 5.0)
    }

    // 手机重叠菜单中齿轮已隐去，缩放条变暗。图标和字形独立绘制，不把待匹配模板贴回原图。
    private fun phoneMenu(
        w: Int = 2640, h: Int = 1216, rail: Boolean = true, knob: Boolean = true,
        cyan: Boolean = true, twoRows: Boolean = true, gap: Int = 20, background: Boolean = true,
    ): Mat {
        val frame = Mat(590, 1280, CvType.CV_8UC3, Scalar.all(150.0))
        val white = Scalar.all(247.0)
        val blue = if (cyan) Scalar(235.0, 177.0, 56.0) else Scalar.all(86.0)
        val dark = Scalar(68.0, 51.0, 39.0)
        fun box(x: Int, y: Int, x2: Int, y2: Int, c: Scalar) =
            Imgproc.rectangle(frame, Point(x.toDouble(), y.toDouble()), Point(x2.toDouble(), y2.toDouble()), c, -1)
        fun diamond(x: Int, y: Int, rx: Int, ry: Int, c: Scalar) {
            val points = MatOfPoint(Point(x * 1.0, y - ry * 1.0), Point(x + rx * 1.0, y * 1.0),
                Point(x * 1.0, y + ry * 1.0), Point(x - rx * 1.0, y * 1.0))
            try { Imgproc.fillConvexPoly(frame, points, c, Imgproc.LINE_AA) } finally { points.release() }
        }
        if (rail) {
            box(79, 239, 84, 347, Scalar.all(43.0))
            for (y in listOf(229, 360)) {
                diamond(81, y, 8, 8, Scalar.all(212.0))
                diamond(81, y, 6, 6, Scalar.all(78.0))
                box(79, y, 83, y, white)
            }
            box(81, 227, 81, 231, white)
            if (knob) {
                diamond(81, 274, 8, 8, Scalar.all(221.0))
                diamond(81, 274, 4, 4, Scalar.all(44.0))
            }
        }
        for (row in 0..(if (twoRows) 1 else 0)) {
            val y = 354 + row * 51
            if (background) box(810, y - 20, 1145, y + 20, dark)
            if (row == 0) {
                diamond(831, y, 9, 13, white)
                diamond(831, y - 4, 7, 7, dark)
                diamond(831, y - 2, 6, 6, blue)
            } else {
                diamond(831, y, 14, 14, white)
                diamond(831, y, 12, 12, dark)
                diamond(831, y, 5, 5, blue)
            }
            for (n in 0 until 4 + row * 2) {
                val left = 831 + gap + n * 19
                for (dx in listOf(0, 7, 14)) box(left + dx, y - 8, left + dx + 1, y + 8, white)
                for (dy in listOf(-5, 0, 6)) box(left, y + dy, left + 15, y + dy + 1, white)
            }
        }
        val result = Mat(h, w, CvType.CV_8UC3)
        try { Imgproc.resize(frame, result, result.size(), 0.0, 0.0, Imgproc.INTER_LINEAR) }
        finally { frame.release() }
        return result
    }

    @Test fun overlappingWaypointAndDomainSelectUpperPhoneRow() {
        for ((w, h) in listOf(2640 to 1216, 1280 to 590, 2400 to 1080)) {
            val target = detect(phoneMenu(w, h))
            assertEquals("first row on ${w}x$h", TeleportStep.OPTION, target?.step)
            assertEquals(h * 354 / 590.0, target!!.y.toDouble(), 4.0)
            assertTrue(target.x in w * 851 / 1280..w * 926 / 1280)
        }
    }

    @Test fun missingKnobOrTightLabelDoesNotHideTheWaypoint() {
        assertEquals(TeleportStep.OPTION, detect(phoneMenu(knob = false))?.step)
        for (gap in listOf(16, 18, 22)) {
            val target = detect(phoneMenu(gap = gap))
            assertNotNull("gap $gap", target)
            assertEquals(730.0, target!!.y.toDouble(), 5.0)
        }
    }

    @Test fun recoveryOnMenuRequiresBothMapAndList() {
        fun visible(rail: Boolean, twoRows: Boolean) =
            CaptureContent.fromBgr(phoneMenu(rail = rail, twoRows = twoRows), 2640, 1216)
                .use { vision.isMap(it.captureRectArea) }
        assertTrue(visible(true, true))
        assertFalse(visible(false, true))
        assertFalse(visible(true, false))
    }

    @Test fun plainMapAndOtherListsDoNotTriggerPhoneFallback() {
        assertNull(detect(phoneMenu(rail = false)))
        assertNull(detect(phoneMenu(twoRows = false)))
        assertNull(detect(phoneMenu(background = false)))
        assertNull(detect(phoneMenu(cyan = false)))
    }

    companion object {
        @BeforeClass @JvmStatic fun init() = assertTrue(OpenCvRuntime.ensureLoaded())
    }
}
