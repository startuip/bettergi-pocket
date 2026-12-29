package com.bettergi.pocket.feature.quickteleport

import android.content.res.AssetManager
import com.bettergi.pocket.BuildConfig
import com.bettergi.pocket.pathing.vision.ScreenTemplate
import com.bettergi.pocket.pathing.vision.TemplateHit
import com.bettergi.pocket.pathing.vision.Threshold
import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.IntSize
import com.bettergi.pocket.recognition.TemplateAssetLoader
import com.bettergi.pocket.recognition.area.GameUiCalibration
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.ReferenceSearch
import com.bettergi.pocket.recognition.opencv.MatOps
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class TeleportStep { OPTION, CONFIRM }
internal data class TeleportTarget(val step: TeleportStep, val x: Int, val y: Int)

/** 只读大地图控件。所有结果均相对于识别帧，点击前再转换为原生坐标。 */
internal class QuickTeleportVision(
    private val load: (String) -> Mat,
    private val optionNames: () -> List<String>,
) {
    private val gear by lazy { load("map_settings.png") }
    private val slider by lazy { load("map_zoom_knob.png") }
    private val close by lazy { load("map_close.png") }
    private val pin by lazy { load("teleport_button.png") }
    private val icons by lazy {
        optionNames().sortedBy { COMMON.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            .map { load("options/$it") }
    }

    private fun mapScale(area: ImageRegion): Double? {
        val w = area.width
        val h = area.height
        if (w <= h || h < 320) return null
        val gray = area.cacheGreyMatSafe
        val scale = ReferenceSearch.mapReferenceRect(
            w, h, IntSize(3040, 1904), IntRect(0, 1550, 320, 354), uiGeometry = GameUiCalibration.current,
        )?.scale ?: return null
        // 先查左下角齿轮。按钮面板、挖孔边距或悬浮窗遮挡时，还可由左侧缩放滑块确认。
        val scales = doubleArrayOf(scale, scale * 1.11, scale * 0.91, scale * 1.22)
        val gearBox = IntRect(0, h * 84 / 100, w / 5, h / 6)
        val zoomBox = IntRect(0, h / 4, w / 6, h / 2)
        return scales.firstOrNull { match(gray, gear, gearBox, it, Threshold.MAP_CHROME) != null }
            ?: scales.firstOrNull { match(gray, slider, zoomBox, it, 0.88) != null }
    }

    // 横屏复核时额外检查右侧控件，单独出现齿轮或关闭按钮均不作为游戏证据。
    fun isMap(area: ImageRegion): Boolean {
        val ui = mapScale(area) ?: return false
        val w = area.width
        val h = area.height
        val gray = area.cacheGreyMatSafe
        return match(gray, close, IntRect(w * 4 / 5, 0, w / 5, h / 6), ui, Threshold.MAP_CHROME) != null ||
            match(gray, pin, IntRect(w / 2, h * 4 / 5, w / 2, h / 5), ui, Threshold.TELEPORT_BUTTON) != null
    }

    fun detect(area: ImageRegion): TeleportTarget? {
        val ui = mapScale(area) ?: return null
        val gray = area.cacheGreyMatSafe
        val w = area.width
        val h = area.height

        val buttonBox = IntRect(w / 2, h * 4 / 5, w / 2, h / 5)
        val button = match(gray, pin, buttonBox, ui, Threshold.TELEPORT_BUTTON)
        if (button != null) return TeleportTarget(TeleportStep.CONFIRM, button.centerX, button.centerY)

        // 普通浏览状态下，地图上也遍布锚点和地名，不能把它们当作可点击列表。
        val closeBox = IntRect(w * 4 / 5, 0, w / 5, h / 6)
        if (match(gray, close, closeBox, ui, Threshold.MAP_CHROME) != null) return null
        return firstOption(gray, ui * 1904 / 1080)
    }

    private fun firstOption(gray: Mat, scale: Double): TeleportTarget? {
        val labels = listLabels(gray, scale)
        for (label in labels) {
            // 至少两行左对齐、间距相近的白字，只有带已知图标的行才允许点。
            val aligned = labels.any {
                abs(it.x - label.x) <= 16 * scale && abs(it.centerY - label.centerY).toDouble() in 42 * scale..145 * scale
            }
            if (!aligned) continue
            val box = IntRect(
                label.x - (92 * scale).toInt(), label.centerY - (42 * scale).toInt(),
                (92 * scale).toInt(), (84 * scale).toInt(),
            )
            for (icon in icons) {
                if (ICON_RATIOS.any { match(gray, icon, box, scale * it, 0.86) != null }) {
                    return TeleportTarget(TeleportStep.OPTION, label.centerX, label.centerY)
                }
            }
        }
        return null
    }

    // 先合并白色字形并检查深色行底，再在文字左侧匹配小图标，避免每帧全图跑 OCR。
    private fun listLabels(gray: Mat, scale: Double): List<IntRect> {
        val left = gray.cols() * 2 / 5
        val top = gray.rows() / 14
        val view = gray.submat(top, gray.rows() - top, left, gray.cols())
        val mask = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size((15 * scale).roundToInt().toDouble(), 3.0))
        try {
            Imgproc.threshold(view, mask, 211.0, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            return contours.mapNotNull { contour ->
                val r = Imgproc.boundingRect(contour)
                if (r.height.toDouble() !in 13 * scale..44 * scale || r.width.toDouble() !in 32 * scale..440 * scale ||
                    r.width < r.height * 1.4 || r.x < 55 * scale
                ) return@mapNotNull null
                val y = r.y + r.height / 2
                val pad = (26 * scale).roundToInt()
                if (y < pad || y + pad > view.rows()) return@mapNotNull null
                val strip = view.submat(Rect(r.x, y - pad, r.width, pad * 2))
                val dark = Mat()
                try {
                    Core.inRange(strip, Scalar(16.0), Scalar(122.0), dark)
                    if (Core.countNonZero(dark) < strip.total() * 0.63) return@mapNotNull null
                } finally {
                    strip.release()
                    dark.release()
                }
                IntRect(left + r.x, top + r.y, r.width, r.height)
            }.sortedBy { it.centerY }.take(12)
        } finally {
            contours.forEach { it.release() }
            kernel.release()
            mask.release()
            hierarchy.release()
            view.release()
        }
    }

    private fun match(gray: Mat, template: Mat, rect: IntRect, scale: Double, threshold: Double): TemplateHit? {
        val size = IntSize((template.cols() * scale).roundToInt(), (template.rows() * scale).roundToInt())
        val scaled = MatOps.resize(template, size, if (scale < 1) Imgproc.INTER_AREA else Imgproc.INTER_CUBIC)
        return try {
            ScreenTemplate.findBest(gray, scaled, rect, threshold)
        } finally {
            if (scaled !== template) scaled.release()
        }
    }

    companion object {
        private val ICON_RATIOS = doubleArrayOf(1.0, 1.14, 0.88, 1.3)
        private val COMMON = listOf("TeleportWaypoint.png", "StatueOfTheSeven.png", "Domain.png", "Domain2.png")

        fun fromAssets(assets: AssetManager): QuickTeleportVision {
            val loader = TemplateAssetLoader(assets)
            return QuickTeleportVision(load = { name ->
                val task = if (name.startsWith("options/") || !BuildConfig.PATHING_ENABLED) "QuickTeleport" else "Pathing"
                val bgr = loader.load(task, name, 1920, 1080, applyLegacyAssetScale = false)
                try { MatOps.bgrToGray(bgr) } finally { bgr.release() }
            }, optionNames = {
                assets.list("recognition/QuickTeleport/options").orEmpty().filter { it.endsWith(".png") }
            })
        }
    }
}
