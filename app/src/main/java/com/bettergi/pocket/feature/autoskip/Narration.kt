package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

internal const val NARRATION_INTERVAL_MS = 1_200L

/** 黑底旁白没有对话历史。「点击后继续」会淡出，下面的金色菱形仍然可见。 */
internal fun findNarrationContinue(area: ImageRegion): Region? {
    val w = area.width
    val h = area.height
    if (w <= h || h < 240 || area.srcMat.type() != CvType.CV_8UC3) return null

    // 先查底部中央的小区域。按高度估计图标大小，兼容超宽屏和缩小后的识别帧。
    val left = w / 2 - h / 16
    val top = h * 90 / 100
    val marker = area.srcMat.submat(top, h * 98 / 100, left, w - left)
    val mask = Mat()
    try {
        if (Core.mean(marker).`val`[1] > 34.0) return null
        Imgproc.cvtColor(marker, mask, Imgproc.COLOR_BGR2HSV)
        Core.inRange(mask, Scalar(7.0, 75.0, 60.0), Scalar(39.0, 255.0, 255.0), mask)
        val box = Imgproc.boundingRect(mask)
        val gold = Core.countNonZero(mask)
        // 菱形下半部可能比上半部亮，允许只剩下发光的下沿。排除进度条和实心按钮。
        if (box.width !in h / 100..h / 18 || box.height !in h / 180..h / 18 ||
            abs(box.x + box.width / 2 - marker.cols() / 2) > h / 48 ||
            box.width > box.height * 3 || box.height > box.width * 2 ||
            gold < h / 45 || gold > box.area() * 0.60
        ) return null

        // 避开悬浮球、边缘黑边和 UID。只有居中的白色笔画和黑底同时出现才接受。
        val middle = area.srcMat.submat(h * 27 / 100, h * 70 / 100, w / 6, w - w / 6)
        try {
            Core.inRange(middle, Scalar.all(0.0), Scalar.all(24.0), mask)
            if (Core.countNonZero(mask) < middle.total() * 0.86) return null
            Core.inRange(middle, Scalar.all(155.0), Scalar.all(255.0), mask)
            val words = Imgproc.boundingRect(mask)
            if (words.width < h / 17 || words.height !in h / 60..h / 4 ||
                abs(words.x + words.width / 2 - middle.cols() / 2) > h / 8 ||
                abs(words.y + words.height / 2 - middle.rows() / 2) > h / 10 ||
                Core.countNonZero(mask) / words.area() !in 0.025..0.70
            ) return null
        } finally {
            middle.release()
        }
        return area.derive(left + box.x, top + box.y, box.width, box.height)
    } finally {
        mask.release()
        marker.release()
    }
}
