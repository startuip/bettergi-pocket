package com.bettergi.pocket.overlay

/** 在主线程合并日志更新。用户滚动期间保留原来的文本快照。 */
internal class LogFollowState {
    var touching = false
    var atBottom = true
    private var dirty = true

    val following get() = atBottom && !touching
    val needsRender get() = dirty && following

    fun changed() { dirty = true }
    fun rendered() { dirty = false }

    fun reset() {
        touching = false
        atBottom = true
        dirty = true
    }
}
