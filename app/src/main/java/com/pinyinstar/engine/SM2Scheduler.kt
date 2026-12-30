package com.pinyinstar.engine

import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.LearnerState
import com.pinyinstar.core.Thresholds
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 标准 SM-2 间隔重复调度器（纯 Kotlin，无 Android 依赖）。
 *
 * 规则摘要：
 * - 由 Judgement 映射质量分 q∈[0,5]；q<3 视为一次失败，重置重复间隔并保留错音标签；
 * - 难度系数 EF' = EF + (0.1 - (5-q) * (0.08 + (5-q) * 0.02))，下限 1.3；
 * - 间隔序列 I(1)=1 天、I(2)=6 天、I(n)=round(I(n-1) * EF)；
 * - 低置信度（judgement.needReview）不进入 SM-2 质量评分，不惩罚 mastery / EF / 间隔，
 *   仅安排短时复听并合并 LOW_CONFIDENCE 标签。
 */
class SM2Scheduler(
    private val defaultEaseFactor: Double = 2.5,
    private val minEaseFactor: Double = 1.3,
    private val maxErrorTags: Int = 6,
    private val decayEverySuccesses: Int = 2
) {

    companion object {
        const val DAY_MILLIS: Long = 86_400_000L
        const val LOW_CONFIDENCE_RECHECK_MILLIS: Long = 60_000L

        /** 参与错音加权与衰减的已知标签（与 CoreContracts.ErrorTags 对齐）。 */
        val KNOWN_TAGS: Set<String> = setOf(
            ErrorTags.TONE_ERROR,
            ErrorTags.INITIAL_CONFUSION,
            ErrorTags.FINAL_CONFUSION,
            ErrorTags.RETROFLEX,
            ErrorTags.FRONT_BACK_NASAL,
            ErrorTags.U_VS_U,
            ErrorTags.STROKE_ORDER,
            ErrorTags.LOW_CONFIDENCE
        )
    }

    /** 将判分结果映射为 SM-2 质量分 0..5；低置信度返回 -1 表示不评分。 */
    fun qualityFor(judgement: Judgement): Int {
        if (judgement.needReview) return -1
        val base = if (judgement.passed) {
            when {
                judgement.score >= 95 -> 5
                judgement.score >= 90 -> 4
                else -> 3 // Thresholds.PASS_SCORE = 80
            }
        } else {
            when {
                judgement.score >= 70 -> 2
                judgement.score >= 40 -> 1
                else -> 0
            }
        }
        val toneBad = judgement.toneScore != null && judgement.toneScore!! < Thresholds.TONE_FAIL
        val phoneBad = judgement.phoneScore != null && judgement.phoneScore!! < Thresholds.PHONE_FAIL
        val penalty = (if (toneBad) 1 else 0) + (if (phoneBad) 1 else 0)
        return (base - penalty).coerceIn(0, 5)
    }

    /** 标准 SM-2 难度系数更新公式，保证不低于 minEaseFactor。 */
    fun easeFactorAfter(current: Double, quality: Int): Double {
        val q = quality.coerceIn(0, 5)
        val ef = current + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
        return max(minEaseFactor, ef)
    }

    /**
     * 依据一次作答结果推进学习者状态。
     *
     * @param state 该题当前掌握状态
     * @param judgement 聚合判分
     * @param latencyMs 本次作答耗时（毫秒）
     * @param nowMillis 当前时间戳（毫秒），可注入以获得可测的固定时钟
     */
    fun update(
        state: LearnerState,
        judgement: Judgement,
        latencyMs: Long = 0L,
        nowMillis: Long = System.currentTimeMillis()
    ): LearnerState {
        val itemId = judgement.itemId.ifBlank { state.itemId }
        val attempts = state.attemptCount + 1
        val safeLatency = latencyMs.coerceAtLeast(0L)
        val avgLatency = if (state.attemptCount <= 0) {
            safeLatency
        } else {
            (state.avgLatencyMs * state.attemptCount + safeLatency) / attempts
        }
        val mergedTags = mergeTags(state.errorTags, judgement.errorTags)

        val common = state.copy(
            itemId = itemId,
            easeFactor = if (state.easeFactor <= 0.0) defaultEaseFactor else state.easeFactor,
            lastToneScore = judgement.toneScore ?: state.lastToneScore,
            lastPhoneScore = judgement.phoneScore ?: state.lastPhoneScore,
            errorTags = mergedTags,
            attemptCount = attempts,
            avgLatencyMs = avgLatency
        )

        // 低置信度：仅安排短时复听，绝不惩罚 mastery / EF / 间隔。
        if (judgement.needReview) {
            val recheckAt = nowMillis + LOW_CONFIDENCE_RECHECK_MILLIS
            return common.copy(
                nextReviewAt = if (state.nextReviewAt in (nowMillis + 1L) until recheckAt) state.nextReviewAt else recheckAt,
                errorTags = ensureTag(mergedTags, ErrorTags.LOW_CONFIDENCE)
            )
        }

        val q = qualityFor(judgement)
        val ease = easeFactorAfter(common.easeFactor, q)
        val failed = q < 3

        val mastery: Int
        val intervalDays: Int
        if (failed) {
            // 答错重置间隔与重复计数，但完整保留既有错音标签（并合并本次新标签）。
            mastery = 0
            intervalDays = 0
        } else {
            mastery = (state.mastery + 1).coerceIn(1, 5)
            intervalDays = when {
                state.intervalDays <= 0 -> 1
                state.intervalDays == 1 -> 6
                else -> max(2, (state.intervalDays * ease).roundToInt())
            }
        }
        val nextReviewAt = if (intervalDays == 0) nowMillis else nowMillis + intervalDays * DAY_MILLIS

        // 成功且本次无新错音时按固定节奏衰减最旧的旧标签，避免错误标签永久粘滞。
        val finalTags = if (!failed && judgement.errorTags.isEmpty() && attempts % decayEverySuccesses == 0) {
            if (mergedTags.isNotEmpty()) mergedTags.drop(1) else emptyList()
        } else {
            mergedTags
        }

        return common.copy(
            mastery = mastery,
            easeFactor = ease,
            intervalDays = intervalDays,
            nextReviewAt = nextReviewAt,
            errorTags = finalTags
        )
    }

    /** 别名：语义化调用入口。 */
    fun schedule(
        state: LearnerState,
        judgement: Judgement,
        latencyMs: Long = 0L,
        nowMillis: Long = System.currentTimeMillis()
    ): LearnerState = update(state, judgement, latencyMs, nowMillis)

    fun isDue(state: LearnerState, nowMillis: Long = System.currentTimeMillis()): Boolean =
        state.nextReviewAt <= nowMillis

    private fun mergeTags(existing: List<String>, incoming: List<String>): List<String> {
        val result = ArrayList<String>(existing.size + incoming.size)
        for (tag in existing + incoming) {
            if (tag.isNotBlank() && tag !in result) result.add(tag)
            if (result.size >= maxErrorTags) break
        }
        return result.toList()
    }

    private fun ensureTag(tags: List<String>, tag: String): List<String> =
        if (tag in tags) tags else (tags + tag).take(maxErrorTags)
}
