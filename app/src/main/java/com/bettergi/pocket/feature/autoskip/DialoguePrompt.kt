package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

/** 横屏刚恢复时可能缺少 HUD 标定。只在有明确继续标记的台词页使用，不用于选择菜单。 */
internal fun findDialogueContinue(area: ImageRegion): Region? {
    val w = area.width
    val h = area.height
    if (w <= h || h < 240 || area.srcMat.type() != CvType.CV_8UC3) return null
    val mask = Mat()
    fun bounds(top: Int, bottom: Int, radius: Int, gold: Boolean): Rect {
        val roi = area.srcMat.submat(h * top / 100, h * bottom / 100, w / 2 - radius, w / 2 + radius)
        try {
            if (gold) {
                Imgproc.cvtColor(roi, mask, Imgproc.COLOR_BGR2HSV)
                Core.inRange(mask, Scalar(9.0, 120.0, 110.0), Scalar(38.0, 255.0, 255.0), mask)
            } else {
                Core.inRange(roi, Scalar.all(184.0), Scalar.all(255.0), mask)
            }
            return Imgproc.boundingRect(mask)
        } finally {
            roi.release()
        }
    }
    try {
        // 先检查底部极小区域，排除进度条、实心按钮和偏离中线的图标。
        val diamond = bounds(91, 97, h / 24, true)
        if (diamond.width !in h / 60..h / 20 || diamond.height !in h / 100..h / 20 ||
            abs(diamond.x + diamond.width / 2 - h / 24) > h / 80 ||
            Core.countNonZero(mask) / diamond.area() !in 0.07..0.65) return null

        val name = bounds(71, 77, h / 5, true)
        if (name.width < h / 22 || name.height < h / 60 ||
            abs(name.x + name.width / 2 - h / 5) > h / 25 ||
            Core.countNonZero(mask) / name.area() !in 0.06..0.75) return null
        val words = bounds(80, 90, h / 3, false)
        if (words.width < h / 10 || words.height < h / 55 ||
            abs(words.x + words.width / 2 - h / 3) > h / 14 ||
            Core.countNonZero(mask) / words.area() !in 0.04..0.70) return null

        if (!hasDialogueControls(area)) return null
        return area.derive(w / 2 - h / 24 + diamond.x, h * 91 / 100 + diamond.y, diamond.width, diamond.height)
    } finally {
        mask.release()
    }
}

// 左上角历史、隐藏和声音按钮大小相似，位于同一行且等距排列。
private fun hasDialogueControls(area: ImageRegion): Boolean {
    val h = area.height
    val strip = area.srcMat.submat(h / 50, h / 10, area.width / 12, area.width * 2 / 5)
    val mask = Mat()
    val labels = Mat()
    val stats = Mat()
    val centers = Mat()
    try {
        Core.inRange(strip, Scalar.all(178.0), Scalar.all(255.0), mask)
        val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centers)
        val buttons = ArrayList<Int>()
        val row = IntArray(5)
        for (i in 1 until n) {
            stats.get(i, 0, row)
            val (x, y, width, height, pixels) = row
            if (width in h / 30..h / 16 && height in h / 30..h / 16 &&
                abs(width - height) <= h / 100 && abs(y + height / 2 - h / 28) <= h / 80 &&
                pixels > width * height / 4) buttons.add(x + width / 2)
        }
        buttons.sort()
        return buttons.windowed(3).any { (a, b, c) ->
            b - a in h / 15..h / 9 && abs((b - a) - (c - b)) <= h / 80
        }
    } finally {
        strip.release()
        mask.release()
        labels.release()
        stats.release()
        centers.release()
    }
}
