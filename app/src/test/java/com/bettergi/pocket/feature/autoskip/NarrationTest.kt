package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.opencv.OpenCvRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.imgcodecs.Imgcodecs
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte

class NarrationTest {
    @Test
    fun `flashing hint and faint diamond survive scaling and compression`() {
        for ((w, h) in listOf(1280 to 590, 1280 to 720, 1920 to 1080, 2640 to 1216, 3040 to 1904)) {
            for (hint in listOf(0, 16, 255)) {
                val pixels = narration(w, h, hint = hint, faint = true)
                val jpeg = MatOfByte()
                val options = MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 70)
                val frame = try {
                    assertTrue(Imgcodecs.imencode(".jpg", pixels, jpeg, options))
                    Imgcodecs.imdecode(jpeg, Imgcodecs.IMREAD_COLOR)
                } finally {
                    pixels.release()
                    jpeg.release()
                    options.release()
                }
                CaptureContent.fromBgr(frame, w, h).use {
                    val target = findNarrationContinue(it.captureRectArea) ?: error("missed ${w}x$h hint=$hint")
                    val (x, y) = target.centerOnNativeCapture()
                    assertEquals(w / 2.0, x.toDouble(), h * 0.01)
                    assertEquals(h * 0.93, y.toDouble(), h * 0.015)
                }
            }
        }
    }

    @Test
    fun `black transitions loading tips solid buttons and unrelated scenes do not advance`() {
        for (frame in listOf(
            Mat.zeros(590, 1280, CvType.CV_8UC3),
            narration(text = false),
            narration(marker = false),
            narration(solid = true),
            narration(background = Color(52, 42, 41)),
            narration(offset = 28),
        )) {
            CaptureContent.fromBgr(frame, 1280, 590).use {
                assertNull(findNarrationContinue(it.captureRectArea))
            }
        }
    }

    companion object {
        @JvmStatic @BeforeClass
        fun initCv() = assertTrue(OpenCvRuntime.ensureLoaded())

        // 只按截图布局生成测试像素，不依赖外部图片或 OCR。
        fun narration(
            width: Int = 1280, height: Int = 590, hint: Int = 255, faint: Boolean = false,
            text: Boolean = true, marker: Boolean = true, solid: Boolean = false,
            background: Color = Color.BLACK, offset: Int = 0,
        ): Mat {
            val image = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
            val g = image.createGraphics()
            g.color = background
            g.fillRect(0, 0, width, height)
            g.translate(width / 2, 0)
            g.scale(height / 590.0, height / 590.0)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            fun line(value: String, size: Int, baseline: Int, ink: Color) {
                g.font = Font("SansSerif", Font.BOLD, size)
                g.color = ink
                g.drawString(value, -g.fontMetrics.stringWidth(value) / 2, baseline)
            }
            if (text) line("大门打开，两人从屋内走了出来。", 24, 295, Color.WHITE)
            line("点击后继续", 16, 520, Color(255, 204, 51, hint))
            if (marker) {
                g.translate(offset, 549)
                g.stroke = BasicStroke(2f)
                g.color = Color(222, 149, 15)
                if (solid) g.fillRect(-8, -8, 16, 16)
                g.drawPolyline(intArrayOf(-9, 0, 9), intArrayOf(0, 8, 0), 3)
                if (faint) g.color = Color(45, 26, 4)
                g.drawPolyline(intArrayOf(-9, 0, 9), intArrayOf(0, -8, 0), 3)
            }
            g.dispose()
            return Mat(height, width, CvType.CV_8UC3).apply {
                put(0, 0, (image.raster.dataBuffer as DataBufferByte).data)
            }
        }
    }
}
