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
    private var captureGeneration = -1L
    @Volatile private var nextQuickLog = 0L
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
    private var lastPromptFrame: Int? = null
    private var lastCloseFrame: Int? = null
    private var confirmPromptUntil = 0L
    private var previousSpokenLine = false
    private var nextPromptTap = 0L
    private var nextNarrationTap = 0L
    private val input = GuildInput(now, canClick, canClaim, gameWindow) { events?.onAutoSkipLog(it) }

    override fun isEnabled(settings: TriggerSettings): Boolean =
        settings.screenShareEnabled && settings.autoSkipEnabled

    override fun onTick(tick: FeatureTick, settings: TriggerSettings, actions: ActionEmitter) {
        if (!isEnabled(settings)) return
        val content = tick.content ?: return
        val area = content.captureRectArea
        val start = now()
        val newCapture = captureGeneration != tick.generation || session != settings.dialogueSession
        if (newCapture) {
            captureGeneration = tick.generation
            nextHistoryRetry = 0L
            nextQuickLog = 0L
        }
        val history = template("TalkHistory", area)
        val talk = area.exists(history) ||
            (start >= nextHistoryRetry && otherScale(area, history, HISTORY_SCALES) != null)
        // 命中后下一张新帧仍需按相同尺度复核。只对连续未匹配的画面降频。
        if (talk) nextHistoryRetry = 0L else if (start >= nextHistoryRetry) nextHistoryRetry = start + 350L
        if (talk && tick.fresh) tick.gameRecognized = true
        // 再次派遣的过场可能超过普通对话的 2 秒间隔。先接收本会话的手势回执，
        // 仅让有独立超时和页面校验的退出步骤跨过这段空白。
        val waiting = !newCapture && input.waiting(start)
        if (newCapture || (!guild.closing && start - lastFrameAt > DIALOGUE_GAP_MS) ||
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
            lastPromptFrame = null
            confirmPromptUntil = 0L
            nextPromptTap = 0L
            nextNarrationTap = 0L
            lastUncertainTalkFrame = null
        }
        lastFrameAt = start
        if (!talk) lastUncertainTalkFrame = null
        if (waiting) return
        if (guild.closing) {
            val window = gameWindow()
            if (window == GameWindow.OTHER || window == GameWindow.DISCONNECTED) {
                input.reset()
                guild.reset()
                return
            }
            if (!tick.fresh || lastCloseFrame == content.frameIndex) return
            lastCloseFrame = content.frameIndex
        } else {
            lastCloseFrame = null
        }
        if (!talk && !guild.active) {
            if (tick.fresh && start >= nextOptionClickAtMs && start >= nextPromptTap && content.frameIndex != lastPromptFrame) {
                lastPromptFrame = content.frameIndex
                advancePrompt(tick, area, start, actions, settings.quickSkipDialogueEnabled && !guildMenuSeen)
            }
            return
        }
        confirmPromptUntil = 0L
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
                if (daily == null) daily = otherScale(area, dailyTemplate, RETRY_SCALES)
                if (expedition == null) expedition = otherScale(area, exploreTemplate, RETRY_SCALES)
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
        fun validSession() = now() - start <= GuildInput.MAX_FRAME_AGE_MS && canClick() && canClaim(currentSession)
        val valid = { validSession() && gameWindow() == state }
        if (top == null) {
            missedOptions = 0
            if (guildMenuSeen && !guild.active) return
            if (settings.quickSkipDialogueEnabled && validSession()) {
                val (x, y) = screenBottomCenter(tick.screenWidth, tick.screenHeight)
                actions.emit(ClickAction(x, y, canExecute = valid, onDispatched = { accepted ->
                    if (accepted && start >= nextQuickLog) {
                        nextQuickLog = start + 3_000L
                        events?.onAutoSkipLog("对话台词：点击继续 ($x, $y)")
                    }
                }))
                tick.quickSkipRequested = tick.fresh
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

    // 仅连续的台词菱形缩短间隔。切换到黑屏旁白时仍等待 1.2 秒，两类提示不能互相补证。
    private fun advancePrompt(tick: FeatureTick, area: ImageRegion, start: Long, actions: ActionEmitter, quick: Boolean) {
        val until = confirmPromptUntil
        confirmPromptUntil = 0L
        val narration = findNarrationContinue(area)
        val spoken = narration == null
        if (!spoken && start < nextNarrationTap) return
        val target = narration ?: (if (quick) findDialogueContinue(area) else null) ?: return
        tick.gameRecognized = true
        val confirmed = start < until && spoken == previousSpokenLine
        previousSpokenLine = spoken
        val currentSession = session
        fun validSession() = now() - start <= GuildInput.MAX_FRAME_AGE_MS && canClick() && canClaim(currentSession)
        if (!validSession()) return
        when (gameWindow()) {
            GameWindow.GAME -> Unit
            GameWindow.UNKNOWN -> if (!confirmed) {
                // 系统没有提供前台包名时，需要另一张新截图确认，缓存帧不能用来补证。
                confirmPromptUntil = start + GuildInput.MAX_FRAME_AGE_MS
                return
            }
            else -> return
        }
        val valid = {
            validSession() && gameWindow().let { it == GameWindow.GAME || (it == GameWindow.UNKNOWN && confirmed) }
        }
        val (x, y) = target.centerOnNativeCapture()
        nextNarrationTap = start + NARRATION_INTERVAL_MS
        nextPromptTap = if (spoken) start + DIALOGUE_PROMPT_INTERVAL_MS else nextNarrationTap
        actions.emit(ClickAction(x, y, canExecute = valid, onDispatched = { accepted ->
            if (accepted) {
                val kind = if (spoken) "对话菱形" else "黑屏旁白"
                events?.onAutoSkipLog("$kind：点击继续 ($x, $y)")
            }
        }))
    }

    companion object {
        private val RETRY_SCALES = doubleArrayOf(0.88, 1.12)
        const val TASK_NAME = "AutoSkip"
        private const val OPTION_CLICK_COOLDOWN_MS = 400L
        private const val DIALOGUE_PROMPT_INTERVAL_MS = 1_050L
        private const val DIALOGUE_GAP_MS = 2_000L
        fun selectTopChatIcon(hits: List<Region>): Region? = hits.minByOrNull { it.y }
    }
}
