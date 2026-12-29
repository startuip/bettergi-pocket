package com.bettergi.pocket.feature.autoskip

import android.os.SystemClock
import com.bettergi.pocket.input.ActionEmitter
import com.bettergi.pocket.input.ClickAction
import com.bettergi.pocket.input.GameWindow
import com.bettergi.pocket.recognition.RecognitionAssets
import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import com.bettergi.pocket.settings.TriggerSettings
import com.bettergi.pocket.trigger.FeatureTick
import com.bettergi.pocket.trigger.TriggerFeature
import com.bettergi.pocket.trigger.screenBottomCenter
import kotlin.math.roundToInt

class AutoSkipFeature internal constructor(
    private val template: (String, ImageRegion) -> RecognitionObject,
    private val events: AutoSkipEvents?,
    private val now: () -> Long,
    private val canClick: () -> Boolean,
    private val canClaim: (Long) -> Boolean = { true },
    mainUi: (ImageRegion) -> Boolean = { false },
    private val gameWindow: () -> GameWindow = { GameWindow.GAME },
) : TriggerFeature {
    internal constructor(
        assets: RecognitionAssets,
        events: AutoSkipEvents?,
        canClick: () -> Boolean,
        canClaim: (Long) -> Boolean,
        gameWindow: () -> GameWindow,
    ) : this(
        { name, area -> assets.get(TASK_NAME, name, area) }, events, SystemClock::elapsedRealtime,
        canClick, canClaim, { it.exists(assets.get("Common", "MainPaimon", it)) }, gameWindow,
    )

    override val key: String = TASK_NAME
    private val guild = GuildRewards(template, mainUi) { events?.onAutoSkipLog(it) }
    private var session = -1L
    private var lastFrameAt = 0L
    private var nextOptionClickAtMs = 0L
    private var lastDialogueAtMs = 0L
    private var lastUncertainTalkFrame: Int? = null
    private var lastUncertainTalkAt = 0L
    private var nextExpeditionCheckAtMs = 0L
    private var guildMenuSeen = false
    private var nextHistoryRetry = 0L
    private var nextScaleRetry = 0L
    private var missedOptions = 0
    private var lastNarrationFrame: Int? = null
    private var confirmNarrationUntil = 0L
    private var nextNarrationTap = 0L
    private val input = GuildInput(now, canClick, canClaim, gameWindow) { events?.onAutoSkipLog(it) }

    override fun isEnabled(settings: TriggerSettings): Boolean =
        settings.screenShareEnabled && settings.autoSkipEnabled

    override fun onTick(tick: FeatureTick, settings: TriggerSettings, actions: ActionEmitter) {
        if (!isEnabled(settings)) return
        val content = tick.content ?: return
        val area = content.captureRectArea
        val start = now()
        val history = template("TalkHistory", area)
        val talk = area.exists(history) || (start >= nextHistoryRetry && run {
            nextHistoryRetry = start + 350L
            otherScale(area, history) != null
        })
        if (session != settings.dialogueSession || start - lastFrameAt > DIALOGUE_GAP_MS ||
            (talk && !guild.active && start - lastDialogueAtMs > DIALOGUE_GAP_MS)
        ) {
            guild.reset()
            session = settings.dialogueSession
            guildMenuSeen = false
            missedOptions = 0
            nextScaleRetry = 0L
            input.reset()
            nextOptionClickAtMs = 0L
            nextExpeditionCheckAtMs = 0L
            lastNarrationFrame = null
            confirmNarrationUntil = 0L
            nextNarrationTap = 0L
            lastUncertainTalkFrame = null
        }
        lastFrameAt = start
        if (!talk) lastUncertainTalkFrame = null
        if (input.waiting(start)) return
        if (!talk && !guild.active) {
            if (start >= nextOptionClickAtMs && start >= nextNarrationTap && content.frameIndex != lastNarrationFrame) {
                lastNarrationFrame = content.frameIndex
                advanceNarration(area, start, actions)
            }
            return
        }
        confirmNarrationUntil = 0L
        if (talk) {
            events?.onTalkHistoryMatched()
            lastDialogueAtMs = start
        }
        if (start < nextOptionClickAtMs) return

        val tap = input.tap(settings.dialogueSession, content.frameIndex, start, actions)
        if (guild.process(area, talk, settings, start, tap)) {
            // 关闭派遣页后原对话可能立刻恢复，不能把它当成新的一轮。
            if (guild.done) lastDialogueAtMs = start
            return
        }
        if (!talk || guild.done) return

        // 图标只给出选项位置。两行分别判色，灰色委托不能挡住金色派遣。
        val dailyTemplate = template("DailyRewardIcon", area)
        var daily = area.find(dailyTemplate).takeIf { it.isExist() }
        val hits = if (daily == null) area.findMulti(template("ChatIcon", area)) else emptyList()
        val top = selectTopChatIcon(hits)
        if (daily != null || top != null || start >= nextExpeditionCheckAtMs) {
            nextExpeditionCheckAtMs = start + OPTION_CLICK_COOLDOWN_MS
            val exploreTemplate = template("ExploreIcon", area)
            var expedition = area.find(exploreTemplate).takeIf { it.isExist() }
            val greeting = top != null && hits.size == 1 && top.y.toDouble() / area.height in 0.45..0.63
            // 标准尺度未命中时再复查，避免普通多选剧情每一帧都做多尺度匹配。
            if (start >= nextScaleRetry && (daily != null || expedition != null || greeting ||
                    guildMenuSeen || top == null)
            ) {
                nextScaleRetry = start + OPTION_CLICK_COOLDOWN_MS
                if (daily == null) daily = otherScale(area, dailyTemplate)
                if (expedition == null) expedition = otherScale(area, exploreTemplate)
            }
            if (daily != null || expedition != null || greeting || (guildMenuSeen && top != null)) {
                val menu = KatheryneMenu.read(
                    area, daily, expedition, guildMenuSeen,
                    checkDaily = guild.needsDaily && settings.dailyRewardEnabled,
                    checkExpedition = settings.expeditionEnabled,
                )
                if (menu != null) {
                    guildMenuSeen = true
                    if (menu.reward == null && menu.expedition == null) {
                        if (++missedOptions == 3) input.notice("正在复查凯瑟琳菜单，请保持选项可见")
                        nextOptionClickAtMs = start + 180L
                        return
                    }
                    missedOptions = 0
                    val paired = menu.reward != null && menu.expedition != null &&
                        menu.expedition.target.top > menu.reward.target.bottom
                    val choose = input.tap(settings.dialogueSession, content.frameIndex, start, actions, paired)
                    guild.choose(menu, settings, start, choose)?.let(input::notice)
                    nextOptionClickAtMs = now() + OPTION_CLICK_COOLDOWN_MS
                    return
                }
                // 问候气泡常早于其它选项淡入。短暂等候，不能因首帧缺字立即进入闲聊。
                if (greeting && ++missedOptions <= 2) {
                    nextOptionClickAtMs = start + 200L
                    return
                }
            }
        }
        // 普通剧情和快跳也需要前台保护。临时窗口下必须在两张不同的新帧上看到对话。
        val state = gameWindow()
        val verified = when (state) {
            GameWindow.UNKNOWN -> {
                if (!tick.fresh || lastUncertainTalkFrame == content.frameIndex) return
                val matched = lastUncertainTalkFrame != null && start - lastUncertainTalkAt <= GuildInput.MAX_FRAME_AGE_MS
                lastUncertainTalkFrame = content.frameIndex
                lastUncertainTalkAt = start
                matched
            }
            else -> {
                lastUncertainTalkFrame = null
                state == GameWindow.GAME
            }
        }
        if (!verified) return
        val currentSession = session
        val valid = {
            now() - start <= GuildInput.MAX_FRAME_AGE_MS && canClick() && canClaim(currentSession) &&
                gameWindow() == state
        }
        if (top == null) {
            missedOptions = 0
            if (guildMenuSeen && !guild.active) return
            if (settings.quickSkipDialogueEnabled) {
                val (x, y) = screenBottomCenter(tick.screenWidth, tick.screenHeight)
                actions.emit(ClickAction(x, y, canExecute = valid))
            }
            return
        }
        if (guildMenuSeen || now() - start > GuildInput.MAX_FRAME_AGE_MS) return
        missedOptions = 0
        val (x, y) = top.centerOnNativeCapture()
        events?.onChatIconsRecognized(hits.size, x, y)
        actions.emit(ClickAction(x, y, canExecute = valid, onDispatched = { accepted ->
            if (accepted) events?.onChatIconClicked(x, y)
        }))
        nextOptionClickAtMs = now() + OPTION_CLICK_COOLDOWN_MS
    }

    // 旁白有明确的继续提示，独立于普通台词的快速连点。沿用电脑版的 1.2 秒间隔。
    private fun advanceNarration(area: ImageRegion, start: Long, actions: ActionEmitter) {
        val confirmed = start < confirmNarrationUntil
        confirmNarrationUntil = 0L
        val target = findNarrationContinue(area) ?: return
        val currentSession = session
        fun validSession() = now() - start <= GuildInput.MAX_FRAME_AGE_MS && canClick() && canClaim(currentSession)
        if (!validSession()) return
        when (gameWindow()) {
            GameWindow.GAME -> Unit
            GameWindow.UNKNOWN -> if (!confirmed) {
                // 系统没有提供前台包名时，需要另一张新截图确认，缓存帧不能用来补证。
                confirmNarrationUntil = start + GuildInput.MAX_FRAME_AGE_MS
                return
            }
            else -> return
        }
        val valid = {
            validSession() && gameWindow().let { it == GameWindow.GAME || (it == GameWindow.UNKNOWN && confirmed) }
        }
        val (x, y) = target.centerOnNativeCapture()
        nextNarrationTap = start + NARRATION_INTERVAL_MS
        actions.emit(ClickAction(x, y, canExecute = valid, onDispatched = { accepted ->
            if (accepted) events?.onAutoSkipLog("黑屏旁白：点击继续 ($x, $y)")
        }))
    }

    // 仅改变模板尺寸，保留原搜索区域和最低匹配分数，不修改共享的识别资产。
    private fun otherScale(area: ImageRegion, original: RecognitionObject): Region? {
        val box = original.referenceBoundingBox ?: return null
        val candidate = original.clone()
        for (ratio in RETRY_SCALES) {
            val w = (box.width * ratio).roundToInt()
            val h = (box.height * ratio).roundToInt()
            candidate.referenceBoundingBox = box.copy(
                x = box.centerX - w / 2, y = box.centerY - h / 2, width = w, height = h,
            )
            val hit = area.find(candidate)
            if (hit.isExist()) return hit
        }
        return null
    }

    companion object {
        private val RETRY_SCALES = doubleArrayOf(0.88, 1.12)
        const val TASK_NAME = "AutoSkip"
        private const val OPTION_CLICK_COOLDOWN_MS = 400L
        private const val DIALOGUE_GAP_MS = 2_000L
        fun selectTopChatIcon(hits: List<Region>): Region? = hits.minByOrNull { it.y }
    }
}
