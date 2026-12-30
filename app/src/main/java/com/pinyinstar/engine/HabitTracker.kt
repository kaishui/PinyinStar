package com.pinyinstar.engine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * 学习节奏（Kotlin 移植自 Web 版 PinyinStarWeb/js/habit.js，PS-Habit-1.0）：
 * 连胜火焰、每日目标、家长时长限制、休息提醒、本周报告。纯本机计算，不依赖 Android 框架。
 *
 * 数据约定见 [HabitData] 与 [LearnerProfile.parentLimitMin]：
 *  - 日期一律按本地时区取 'YYYY-MM-DD'（java.time，跨月 / 跨年 / 闰年全部用日期运算处理）；
 *  - 每日目标 [DAILY_GOAL] = 3（今天答对过的不同题项数）；
 *  - 时长限制默认 [DEFAULT_LIMIT] = 20 分钟，0 = 不限制，上限 [MAX_LIMIT] = 120 分钟。
 *
 * 所有函数均为纯函数：不修改入参，返回新档案 / 结果值。
 */
object HabitTracker {

    const val DAILY_GOAL = 3
    const val DEFAULT_LIMIT = 20
    const val MAX_LIMIT = 120
    const val MINUTE_MS: Long = 60_000L

    /** 错因标签中文名：前半为 JS app.js 的 TAG_LABEL（与 Web 版逐字一致），后半为 Android ErrorTags 对齐项。 */
    private val TAG_LABEL: Map<String, String> = mapOf(
        "TONE" to "声调",
        "CONFUSION" to "易混声母 / 韵母",
        "BLEND" to "拼读",
        "HANZI" to "认字",
        "STROKE" to "笔顺",
        "FOLLOW" to "跟读",
        "PRON" to "发音",
        // Android ErrorTags（com.pinyinstar.core.ErrorTags）→ 与上面同口径的中文名
        "TONE_ERROR" to "声调",
        "INITIAL_CONFUSION" to "易混声母 / 韵母",
        "FINAL_CONFUSION" to "易混声母 / 韵母",
        "RETROFLEX" to "易混声母 / 韵母",
        "FRONT_BACK_NASAL" to "易混声母 / 韵母",
        "U_VS_Ü" to "易混声母 / 韵母",
        "STROKE_ORDER" to "笔顺",
        "LOW_CONFIDENCE" to "跟读"
    )

    /** 本周报告不足 3 条时的鼓励语（与 JS FILLERS 逐字一致，按顺序补足）。 */
    private val FILLERS: List<String> = listOf(
        "坚持每天练一小会儿，比一次练很久更有用哦～",
        "读一读、拼一拼，把今天学会的读给爸爸妈妈听吧～",
        "每天学会 3 个拼音小本领，坚持一周就能看到进步～"
    )

    /** 家长中心时长选项（与 JS parentLimitOptions 一致，每次返回新列表）。 */
    data class LimitOption(val minutes: Int, val label: String)

    /** [noteAnswer] 的返回值：{ streak, todayLearned, goal }。 */
    data class NoteResult(
        val profile: LearnerProfile,
        val streak: Int,
        val todayLearned: Int,
        val goal: Int = DAILY_GOAL
    )

    /** [setLimit] 的返回值：新档案 + 写回后的分钟数。 */
    data class LimitResult(val profile: LearnerProfile, val minutes: Int)

    data class WeakTag(val tag: String, val count: Int)

    /**
     * 本周报告的外部输入（对应 JS store.buildReport(profile) 的子集）：
     *  - [pronCount] / [pronAvgScore]：跟读评分累计口径（Android 暂无累计跟读统计时保持 0，则不输出该行）
     *  - [weakTags]：最常错类型（按次数降序，如 ErrorTags 原始 tag）
     *  - [practiced] / [masteryPct]：已练题项数与平均掌握度（用于补一条「平均掌握度」）
     */
    data class WeeklyReportInput(
        val pronCount: Int = 0,
        val pronAvgScore: Double = 0.0,
        val weakTags: List<WeakTag> = emptyList(),
        val practiced: Int = 0,
        val masteryPct: Double? = null
    )

    data class WeeklySummary(
        val activeDays: Int,
        val attempts: Int,
        val learnedCount: Int,
        val weekStart: String,
        val lines: List<String>,
        val text: String
    )

    // ---------------- 日期 ----------------

    private fun zone(): ZoneId = ZoneId.systemDefault()

    private fun keyOf(date: LocalDate): String =
        String.format(Locale.ROOT, "%04d-%02d-%02d", date.year, date.monthValue, date.dayOfMonth)

    private fun dateOf(now: Long): LocalDate = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate()

    /** 本地时区的日期 key：'YYYY-MM-DD'。 */
    fun todayDateKey(now: Long = System.currentTimeMillis()): String = keyOf(dateOf(now))

    /** 相对 now 偏移 offsetDays 天的本地日期 key（自动处理跨月 / 跨年 / 闰年）。 */
    fun shiftDateKey(now: Long, offsetDays: Int): String = keyOf(dateOf(now).plusDays(offsetDays.toLong()))

    /** 本周一的日期 key（周一为一周的开始；周日归属上一周）。 */
    fun weekStartKey(now: Long = System.currentTimeMillis()): String =
        keyOf(dateOf(now).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)))

    // ---------------- 连胜 / 每日目标 ----------------

    /**
     * 连续学习天数（连胜火焰）：
     *  - 今天有练习：从今天往回数；
     *  - 今天还没练、但昨天练过：连胜未断，从昨天往回数；
     *  - 否则（昨天也没练 / 没有任何记录）：0。
     * 逐日 key 由日期运算推出，跨月 / 跨年 / 闰年都正确；days 里有重复也不会多算。
     */
    fun streak(profile: LearnerProfile, now: Long = System.currentTimeMillis()): Int {
        val have = HashSet<String>()
        for (d in profile.habit.days) {
            if (d.isNotEmpty()) have.add(d)
        }
        var offset = 0
        if (todayDateKey(now) !in have) {
            if (shiftDateKey(now, -1) !in have) return 0
            offset = -1
        }
        var n = 0
        while (shiftDateKey(now, offset) in have) {
            n += 1
            offset -= 1
        }
        return n
    }

    /** 今天学会的不同题项数（去重）。 */
    fun todayLearned(profile: LearnerProfile, now: Long = System.currentTimeMillis()): Int {
        val map = profile.habit.learned[todayDateKey(now)] ?: return 0
        return map.values.count { it }
    }

    /** 今天答题数。 */
    fun todayCount(profile: LearnerProfile, now: Long = System.currentTimeMillis()): Int =
        profile.habit.counts[todayDateKey(now)] ?: 0

    /**
     * 记录一次作答（答题即调用）：
     *  - counts[今天] += 1（无论对错）
     *  - correct 且 key 非空时 learned[今天][key] = true（学会的题项，按天去重）
     *  - 今天加入 days（去重并保持升序）
     *  - lastAt = now
     * 返回 { streak, todayLearned, goal }，方便首页火焰 / 进度条直接刷新。
     */
    fun noteAnswer(
        profile: LearnerProfile,
        key: String?,
        correct: Boolean,
        now: Long = System.currentTimeMillis()
    ): NoteResult {
        val h = profile.habit
        val date = todayDateKey(now)

        val counts = h.counts + (date to ((h.counts[date] ?: 0) + 1))
        val learned = if (correct && !key.isNullOrEmpty()) {
            val dayMap = (h.learned[date] ?: emptyMap()) + (key to true)
            h.learned + (date to dayMap)
        } else {
            h.learned
        }
        val days = if (date in h.days) h.days else (h.days + date).sorted()

        val updated = profile.copy(
            habit = HabitData(days = days, counts = counts, learned = learned, lastAt = now)
        )
        return NoteResult(
            profile = updated,
            streak = streak(updated, now),
            todayLearned = todayLearned(updated, now)
        )
    }

    // ---------------- 家长时长限制 ----------------

    /** 家长时长限制（分钟）：默认 20；0 表示不限制；负数回退默认；超过上限按 120 处理。 */
    fun getLimit(profile: LearnerProfile): Int = getLimit(profile.parentLimitMin)

    fun getLimit(rawLimitMin: Int?): Int {
        val v = rawLimitMin ?: return DEFAULT_LIMIT
        if (v < 0) return DEFAULT_LIMIT
        if (v > MAX_LIMIT) return MAX_LIMIT
        return v
    }

    /**
     * 设置家长时长限制：夹到 0..120 后写回 profile.parentLimitMin；null 输入不修改档案，返回当前生效值。
     */
    fun setLimit(profile: LearnerProfile, minutes: Int?): LimitResult {
        if (minutes == null) return LimitResult(profile, getLimit(profile))
        val n = minutes.coerceIn(0, MAX_LIMIT)
        return LimitResult(profile.copy(parentLimitMin = n), n)
    }

    /** 是否该提醒休息：limitMin > 0 且已经学了 >= limitMin 分钟（刚好到点即 true）；limitMin 为 0 永不提醒。 */
    fun shouldRest(startedAt: Long, limitMin: Int, now: Long = System.currentTimeMillis()): Boolean {
        if (limitMin <= 0) return false
        if (startedAt <= 0L) return false
        return (now - startedAt) >= limitMin.toLong() * MINUTE_MS
    }

    /** 家长中心选项：15 / 20 / 30 分钟 或 不限制。 */
    fun parentLimitOptions(): List<LimitOption> = listOf(
        LimitOption(15, "15 分钟"),
        LimitOption(20, "20 分钟"),
        LimitOption(30, "30 分钟"),
        LimitOption(0, "不限制")
    )

    /** 休息提醒文案（到点后弹出的卡片正文）。limitMin 为 null / 非法时按默认 20；<= 0 时给不带数字的通用文案。 */
    fun restCardText(limitMin: Int?): String {
        val lim = if (limitMin == null) DEFAULT_LIMIT else limitMin
        if (lim <= 0) return "已经学了好一会儿啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～"
        return "已经学了 $lim 分钟啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～"
    }

    fun tagLabel(tag: String): String = TAG_LABEL[tag] ?: tag

    // ---------------- 本周报告 ----------------

    /**
     * 本周报告（周一到今天，给家长看），返回：
     *  - activeDays：本周有练习的天数
     *  - attempts：本周答题数（counts 之和）
     *  - learnedCount：本周学会的不同题项数（learned 去重）
     *  - weekStart：本周一的日期 key
     *  - lines：3–5 条家长可读的中文短句（缺数据时给鼓励语）
     *  - text：lines.joinToString("\n")，给家长一键复制用
     */
    fun weeklySummary(
        profile: LearnerProfile,
        report: WeeklyReportInput = WeeklyReportInput(),
        now: Long = System.currentTimeMillis()
    ): WeeklySummary {
        val h = profile.habit
        val today = todayDateKey(now)
        val weekStart = weekStartKey(now)

        var activeDays = 0
        var attempts = 0
        val learnedMap = HashSet<String>()
        val seenDay = HashSet<String>()
        for (d in h.days) {
            // 'YYYY-MM-DD' 字典序即时间先后：落在 [本周一, 今天] 才算本周
            if (d.isEmpty() || d < weekStart || d > today || !seenDay.add(d)) continue
            activeDays += 1
            attempts += h.counts[d] ?: 0
            val lm = h.learned[d]
            if (lm != null) {
                for ((k, v) in lm) {
                    if (v) learnedMap.add(k)
                }
            }
        }
        val learnedCount = learnedMap.size

        val st = streak(profile, now)
        val tl = todayLearned(profile, now)

        val lines = ArrayList<String>(5)

        // 1) 本周练习量；这周还没练则给鼓励语
        if (attempts > 0) {
            lines.add("本周学习 $activeDays 天，共练习 $attempts 题")
        } else if (activeDays > 0) {
            lines.add("本周学习 $activeDays 天")
        } else {
            lines.add("这周还没开始练，周末一起读一读拼音吧～")
        }

        // 2) 本周新学会的题项
        if (learnedCount > 0) lines.add("新学会 $learnedCount 个拼音/汉字")

        // 3) 今日目标 / 连胜火焰
        if (tl >= DAILY_GOAL) {
            lines.add((if (st >= 2) "已连续学习 $st 天，" else "") +
                "今天的小目标已完成（$tl/$DAILY_GOAL），真棒！")
        } else if (tl > 0) {
            lines.add((if (st >= 2) "已连续学习 $st 天，" else "") +
                "今天学会 $tl 个，还差 ${DAILY_GOAL - tl} 个就完成小目标啦")
        } else if (st > 0) {
            lines.add("已连续学习 $st 天，今天还没学会新本领，再读一读吧～")
        }

        // 4) 跟读评分（来自 report.pron，累计口径）
        if (report.pronCount > 0) {
            val avg = if (report.pronAvgScore.isFinite()) report.pronAvgScore else 0.0
            lines.add("跟读均分 ${jsRound(avg)} 分（练了 ${jsRound(report.pronCount.toDouble())} 次）")
        }

        // 5) 最常错的类型（最多列两项）
        val weak = report.weakTags
        val first = weak.getOrNull(0)
        if (first != null && first.tag.isNotBlank()) {
            var weakLine = "最常错：${tagLabel(first.tag)} ${first.count.coerceAtLeast(0)} 次"
            val second = weak.getOrNull(1)
            if (second != null && second.tag.isNotBlank() && second.count > 0) {
                weakLine += "、${tagLabel(second.tag)} ${second.count} 次"
            }
            lines.add(weakLine)
        }

        // 6) 还有空位时补一条掌握度（仅在 report 给出有效 masteryPct 时）
        val masteryPct = report.masteryPct
        if (lines.size < 5 && report.practiced > 0 && masteryPct != null && masteryPct.isFinite()) {
            lines.add("平均掌握度 ${jsRound(masteryPct)}%")
        }

        val capped = if (lines.size > 5) lines.subList(0, 5).toList() else lines.toList()

        // 不足 3 条时用鼓励语补足
        val finalLines = ArrayList<String>(capped)
        var fi = 0
        while (finalLines.size < 3 && fi < FILLERS.size) {
            finalLines.add(FILLERS[fi])
            fi += 1
        }

        return WeeklySummary(
            activeDays = activeDays,
            attempts = attempts,
            learnedCount = learnedCount,
            weekStart = weekStart,
            lines = finalLines,
            text = finalLines.joinToString("\n")
        )
    }

    /** 与 JS Math.round 对齐（非负数四舍五入取整）。 */
    private fun jsRound(v: Double): Int = Math.round(v).toInt()
}
