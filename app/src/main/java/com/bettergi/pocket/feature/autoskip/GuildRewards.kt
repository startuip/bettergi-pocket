package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import com.bettergi.pocket.settings.TriggerSettings

internal typealias GuildTap = (Region, String, () -> Unit) -> Unit

/** 只从凯瑟琳菜单启动。对话历史在领奖弹窗和派遣页会消失，不能据此结束本轮。 */
internal class GuildRewards(
    private val template: (String, ImageRegion) -> RecognitionObject,
    private val mainUi: (ImageRegion) -> Boolean,
    private val log: (String) -> Unit,
) {
    private enum class Step { MENU, DAILY, AFTER_DAILY, REOPENED, COLLECT, RESULT, CLOSE, DONE }
    private var step = Step.MENU
    private var nextScan = 0L
    private var deadline = 0L
    private var menuReadyAt = 0L
    private var dailyConfirmed = false
    private var expeditionPending = false

    val active get() = step != Step.MENU && step != Step.DONE
    val needsDaily get() = step == Step.MENU
    val done get() = step == Step.DONE

    fun reset() {
        step = Step.MENU
        dailyConfirmed = false
        expeditionPending = false
        nextScan = 0
    }

    private fun move(to: Step, now: Long, delay: Long = 750L) {
        step = to
        nextScan = now + delay
        deadline = now + when (to) {
            Step.DAILY -> 20_000L
            Step.CLOSE -> 4_000L
            else -> 12_000L
        }
    }

    /** 返回需要在菜单停留时显示的原因。点击失败由派发端报告，不能误报为没有奖励。 */
    fun choose(menu: KatheryneMenu, settings: TriggerSettings, now: Long, tap: GuildTap): String? {
        val daily = menu.reward?.takeIf { needsDaily && settings.dailyRewardEnabled && it.available }
        val explore = menu.expedition?.takeIf { settings.expeditionEnabled && it.available }
        if (daily != null) {
            val alsoExplore = explore != null
            tap(daily.target, "${menu.description}，点击领取每日委托奖励") {
                expeditionPending = alsoExplore
                move(Step.DAILY, now)
                menuReadyAt = now + 2_000L
            }
        } else if (explore != null) {
            tap(explore.target, "${menu.description}，打开探索派遣") { move(Step.COLLECT, now) }
        } else {
            val reason = when {
                menu.reward?.available == true && !settings.dailyRewardEnabled -> "每日委托领奖开关已关闭"
                menu.expedition?.available == true && !settings.expeditionEnabled -> "派遣领奖开关已关闭"
                else -> "没有可点的金字选项"
            }
            return "${menu.description}，$reason"
        }
        return null
    }

    /** true 表示此帧归领奖流程处理，禁止再发普通剧情或快跳手势。 */
    fun process(area: ImageRegion, talk: Boolean, settings: TriggerSettings, now: Long, tap: GuildTap): Boolean {
        if (!active) return false
        if (now >= deadline) {
            if (step != Step.CLOSE) log("本轮领奖等待超时，已停止自动操作")
            step = Step.DONE
            return true
        }
        if (now < nextScan) return true
        nextScan = now + 400L
        when (step) {
            Step.DAILY, Step.AFTER_DAILY -> {
                // 奖励层下可能仍然看得见派蒙，必须先处理弹窗。
                if (step == Step.DAILY && dailyPopup(area, now, tap)) return true
                if (!talk && mainUi(area)) {
                    if (!expeditionPending) {
                        step = Step.DONE
                        return true
                    }
                    // 每日奖励可能结束对话。只在主界面右侧找到唯一的同名交互按钮时重开一次。
                    val npc = area.guildText(52, 26, 94, 80).singleOrNull { it.text == "凯瑟琳" }
                    if (npc != null) tap(npc, "再次与凯瑟琳对话") { move(Step.REOPENED, now) }
                    return true
                }
                // 旧菜单在过渡动画中仍可能可见，稍候再选派遣。
                if (step == Step.DAILY && now < menuReadyAt) return true
                return !talk
            }
            Step.REOPENED -> return !talk
            Step.COLLECT -> {
                val collect = area.find(template("ExpeditionCollect", area)).takeIf { it.isExist() }
                    ?: area.guildText(0, 65, 100, 100).singleOrNull {
                        it.text in setOf("全部领取", "一键领取", "领取全部", "全部收取")
                    }
                if (collect != null) tap(collect, "探索派遣：全部领取") { move(Step.RESULT, now, 1_000L) }
            }
            Step.RESULT -> {
                val repeat = area.find(template("Redispatch", area)).takeIf { it.isExist() }
                val lines = area.guildText(12, 9, 88, 98)
                if (lines.hasCost()) return true
                val again = repeat ?: lines.singleOrNull {
                    it.top > area.height / 2 && it.text in setOf("再次派遣", "重新派遣")
                }
                if (settings.redispatchEnabled) {
                    if (again != null) tap(again, "探索派遣：再次派遣") { move(Step.CLOSE, now, 1_100L) }
                } else if (again != null || lines.hasRewardTitle()) {
                    val ok = lines.confirmButton(area) ?: lines.dismissHint()
                    if (ok != null) tap(ok, "关闭探索派遣奖励") { move(Step.CLOSE, now) }
                }
            }
            Step.CLOSE -> {
                if (talk || mainUi(area)) {
                    step = Step.DONE
                } else {
                    val close = area.find(template("ExpeditionClose", area))
                    if (close.isExist()) tap(close, "退出探索派遣") { step = Step.DONE }
                }
            }
            else -> return false
        }
        return true
    }

    private fun dailyPopup(area: ImageRegion, now: Long, tap: GuildTap): Boolean {
        val lines = area.guildText(16, 9, 84, 97)
        if (lines.hasCost()) return true
        val confirm = lines.confirmButton(area)
        val title = lines.hasRewardTitle()
        if (confirm != null && !title) {
            // “确定”本身不足以授权点击，要求弹窗正文中出现委托提示，排除背景选项和悬浮日志。
            val dailyHint = lines.any {
                it.top > area.height / 5 && it.bottom < confirm.top && it.left < area.width / 2 &&
                    ("每日委托" in it.text || "委托奖励" in it.text || "委托任务" in it.text)
            }
            if (!dailyConfirmed && dailyHint) tap(confirm, "确认领取每日委托奖励") {
                dailyConfirmed = true
                nextScan = now + 800L
            }
            return true
        }
        val hint = lines.dismissHint()
        if (!title && !area.exists(template("Primogem", area))) return false
        val blank = hint ?: confirm ?: area.derive(area.width / 2, area.height * 5 / 6, 1, 1)
        tap(blank, "关闭每日委托奖励") {
            move(if (expeditionPending) Step.AFTER_DAILY else Step.DONE, now)
        }
        return true
    }

    private fun List<Region>.hasCost() = any { line ->
        listOf("消耗", "购买", "支付", "兑换", "花费", "树脂", "创世结晶").any { it in line.text }
    }

    private fun List<Region>.hasRewardTitle() = any {
        it.text in setOf("获得奖励", "获得物品", "获得道具", "获得以下物品", "获得如下物品")
    }

    private fun List<Region>.confirmButton(area: ImageRegion) = singleOrNull {
        it.top > area.height / 2 && it.text in setOf("确认", "确定", "领取")
    }

    private fun List<Region>.dismissHint() = singleOrNull {
        it.text.startsWith("点击") && "空白" in it.text
    }
}
