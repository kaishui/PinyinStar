package com.pinyinstar.engine

import com.pinyinstar.core.LearnerState
import com.pinyinstar.core.LessonItem
import com.pinyinstar.core.Phoneme
import com.pinyinstar.core.PhonemeType
import kotlin.math.roundToInt

/**
 * 拼音图鉴掌握度（Kotlin 移植自 Web 版 PinyinStarWeb/js/pinyin-map.js 的 units / summary 口径，PS-PinyinMap-1.0）。
 *
 * 口径：
 *  - 63 个拼音单元按 声母(INITIAL) → 韵母(FINAL) → 整体认读(WHOLE) 分区，组内保持 phonemes 原顺序，按 id 去重；
 *  - mastery ∈ [0, 5]，保留两位小数（Math.round(mastery*100)/100）；
 *  - stars = round(mastery)（0..5 颗小星）；level = mastery>=4 ? (mastery>=4.5 ? 5 : 4) : min(3, stars)；
 *  - mastered / summary.learned 的判定：mastery >= 4（3.5~3.99 亮 4 颗星但仍不算已掌握）；
 *  - pct = round(learned / total * 100)（total 为 0 时 0）；
 *  - profile 为空 / 没有 states 都按「未学」处理，不报错。
 *
 * Android 适配：Web 的 profile.states 以题项 key（拼音 id 如 ini_b）为键，Android 的 LearnerState 以
 * LessonItem.id（如 li_01_01）为键；[statsFromLearnerStates] 把 lesson_items.itemId 作为拼音 id 归并
 * （同一拼音 id 取最大 mastery、attempts 求和）。也可以直接用 [PhonemeStat] 映射调用。
 */
object PinyinMapProgress {

    const val VERSION = "PS-PinyinMap-1.0"
    const val MASTERY_THRESHOLD = 4.0

    val TYPE_ORDER: List<PhonemeType> = listOf(PhonemeType.INITIAL, PhonemeType.FINAL, PhonemeType.WHOLE)

    /** 单个拼音单元的原始统计（对应 JS profile.states[phonemeId] 的 mastery / attempts）。 */
    data class PhonemeStat(val mastery: Double = 0.0, val attempts: Int = 0)

    data class UnitItem(
        val id: String,
        val type: PhonemeType,
        val display: String,
        val calloutHanzi: String,
        val groupId: String,
        /** 0..5，两位小数。 */
        val mastery: Double,
        val practiced: Boolean,
        /** 0..5（mastery 四舍五入，用于 5 颗小星）。 */
        val stars: Int,
        /** 0..5 卡片样式等级；m4 / m5 当且仅当 mastery >= 4（与 mastered / summary.learned 一致）。 */
        val level: Int,
        /** mastery >= 4。 */
        val mastered: Boolean
    )

    data class TypeCount(val learned: Int, val total: Int)

    data class Summary(
        val learned: Int,
        val total: Int,
        val pct: Int,
        val byType: Map<PhonemeType, TypeCount>
    )

    data class LevelInfo(val stars: Int, val level: Int, val mastered: Boolean)

    /** 掌握度 → 展示等级（与 JS levelInfo 同口径）。 */
    fun levelInfo(mastery: Double): LevelInfo {
        val m = clamp(mastery, 0.0, 5.0)
        val stars = clamp(m.roundToInt().toDouble(), 0.0, 5.0).toInt()
        val level = if (m >= MASTERY_THRESHOLD) (if (m >= 4.5) 5 else 4) else minOf(3, stars)
        return LevelInfo(stars = stars, level = level, mastered = m >= MASTERY_THRESHOLD)
    }

    /**
     * 把 Android 的 LearnerState（按 LessonItem.id 存）归并成「拼音 id → PhonemeStat」。
     * 只有 itemId 恰好等于拼音 id 的 lesson_items 会被计入（与 Web 版 states[p.id] 的直接口径一致）。
     */
    fun statsFromLearnerStates(
        states: Map<String, LearnerState>,
        lessonItems: List<LessonItem>
    ): Map<String, PhonemeStat> {
        val out = LinkedHashMap<String, PhonemeStat>()
        for (item in lessonItems) {
            val state = states[item.id] ?: continue
            val prev = out[item.itemId]
            val mastery = if (state.mastery.toDouble().isFinite()) state.mastery.toDouble() else 0.0
            out[item.itemId] = if (prev == null) {
                PhonemeStat(mastery = mastery, attempts = state.attemptCount)
            } else {
                PhonemeStat(
                    mastery = maxOf(prev.mastery, mastery),
                    attempts = prev.attempts + state.attemptCount
                )
            }
        }
        return out
    }

    /** 63 个拼音单元的掌握度列表（声母 → 韵母 → 整体认读，组内保持原顺序，按 id 去重）。 */
    fun units(phonemes: List<Phoneme>, stats: Map<String, PhonemeStat> = emptyMap()): List<UnitItem> {
        if (phonemes.isEmpty()) return emptyList()
        val out = ArrayList<UnitItem>(phonemes.size)
        val seen = HashSet<String>()
        for (t in TYPE_ORDER) {
            for (p in phonemes) {
                if (p.type == t && seen.add(p.id)) out.add(makeUnit(p, stats[p.id]))
            }
        }
        // 数据以后若新增了未知分区，追加在最后，不丢单元
        for (p in phonemes) {
            if (p.type !in TYPE_ORDER && seen.add(p.id)) out.add(makeUnit(p, stats[p.id]))
        }
        return out
    }

    /** Android 适配重载：直接传 LearnerState 与 lesson_items。 */
    fun units(
        phonemes: List<Phoneme>,
        states: Map<String, LearnerState>,
        lessonItems: List<LessonItem>
    ): List<UnitItem> = units(phonemes, statsFromLearnerStates(states, lessonItems))

    /** 图鉴概览：已掌握（mastery>=4）数量 / 总数 / 百分比 / 分区统计。 */
    fun summary(phonemes: List<Phoneme>, stats: Map<String, PhonemeStat> = emptyMap()): Summary {
        val list = units(phonemes, stats)
        val learnedByType = HashMap<PhonemeType, Int>()
        val totalByType = HashMap<PhonemeType, Int>()
        var learned = 0
        for (u in list) {
            totalByType[u.type] = (totalByType[u.type] ?: 0) + 1
            if (u.mastery >= MASTERY_THRESHOLD) {
                learnedByType[u.type] = (learnedByType[u.type] ?: 0) + 1
                learned += 1
            }
        }
        val byType = LinkedHashMap<PhonemeType, TypeCount>()
        for (t in TYPE_ORDER) {
            byType[t] = TypeCount(learnedByType[t] ?: 0, totalByType[t] ?: 0)
        }
        val total = list.size
        val pct = if (total > 0) Math.round(learned * 100.0 / total).toInt() else 0
        return Summary(learned = learned, total = total, pct = pct, byType = byType)
    }

    /** Android 适配重载：直接传 LearnerState 与 lesson_items。 */
    fun summary(
        phonemes: List<Phoneme>,
        states: Map<String, LearnerState>,
        lessonItems: List<LessonItem>
    ): Summary = summary(phonemes, statsFromLearnerStates(states, lessonItems))

    private fun makeUnit(p: Phoneme, stat: PhonemeStat?): UnitItem {
        var mastery = 0.0
        var attempts = 0
        if (stat != null) {
            mastery = clamp(if (stat.mastery.isFinite()) stat.mastery else 0.0, 0.0, 5.0)
            attempts = stat.attempts
        }
        mastery = Math.round(mastery * 100.0) / 100.0
        val lv = levelInfo(mastery)
        return UnitItem(
            id = p.id,
            type = p.type,
            display = p.display,
            calloutHanzi = p.calloutHanzi,
            groupId = p.groupId,
            mastery = mastery,
            practiced = attempts > 0 || mastery > 0.0,
            stars = lv.stars,
            level = lv.level,
            mastered = lv.mastered
        )
    }

    private fun clamp(v: Double, lo: Double, hi: Double): Double = when {
        v < lo -> lo
        v > hi -> hi
        else -> v
    }
}
