package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

/** 收起的悬浮窗可能盖住左上角标识。只在本轮领奖的关闭步骤检查右侧派遣卡片。 */
internal object ExpeditionPanel {
    // 橙色倒计时条、下方浅色胶囊和红色禁行标志须同时存在。召回区域不产生点击坐标。
    fun activeCard(area: ImageRegion): IntRect? {
        val w = area.width
        val h = area.height
        val left = w * 3 / 5
        val top = h * 2 / 3
        val view = area.srcMat.submat(top, h * 9 / 10, left, w)
        val mask = Mat()
        try {
            Core.inRange(view, Scalar(30.0, 123.0, 192.0), Scalar(130.0, 198.0, 255.0), mask)
            return boxes(mask, left, top, 0.68).singleOrNull { bar ->
                bar.width.toDouble() in h * 0.34..h * 0.64 && bar.height.toDouble() in h * 0.05..h * 0.11 &&
                    bar.width.toDouble() / bar.height in 4.9..7.5 && hasRecallSymbol(area.srcMat, bar)
            }
        } finally {
            mask.release()
            view.release()
        }
    }

    private fun hasRecallSymbol(src: Mat, bar: IntRect): Boolean {
        val unit = bar.width / 290.0
        val x = bar.left + (117 * unit).roundToInt()
        val y = bar.bottom + (59 * unit).roundToInt()
        val radius = (17 * unit).roundToInt()
        if (radius < 4 || y + radius > src.rows()) return false
        val badge = src.submat(y - radius, y + radius, x - radius, x + radius)
        val fill = src.submat(y - radius / 2, y + radius / 2, x + radius, x + 3 * radius)
        val mask = Mat()
        try {
            if (Core.mean(fill).`val`.take(3).any { it < 155 }) return false
            Core.inRange(badge, Scalar(15.0, 15.0, 160.0), Scalar(160.0, 150.0, 255.0), mask)
            if (Core.countNonZero(mask) / badge.total().toDouble() !in 0.035..0.30) return false
            Core.inRange(badge, Scalar.all(0.0), Scalar.all(116.0), mask)
            return Core.countNonZero(mask) > badge.total() * 0.18
        } finally {
            mask.release()
            fill.release()
            badge.release()
        }
    }

    fun aligned(cross: IntRect, bar: IntRect): Boolean =
        bar.right - cross.centerX in 0..bar.height && cross.centerY.toDouble() in bar.height * 0.3..bar.height * 1.3

    // 只在卡片上方寻找真实的圆形叉号。不同设备上的箭头尖角、描边和缩放可能与模板有偏差。
    fun roundClose(area: ImageRegion, bar: IntRect): Region? {
        val gray = area.cacheGreyMatSafe
        val left = bar.right - 2 * bar.height
        val view = gray.submat(0, 2 * bar.height, left, minOf(gray.cols(), bar.right + bar.height))
        val mask = Mat()
        try {
            Imgproc.threshold(view, mask, 173.0, 255.0, Imgproc.THRESH_BINARY)
            val hit = boxes(mask, left, 0, 0.60).singleOrNull { box ->
                aligned(box, bar) && box.width.toDouble() in bar.height * 0.53..bar.height * 1.02 &&
                    abs(box.height - box.width) <= box.width * 0.17 && hasCross(gray, box)
            }
            return hit?.let { area.derive(it) }
        } finally {
            mask.release()
            view.release()
        }
    }

    // 四条对角臂和中心应为深色，上下左右四个扇区为浅色，排除加号、角色头像和普通圆点。
    private fun hasCross(gray: Mat, box: IntRect): Boolean {
        val symbol = gray.submat(box.top, box.bottom, box.left, box.right)
        val grid = Mat()
        try {
            Imgproc.resize(symbol, grid, Size(9.0, 9.0), 0.0, 0.0, Imgproc.INTER_AREA)
            val pixels = ByteArray(81)
            grid.get(0, 0, pixels)
            fun value(x: Int, y: Int) = pixels[y * 9 + x].toInt() and 255
            val light = minOf(value(4, 2), value(4, 6), value(2, 4), value(6, 4))
            val dark = maxOf(value(4, 4), value(2, 2), value(6, 2), value(2, 6), value(6, 6))
            return light >= 175 && dark + 40 <= light
        } finally {
            grid.release()
            symbol.release()
        }
    }

    private fun boxes(mask: Mat, x: Int, y: Int, minFill: Double): List<IntRect> {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            return contours.mapNotNull { contour ->
                val r = Imgproc.boundingRect(contour)
                if (Imgproc.contourArea(contour) < r.area() * minFill) null
                else IntRect(x + r.x, y + r.y, r.width, r.height)
            }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }
}
