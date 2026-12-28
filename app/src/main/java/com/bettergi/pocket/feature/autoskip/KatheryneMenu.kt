package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.IntRect
import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import kotlin.math.abs

/** 在截图识别坐标中裁剪。返回的文本行仍保留到原生点击坐标的转换链。 */
internal fun ImageRegion.guildText(left: Int, top: Int, right: Int, bottom: Int): List<Region> {
    val box = IntRect(width * left / 100, height * top / 100, width * (right - left) / 100,
        height * (bottom - top) / 100)
    return findMulti(RecognitionObject.ocr(box)).onEach { line ->
        line.text = line.text.filter(Char::isLetterOrDigit)
            .replace('領', '领').replace('託', '托').replace('獎', '奖').replace('勵', '励')
            .replace('險', '险').replace('階', '阶').replace('凱', '凯').replace('獲', '获')
            .replace('確', '确').replace('認', '认').replace('關', '关').replace('閉', '闭')
            .replace('點', '点').replace('擊', '击').replace('鍵', '键').replace('購', '购')
            .replace('換', '换').replace('樹', '树').replace('製', '制').replace('費', '费')
    }
}

/** 即使没有金字也保留已识别的菜单，防止自动剧情退回点击问候气泡。 */
internal data class KatheryneMenu(val reward: GuildOption?, val expedition: GuildOption?) {
    val description: String
        get() = "每日委托${reward?.color?.label ?: "未识别"}，探索派遣${expedition?.color?.label ?: "未识别"}"

    companion object {
        // ML Kit 有时把同一按钮拆成多个短词。只合并同高、相邻、从左到右的文字框。
        private fun menuLines(area: ImageRegion): List<Region> {
            val words = area.guildText(58, 8, 96, 72).filter { it.text.isNotBlank() }
                .sortedWith(compareBy({ it.toRect().centerY }, { it.left }))
            val rows = mutableListOf<Region>()
            for (word in words) {
                val prev = rows.lastOrNull()
                if (prev == null || abs(prev.toRect().centerY - word.toRect().centerY) >
                    minOf(prev.height, word.height) / 2
                ) {
                    rows.add(word)
                    continue
                }
                val (left, right) = if (prev.left < word.left) prev to word else word to prev
                if (right.left - left.right !in -2..maxOf(left.height, right.height)) {
                    rows.add(word)
                    continue
                }
                val top = minOf(left.top, right.top)
                rows[rows.lastIndex] = area.derive(left.left, top, right.right - left.left,
                    maxOf(left.bottom, right.bottom) - top).apply { text = left.text + right.text }
            }
            return rows
        }

        fun read(
            area: ImageRegion, dailyIcon: Region?, expeditionIcon: Region?, knownGuild: Boolean,
            checkDaily: Boolean, checkExpedition: Boolean,
        ): KatheryneMenu? {
            val daily = dailyIcon?.let { GuildOption.fromIcon(area, it, daily = true) }
            val explore = expeditionIcon?.let { GuildOption.fromIcon(area, it, daily = false) }
            val useOcr = (daily == null && explore == null) ||
                (checkDaily && (daily == null || daily.color == GuildTextColor.UNKNOWN)) ||
                (checkExpedition && (explore == null || explore.color == GuildTextColor.UNKNOWN))
            if (!useOcr) return KatheryneMenu(daily, explore)

            val lines = menuLines(area)
            val rewards = lines.filter {
                it.text.endsWith("领取每日委托奖励") || it.text == "每日委托奖励" ||
                    it.text == "领取每日委托" || it.text == "每日委托"
            }
            val expeditions = lines.filter {
                it.text.endsWith("探索派遣") && it.text.length <= 5
            }
            if (daily == null && explore == null && rewards.isEmpty() && expeditions.isEmpty() &&
                !knownGuild && lines.none { "冒险等阶" in it.text || "你好凯瑟琳" in it.text }
            ) return null

            fun resolve(icon: GuildOption?, matches: List<Region>): GuildOption? {
                if (icon != null && icon.color != GuildTextColor.UNKNOWN) return icon
                val line = matches.singleOrNull() ?: return icon
                // 同名文字只有在图标同一行才能补充颜色，不能借用相邻选项的金色。
                if (icon != null && abs(line.toRect().centerY - icon.target.toRect().centerY) >
                    icon.target.height / 2
                ) return icon
                return GuildOption.fromText(area, line)
            }
            return KatheryneMenu(resolve(daily, rewards), resolve(explore, expeditions))
        }
    }
}
