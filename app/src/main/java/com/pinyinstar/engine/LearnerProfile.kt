package com.pinyinstar.engine

import com.pinyinstar.core.LearnerState

/**
 * 复习队列条目（与 Web 版 review-queue.js 的 profile.reviewQueue[itemKey] 同构）：
 *   { stage: 0|1|2, dueAt, addedAt, lastAt, wrong }
 *
 * stage 表示「已经连续答对、通过了几档间隔」：0=第一档(1 天)、1=第二档(3 天)、2=第三档(7 天)；
 * 再答对一次（stage 变成 3）即认为已巩固，从队列移出。答错则 stage 回退到 0、wrong+1，1 天后再复习。
 */
data class ReviewEntry(
    val stage: Int = 0,
    val dueAt: Long = NO_DUE,
    val addedAt: Long = 0L,
    val lastAt: Long = 0L,
    val wrong: Int = 0
) {
    companion object {
        /** dueAt 缺失 / 损坏时的哨兵值：与 JS dueAtOf 返回 null 等价（该项不参与到期与统计）。 */
        const val NO_DUE: Long = Long.MIN_VALUE
    }
}

/**
 * 学习节奏数据（与 Web 版 habit.js 的 profile.habit 同构）：
 *   days    = ['YYYY-MM-DD', ...]（有练习的日期，唯一、升序）
 *   counts  = { 'YYYY-MM-DD': n }（当日答题数）
 *   learned = { 'YYYY-MM-DD': { itemKey: true } }（当日答对过的不同题项）
 *   lastAt  = 最近一次作答时间戳
 */
data class HabitData(
    val days: List<String> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
    val learned: Map<String, Map<String, Boolean>> = emptyMap(),
    val lastAt: Long = 0L
)

/**
 * 本机学习档案（Android 侧对 Web 版 profile 的最小对应物，不可变，便于 Compose 状态与纯函数测试）。
 *
 * 与 Web 版的差异：Web 的 profile.states 以 itemKey（如 syl_ba1）为键，Android 的 [LearnerState]
 * 沿用既有口径以 LessonItem.id（如 li_01_01）为键；reviewQueue 与 habit 的键统一用题项的 itemId
 * （ini_b / syl_ba1 / hz_八_ba1 / 词 id），与 Web 版 itemKey 完全一致。
 */
data class LearnerProfile(
    val states: Map<String, LearnerState> = emptyMap(),
    val reviewQueue: Map<String, ReviewEntry> = emptyMap(),
    val habit: HabitData = HabitData(),
    /** 家长设置的每日时长限制（分钟）；null 表示未设置（取默认 20）；0 表示不限制。 */
    val parentLimitMin: Int? = null
)
