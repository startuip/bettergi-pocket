package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import com.bettergi.pocket.recognition.opencv.MatOps
import org.opencv.core.CvType
import kotlin.math.roundToInt

internal enum class GuildTextColor(val label: String) {
    GOLD("金字"), WHITE("白字"), GRAY("灰字"), UNKNOWN("字色不清"),
}

internal data class GuildOption(val target: Region, val color: GuildTextColor) {
    val available get() = color == GuildTextColor.GOLD

    companion object {
        /** 两个图标的高度不同。按图标换算字号，跳过白色图标，仅读取同行的文字。 */
        fun fromIcon(area: ImageRegion, icon: Region, daily: Boolean): GuildOption {
            val em = icon.height * if (daily) 0.65 else 0.77
            val box = IntRect(
                icon.x + icon.width / 2 + (em * 0.88).roundToInt(),
                icon.y + icon.height / 2 - (em * 0.60).roundToInt(),
                (em * if (daily) 6.5 else 4.2).roundToInt(),
                (em * 1.2).roundToInt(),
            )
            return GuildOption(icon, classify(area, box))
        }

        fun fromText(area: ImageRegion, line: Region) = GuildOption(line, classify(area, line.toRect()))

        // 电脑版以 RGB(255,204,51) 附近的字色判断。手机投屏缩放和压缩会使笔画偏暗、偏白。
        private fun classify(area: ImageRegion, box: IntRect): GuildTextColor {
            if (area.srcMat.type() != CvType.CV_8UC3 || box.width < 12 || box.height < 5 ||
                box.clampTo(area.width, area.height) != box
            ) return GuildTextColor.UNKNOWN
            val roi = MatOps.roiView(area.srcMat, box)
            val pixels = ByteArray(box.width * box.height * 3)
            try {
                if (roi.get(0, 0, pixels) != pixels.size) return GuildTextColor.UNKNOWN
            } finally {
                roi.release()
            }
            var gold = 0
            var neutral = 0
            var white = 0
            var runs = 0
            var neutralRuns = 0
            var index = 0
            val bands = IntArray(6)
            repeat(box.height) {
                var inGold = false
                var inNeutral = false
                for (x in 0 until box.width) {
                    val b = pixels[index++].toInt() and 255
                    val g = pixels[index++].toInt() and 255
                    val r = pixels[index++].toInt() and 255
                    val isGold = r >= 165 && g >= 125 && r - g in 9..85 && g - b >= 42 && r - b >= 80
                    val isNeutral = minOf(r, g, b) >= 108 && maxOf(r, g, b) - minOf(r, g, b) <= 35
                    if (isGold) {
                        gold++
                        bands[x * bands.size / box.width]++
                        if (!inGold) runs++
                    } else if (isNeutral) {
                        if (!inNeutral) neutralRuns++
                        neutral++
                        if (minOf(r, g, b) >= 205) white++
                    }
                    inNeutral = isNeutral
                    inGold = isGold
                }
            }
            val size = box.width * box.height
            // 颜色需要分布在多个字上，并形成分开的笔画。排除发光图标、纯色块和零散金色背景。
            return when {
                // 浅色背景会占据大部分像素，但不会形成大量独立笔画。
                gold * 100 >= size * 4 && gold * 2 < size && gold > white &&
                    (gold > neutral || runs > neutralRuns / 2 + box.height) &&
                    runs >= 2 * box.height && bands.count { it * 250 >= size } >= 4 -> GuildTextColor.GOLD
                white * 100 >= size * 3 -> GuildTextColor.WHITE
                neutral * 100 >= size * 5 -> GuildTextColor.GRAY
                else -> GuildTextColor.UNKNOWN
            }
        }
    }
}
