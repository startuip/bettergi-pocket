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
            .map { it to load("options/$it") }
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
            ?: zoomRailScale(gray, scale)
    }

    // 重叠菜单会隐去齿轮并压暗滑块。缩放条两端仍为同一列的菱形，中间有深色轨道。
    // 用端点间距标定这个界面的缩放比例，不能仅凭一个亮点放行。
    private fun zoomRailScale(gray: Mat, scale: Double): Double? {
        val h = gray.rows()
        val top = h * 32 / 100
        val view = gray.submat(top, h - top, 0, gray.cols() / 6)
        val mask = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.threshold(view, mask, 164.0, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val ends = contours.mapNotNull { contour ->
                val r = Imgproc.boundingRect(contour)
                if (r.width.toDouble() !in 32 * scale..72 * scale || abs(r.width - r.height) > 9 * scale ||
                    Imgproc.contourArea(contour) / r.area() !in 0.30..0.70
                ) return@mapNotNull null
                IntRect(r.x, top + r.y, r.width, r.height)
            }
            for (a in ends) {
                if (a.centerY > h * 0.45) continue
                for (b in ends) {
                    val gap = b.centerY - a.centerY
                    if (gap.toDouble() !in 330 * scale..480 * scale ||
                        abs(a.centerX - b.centerX) > 6 * scale || abs(a.width - b.width) > 10 * scale ||
                        abs(a.centerY + b.centerY - h) > h * 0.035
                    ) continue
                    val half = (gap / 90).coerceAtLeast(1)
                    val x = (a.centerX + b.centerX) / 2
                    val strip = gray.submat(a.centerY + gap / 8, b.centerY - gap / 8, x - half, x + half)
                    try {
                        if (Core.mean(strip).`val`[0] < 105.0) return gap / 380.0
                    } finally { strip.release() }
                }
            }
            return null
        } finally {
            contours.forEach { it.release() }
            mask.release()
            hierarchy.release()
            view.release()
        }
    }

    private data class MapView(val target: TeleportTarget?)

    // 重叠列表出现时右上关闭和底部传送按钮都可能消失，左侧控件和完整列表可共同确认地图。
    fun isMap(area: ImageRegion): Boolean = inspect(area, null) != null

    fun detect(area: ImageRegion, onMiss: ((String) -> Unit)? = null): TeleportTarget? =
        inspect(area, onMiss)?.target

    private fun inspect(area: ImageRegion, onMiss: ((String) -> Unit)?): MapView? {
        val ui = mapScale(area) ?: return null
        val gray = area.cacheGreyMatSafe
        val w = area.width
        val h = area.height

        val buttonBox = IntRect(w / 2, h * 4 / 5, w / 2, h / 5)
        val button = match(gray, pin, buttonBox, ui, Threshold.TELEPORT_BUTTON)
        if (button != null) return MapView(TeleportTarget(TeleportStep.CONFIRM, button.centerX, button.centerY))

        // 普通浏览状态下，地图上也遍布锚点和地名，不能把它们当作可点击列表。
        val closeBox = IntRect(w * 4 / 5, 0, w / 5, h / 6)
        if (match(gray, close, closeBox, ui, Threshold.MAP_CHROME) != null) return MapView(null)
        val option = firstOption(area, ui * 1904 / 1080, onMiss) ?: return null
        return MapView(option)
    }

    private fun firstOption(area: ImageRegion, scale: Double, onMiss: ((String) -> Unit)?): TeleportTarget? {
        val gray = area.cacheGreyMatSafe
        val labels = listLabels(gray, scale)
        var paired = false
        for (label in labels) {
            // 至少两行左对齐、间距相近的白字，只有带已知图标的行才允许点。
            val aligned = labels.any {
                abs(it.x - label.x) <= 16 * scale && abs(it.centerY - label.centerY).toDouble() in 42 * scale..145 * scale
            }
            if (!aligned && !hasAdjacentLabel(gray, label, scale)) continue
            paired = true
            val box = IntRect(
                label.x - (92 * scale).toInt(), label.centerY - (42 * scale).toInt(),
                (92 * scale).toInt(), (84 * scale).toInt(),
            )
            for ((name, icon) in icons) {
                val waypoint = name == "TeleportWaypoint.png"
                for (ratio in ICON_RATIOS) {
                    val hit = match(gray, icon, box, scale * ratio, if (waypoint) 0.70 else 0.86) ?: continue
                    if (hit.score >= 0.86 || waypoint && waypointColors(area.srcMat, label, hit)) {
                        return TeleportTarget(TeleportStep.OPTION, label.centerX, label.centerY)
                    }
                }
            }
        }
        onMiss?.invoke(if (paired) "已检测到多行选项，未匹配传送图标" else "已检测到地图控件，等待重叠列表或传送按钮")
        return null
    }

    // 手机版锚点的宽高和抗锯齿会随缩放变化。较弱的形状匹配还须同时满足蓝芯、白尖和文字位置。
    private fun waypointColors(bgr: Mat, label: IntRect, hit: TemplateHit): Boolean {
        if (abs(label.centerY - hit.centerY) > hit.height / 4 ||
            (label.x - hit.centerX).toDouble() !in hit.height * 0.48..hit.height * 1.12
        ) return false
        fun mean(from: Double, to: Double): DoubleArray {
            val roi = bgr.submat(hit.y + (hit.height * from).toInt(), hit.y + (hit.height * to).toInt(),
                hit.x + hit.width / 3, hit.x + hit.width * 2 / 3)
            return try { Core.mean(roi).`val` } finally { roi.release() }
        }
        val (blue, green, red) = mean(0.36, 0.51)
        if (blue < 160 || green < 112 || blue - red < 64 || green - red < 32) return false
        return mean(0.60, 0.78).take(3).all { it > 185 }
    }

    // 秘境的菱形边框可能和首字粘连。只重查相邻行的文字列，不把左侧图标一起合并。
    private fun hasAdjacentLabel(gray: Mat, label: IntRect, scale: Double): Boolean {
        val radius = (141 * scale).roundToInt()
        val column = IntRect(label.x, label.centerY - radius, (200 * scale).roundToInt(), radius * 2)
            .clampTo(gray.cols(), gray.rows())
        return listLabels(gray, scale, column).any {
            abs(it.x - label.x) <= 8 * scale && abs(it.centerY - label.centerY).toDouble() in 70 * scale..105 * scale
        }
    }

    // 先合并白色字形并检查深色行底，再在文字左侧匹配小图标，避免每帧全图跑 OCR。
    private fun listLabels(gray: Mat, scale: Double, column: IntRect? = null): List<IntRect> {
        val left = column?.x ?: (gray.cols() * 2 / 5)
        val top = column?.y ?: (gray.rows() / 14)
        val minX = if (column == null) 55 * scale else 0.0
        val view = gray.submat(top, column?.bottom ?: (gray.rows() - top), left, column?.right ?: gray.cols())
        val mask = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size((9 * scale).roundToInt().toDouble(), 3.0))
        try {
            Imgproc.threshold(view, mask, 201.0, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            return contours.mapNotNull { contour ->
                val r = Imgproc.boundingRect(contour)
                if (r.height.toDouble() !in 13 * scale..44 * scale || r.width.toDouble() !in 32 * scale..440 * scale ||
                    r.width < r.height * 1.4 || r.x < minX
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
