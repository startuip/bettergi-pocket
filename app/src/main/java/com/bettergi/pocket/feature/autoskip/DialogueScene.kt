package com.bettergi.pocket.feature.autoskip

import com.bettergi.pocket.recognition.CaptureContent
import com.bettergi.pocket.recognition.RecognitionAssets
import com.bettergi.pocket.recognition.RecognitionObject
import com.bettergi.pocket.recognition.area.ImageRegion
import com.bettergi.pocket.recognition.area.Region
import kotlin.math.roundToInt

fun isDialogueScene(content: CaptureContent, assets: RecognitionAssets): Boolean =
    hasTalkHistory(content, assets) || findNarrationContinue(content.captureRectArea) != null ||
        findDialogueContinue(content.captureRectArea) != null

internal fun hasTalkHistory(content: CaptureContent, assets: RecognitionAssets): Boolean {
    val talkHistory = assets.get(AutoSkipFeature.TASK_NAME, "TalkHistory", content.captureRectArea)
    return content.find(talkHistory).isExist() || otherScale(content.captureRectArea, talkHistory, HISTORY_SCALES) != null
}

internal val HISTORY_SCALES = doubleArrayOf(0.94, 1.06, 0.88, 1.12)

// 仅改变模板尺寸，保留原搜索区域和最低匹配分数，不修改共享的识别资产。
internal fun otherScale(area: ImageRegion, original: RecognitionObject, scales: DoubleArray): Region? {
    val box = original.referenceBoundingBox ?: return null
    val candidate = original.clone()
    for (ratio in scales) {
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
