/*
 * PinyinStar Android · V3 纯逻辑离线校验（无 JUnit 依赖，可独立运行）
 *
 * 为什么不用 app/src/test + JUnit：
 *   - 工程原本没有 app/src/test 目录，也没有任何测试依赖；
 *   - 本机 Gradle 离线缓存里没有 junit / kotlin-test，settings.gradle.kts 只配置了 google() + mavenCentral()，
 *     离线解析不到 JUnit；任务要求不改 build.gradle.kts 的仓库 / 版本，所以这里用零依赖的 main + 断言校验。
 *
 * 运行方式（详见 app/tools/v3check/README 或本次交付汇报）：
 *   1) 先 :app:compileDebugKotlin --offline（产出 app/build/tmp/kotlin-classes/debug）
 *   2) 用缓存里的 kotlin-compiler-embeddable 单独编译本文件（classpath = debug classes + android.jar + kotlin-stdlib）
 *   3) java -cp ... v3check.V3LogicCheckKt            → 跑全部断言
 *      java -cp ... v3check.V3LogicCheckKt emit       → 输出与 parity.js（直接跑 Web 版 JS 模块）逐行对比的口径转储
 */
package v3check

import com.pinyinstar.core.ItemType
import com.pinyinstar.core.LearnerState
import com.pinyinstar.core.LessonItem
import com.pinyinstar.core.Phoneme
import com.pinyinstar.core.PhonemeType
import com.pinyinstar.engine.HabitData
import com.pinyinstar.engine.HabitTracker
import com.pinyinstar.engine.LearnerProfile
import com.pinyinstar.engine.PinyinMapProgress
import com.pinyinstar.engine.ReviewEntry
import com.pinyinstar.engine.ReviewQueue
import java.time.LocalDateTime
import java.time.ZoneId

private var passed = 0
private var failed = 0

private fun local(y: Int, m: Int, d: Int, hh: Int = 12, mm: Int = 0): Long =
    LocalDateTime.of(y, m, d, hh, mm).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

private fun check(name: String, cond: Boolean) {
    if (cond) {
        passed++
    } else {
        failed++
        println("FAIL: $name")
    }
}

private fun <T> eq(name: String, actual: T, expected: T) {
    if (actual == expected) {
        passed++
    } else {
        failed++
        println("FAIL: $name\n  expected=<$expected>\n  actual  =<$actual>")
    }
}

private const val D = 86_400_000L

private class FakeCatalog(
    private val kinds: Map<String, ReviewQueue.ReviewKind>,
    private val noAudio: Set<String> = emptySet()
) : ReviewQueue.Catalog {
    override fun kindOf(key: String): ReviewQueue.ReviewKind? = kinds[key]
    override fun hasAudio(kind: ReviewQueue.ReviewKind, key: String): Boolean = key !in noAudio
}

// ============================ ReviewQueue ============================

private fun testReviewQueue() {
    val t0 = local(2025, 12, 31, 10, 0)
    val p0 = LearnerProfile()

    // 1) 答对且不在队列 → 什么都不做
    val r1 = ReviewQueue.onAnswer(p0, "syl_ba1", true, t0)
    eq("rq.correctOnEmpty.entry", r1.entry, null)
    eq("rq.correctOnEmpty.queue", r1.profile.reviewQueue.isEmpty(), true)

    // 2) 错题入队
    val r2 = ReviewQueue.onAnswer(p0, "syl_ba1", false, t0)
    val e2 = r2.entry!!
    eq("rq.wrong.stage", e2.stage, 0)
    eq("rq.wrong.dueAt", e2.dueAt, t0 + 1 * D)
    eq("rq.wrong.addedAt", e2.addedAt, t0)
    eq("rq.wrong.lastAt", e2.lastAt, t0)
    eq("rq.wrong.wrong", e2.wrong, 1)
    eq("rq.wrong.size", r2.profile.reviewQueue.size, 1)

    // 3) 到期边界：1 天差 1 毫秒不到期，刚好 1 天到期
    eq("rq.due.before", ReviewQueue.dueCount(r2.profile, t0 + D - 1), 0)
    eq("rq.due.exact", ReviewQueue.dueCount(r2.profile, t0 + D), 1)
    eq("rq.dueKeys", ReviewQueue.dueKeys(r2.profile, t0 + D), listOf("syl_ba1"))

    // 4) 已有错题再答错：回退 stage=0、wrong+1、保留 addedAt、1 天后再复习
    val t1 = t0 + D
    val r3a = ReviewQueue.onAnswer(r2.profile, "syl_ba1", true, t1) // → stage 1
    val e3: ReviewEntry = r3a.entry!!
    eq("rq.step1.stage", e3.stage, 1)
    eq("rq.step1.dueAt", e3.dueAt, t1 + 3 * D)
    eq("rq.step1.wrong", e3.wrong, 1)
    eq("rq.step1.addedAt", e3.addedAt, t0)

    val t1b = t1 + 1000L
    val rw = ReviewQueue.onAnswer(r3a.profile, "syl_ba1", false, t1b)
    val ew: ReviewEntry = rw.entry!!
    eq("rq.wrongAgain.stage", ew.stage, 0)
    eq("rq.wrongAgain.wrong", ew.wrong, 2)
    eq("rq.wrongAgain.addedAt", ew.addedAt, t0)
    eq("rq.wrongAgain.dueAt", ew.dueAt, t1b + D)
    eq("rq.wrongAgain.lastAt", ew.lastAt, t1b)

    // 5) 1 天 → 3 天 → 7 天 → 移出
    val t2 = t1 + 3 * D
    val r4 = ReviewQueue.onAnswer(r3a.profile, "syl_ba1", true, t2)
    val e4: ReviewEntry = r4.entry!!
    eq("rq.step2.stage", e4.stage, 2)
    eq("rq.step2.dueAt", e4.dueAt, t2 + 7 * D)
    eq("rq.step2.dueBefore", ReviewQueue.dueCount(r4.profile, t2 + 7 * D - 1), 0)
    eq("rq.step2.dueExact", ReviewQueue.dueCount(r4.profile, t2 + 7 * D), 1)
    eq("rq.step2.stillInQueue", r4.profile.reviewQueue.containsKey("syl_ba1"), true)

    val t3 = t2 + 7 * D
    val r5 = ReviewQueue.onAnswer(r4.profile, "syl_ba1", true, t3)
    eq("rq.graduate.entry", r5.entry, null)
    eq("rq.graduate.queueEmpty", r5.profile.reviewQueue.isEmpty(), true)
    eq("rq.graduate.due", ReviewQueue.dueCount(r5.profile, t3 + 30 * D), 0)

    // 6) 到期排序：dueAt 升序，同 dueAt 按 key 字典序
    var qp = ReviewQueue.onAnswer(p0, "wrd_01", false, t0 + 5).profile
    qp = ReviewQueue.onAnswer(qp, "syl_ba1", false, t0).profile
    qp = ReviewQueue.onAnswer(qp, "ini_b", false, t0).profile
    eq("rq.order.keys", ReviewQueue.dueKeys(qp, t0 + D + 10), listOf("ini_b", "syl_ba1", "wrd_01"))

    // 7) summary
    val s0 = ReviewQueue.summary(qp, t0)
    eq("rq.summary.now.dueCount", s0.dueCount, 0)
    eq("rq.summary.now.todayCount", s0.todayCount, 0)
    eq("rq.summary.now.total", s0.total, 3)
    eq("rq.summary.now.nextDueAt", s0.nextDueAt, t0 + D)
    val s1 = ReviewQueue.summary(qp, t0 + D + 10)
    eq("rq.summary.due.dueCount", s1.dueCount, 3)
    eq("rq.summary.due.todayCount", s1.todayCount, 3)
    eq("rq.summary.due.nextDueAt", s1.nextDueAt, 0L)

    // todayCount：今天 23:59:59.999 前到期（含已到期）
    val todayDue = qp.copy(
        reviewQueue = qp.reviewQueue + ("syl_ma1" to ReviewEntry(stage = 0, dueAt = t0 + 3_600_000L, addedAt = t0, lastAt = t0, wrong = 1))
    )
    val s2 = ReviewQueue.summary(todayDue, t0)
    eq("rq.summary.today.dueCount", s2.dueCount, 0)
    eq("rq.summary.today.todayCount", s2.todayCount, 1)
    eq("rq.summary.today.total", s2.total, 4)
    eq("rq.summary.today.nextDueAt", s2.nextDueAt, t0 + 3_600_000L)
    eq("rq.summary.today.dueLater", ReviewQueue.summary(todayDue, t0 + 3_600_000L).dueCount, 1)

    // 8) 损坏条目（dueAt 缺失 / NO_DUE）不参与到期与统计，但仍在队列 map 里
    val broken = LearnerProfile(reviewQueue = mapOf("x_key" to ReviewEntry(stage = 0)))
    eq("rq.broken.due", ReviewQueue.dueCount(broken, t0 + 365 * D), 0)
    eq("rq.broken.total", ReviewQueue.summary(broken, t0 + 365 * D).total, 0)

    // 9) clear
    val c1 = ReviewQueue.clear(qp, "ini_b")
    eq("rq.clear.removed", c1.removed, true)
    eq("rq.clear.size", c1.profile.reviewQueue.size, 2)
    val c2 = ReviewQueue.clear(c1.profile, "ini_b")
    eq("rq.clear.again", c2.removed, false)
    eq("rq.clear.missingKey", ReviewQueue.clear(qp, "nope").removed, false)

    // 10) key 清洗
    val trimmed = ReviewQueue.onAnswer(p0, "  syl_ba1  ", false, t0)
    eq("rq.trim.key", trimmed.profile.reviewQueue.keys.toList(), listOf("syl_ba1"))
    eq("rq.blank.entry", ReviewQueue.onAnswer(p0, "   ", false, t0).entry, null)
    eq("rq.null.entry", ReviewQueue.onAnswer(p0, null, false, t0).entry, null)
    eq("rq.blank.queue", ReviewQueue.onAnswer(p0, "", false, t0).profile.reviewQueue.isEmpty(), true)

    // 11) dueItems：题型轮换、跳过无音频 / 未知 key、size 截断
    val catalog = FakeCatalog(
        kinds = mapOf(
            "syl_ba1" to ReviewQueue.ReviewKind.SYLL,
            "syl_ma1" to ReviewQueue.ReviewKind.SYLL,
            "ini_b" to ReviewQueue.ReviewKind.PHON,
            "hz_八_ba1" to ReviewQueue.ReviewKind.HANZI,
            "wrd_01" to ReviewQueue.ReviewKind.WORD
        ),
        noAudio = setOf("ini_p")
    )
    var dp = LearnerProfile()
    dp = ReviewQueue.onAnswer(dp, "ini_b", false, t0).profile
    dp = ReviewQueue.onAnswer(dp, "hz_八_ba1", false, t0).profile
    dp = ReviewQueue.onAnswer(dp, "syl_ba1", false, t0).profile
    dp = ReviewQueue.onAnswer(dp, "syl_ma1", false, t0).profile
    dp = ReviewQueue.onAnswer(dp, "wrd_01", false, t0).profile
    dp = ReviewQueue.onAnswer(dp, "ini_p", false, t0).profile   // 无示范音 → 跳过
    dp = ReviewQueue.onAnswer(dp, "ghost_key", false, t0).profile // 数据里没有 → 跳过

    val items = ReviewQueue.dueItems(dp, catalog, t0 + D, 8)
    eq("rq.dueItems.keys", items.map { it.itemId }, listOf("hz_八_ba1", "ini_b", "syl_ba1", "syl_ma1", "wrd_01"))
    eq("rq.dueItems.types", items.map { it.itemType }, listOf(
        ItemType.PICK_HANZI, ItemType.LISTEN_PICK, ItemType.TONE_DRILL, ItemType.LISTEN_PICK, ItemType.FOLLOW_READ
    ))
    eq("rq.dueItems.order", items.map { it.order }, listOf(1, 2, 3, 4, 5))
    eq("rq.dueItems.why", items.all { it.genWhy == "复习" }, true)
    eq("rq.dueItems.size2", ReviewQueue.dueItems(dp, catalog, t0 + D, 2).map { it.itemId }, listOf("hz_八_ba1", "ini_b"))
    eq("rq.dueItems.size0", ReviewQueue.dueItems(dp, catalog, t0 + D, 0), emptyList<ReviewQueue.DueItem>())
    eq("rq.dueItems.sizeNeg", ReviewQueue.dueItems(dp, catalog, t0 + D, -3), emptyList<ReviewQueue.DueItem>())
    eq("rq.dueItems.noDueYet", ReviewQueue.dueItems(dp, catalog, t0 + D - 1, 8), emptyList<ReviewQueue.DueItem>())

    // 同类题项轮换：两个音节依次 TONE_DRILL → LISTEN_PICK（第 2 个音节跳过无音频的 ini_p 不应影响 cursor）
    var rot = LearnerProfile()
    rot = ReviewQueue.onAnswer(rot, "syl_ba1", false, t0).profile
    rot = ReviewQueue.onAnswer(rot, "syl_ma1", false, t0 + 1).profile
    rot = ReviewQueue.onAnswer(rot, "syl_po1", false, t0 + 2).profile
    val rotCat = FakeCatalog(mapOf(
        "syl_ba1" to ReviewQueue.ReviewKind.SYLL,
        "syl_ma1" to ReviewQueue.ReviewKind.SYLL,
        "syl_po1" to ReviewQueue.ReviewKind.SYLL
    ))
    eq("rq.rotate", ReviewQueue.dueItems(rot, rotCat, t0 + D + 10, 8).map { it.itemType },
        listOf(ItemType.TONE_DRILL, ItemType.LISTEN_PICK, ItemType.FOLLOW_READ))
    eq("rq.rotate.beforeThird", ReviewQueue.dueItems(rot, rotCat, t0 + D, 8).map { it.itemId }, listOf("syl_ba1"))

    // 12) Catalog 校验
    eq("rq.candidates.ok", ReviewQueue.candidatesFor(catalog, "syl_ba1")?.audioKey, "s_syl_ba1")
    eq("rq.candidates.noAudio", ReviewQueue.candidatesFor(catalog, "ini_p"), null)
    eq("rq.candidates.unknown", ReviewQueue.candidatesFor(catalog, "ghost_key"), null)
    eq("rq.candidates.blank", ReviewQueue.candidatesFor(catalog, "  "), null)
}

// ============================ HabitTracker ============================

private fun testHabitTracker() {
    val day1 = local(2025, 12, 31, 9, 0)
    val day2 = local(2026, 1, 1, 9, 0)
    val day3 = local(2026, 1, 2, 9, 0)
    val day4 = local(2026, 1, 3, 9, 0)

    // 1) noteAnswer：counts 无论对错 +1，learned 只记答对，days 去重升序
    var p = LearnerProfile()
    val n1 = HabitTracker.noteAnswer(p, "syl_ba1", true, day1)
    eq("habit.note1.streak", n1.streak, 1)
    eq("habit.note1.todayLearned", n1.todayLearned, 1)
    eq("habit.note1.goal", n1.goal, 3)
    eq("habit.note1.goalConst", HabitTracker.DAILY_GOAL, 3)
    p = n1.profile

    val n2 = HabitTracker.noteAnswer(p, "syl_ba1", true, day1) // 同题项重复答对 → 去重
    eq("habit.note2.todayLearned", n2.todayLearned, 1)
    p = n2.profile

    val n3 = HabitTracker.noteAnswer(p, "ini_b", false, day1) // 答错：计数但不算学会
    eq("habit.note3.todayLearned", n3.todayLearned, 1)
    p = n3.profile
    eq("habit.counts.day1", HabitTracker.todayCount(p, day1), 3)
    eq("habit.days.afterDay1", p.habit.days, listOf("2025-12-31"))
    eq("habit.lastAt", p.habit.lastAt, day1)
    eq("habit.learnedWrongNotStored", p.habit.learned["2025-12-31"]?.containsKey("ini_b"), false)

    p = HabitTracker.noteAnswer(p, "syl_ma1", true, day1).profile
    val n5 = HabitTracker.noteAnswer(p, "hz_八_ba1", true, day1)
    eq("habit.note5.todayLearned", n5.todayLearned, 3) // 达到每日目标 3
    eq("habit.note5.streak", n5.streak, 1)
    p = n5.profile

    // 2) 跨年：12-31 学了，1-1 学了 → 连胜 2
    val n6 = HabitTracker.noteAnswer(p, "ini_b", true, day2)
    eq("habit.crossYear.streak", n6.streak, 2)
    eq("habit.crossYear.todayLearned", n6.todayLearned, 1)
    eq("habit.crossYear.todayCount", HabitTracker.todayCount(n6.profile, day2), 1)
    p = n6.profile

    // 3) 今天没学但昨天学了 → 连胜保留；再隔一天 → 0
    eq("habit.streak.todayNotYetYesterdayYes", HabitTracker.streak(p, day3), 2)
    eq("habit.streak.broken", HabitTracker.streak(p, day4), 0)
    eq("habit.streak.sameDay", HabitTracker.streak(p, day2), 2)

    // 4) 跨月 / 闰年 / 乱序 / 重复
    val crossMonth = LearnerProfile(habit = HabitData(days = listOf("2026-02-01", "2026-01-31", "2026-01-30")))
    eq("habit.streak.crossMonth", HabitTracker.streak(crossMonth, local(2026, 2, 1, 20)), 3)
    val leap = LearnerProfile(habit = HabitData(days = listOf("2028-02-28", "2028-02-29", "2028-03-01")))
    eq("habit.streak.leapYear", HabitTracker.streak(leap, local(2028, 3, 1, 8)), 3)
    val monthEndYesterday = LearnerProfile(habit = HabitData(days = listOf("2026-02-28")))
    eq("habit.streak.yesterdayPrevMonth", HabitTracker.streak(monthEndYesterday, local(2026, 3, 1, 8)), 1)
    val dup = LearnerProfile(habit = HabitData(days = listOf("2026-01-01", "2026-01-01", "2026-01-01")))
    eq("habit.streak.duplicateDays", HabitTracker.streak(dup, local(2026, 1, 2, 8)), 1)
    eq("habit.streak.empty", HabitTracker.streak(LearnerProfile(), day1), 0)

    // 5) 时长限制边界
    eq("habit.limit.default", HabitTracker.getLimit(LearnerProfile()), 20)
    eq("habit.limit.negativeFallback", HabitTracker.getLimit(LearnerProfile(parentLimitMin = -5)), 20)
    eq("habit.limit.zero", HabitTracker.getLimit(LearnerProfile(parentLimitMin = 0)), 0)
    eq("habit.limit.15", HabitTracker.getLimit(LearnerProfile(parentLimitMin = 15)), 15)
    eq("habit.limit.clampHigh", HabitTracker.getLimit(LearnerProfile(parentLimitMin = 200)), 120)
    eq("habit.limit.120", HabitTracker.getLimit(LearnerProfile(parentLimitMin = 120)), 120)

    val sLow = HabitTracker.setLimit(LearnerProfile(), -3)
    eq("habit.setLimit.negativeClampsZero", sLow.minutes, 0)
    eq("habit.setLimit.negativeStored", sLow.profile.parentLimitMin, 0)
    val sHigh = HabitTracker.setLimit(LearnerProfile(), 500)
    eq("habit.setLimit.clampHigh", sHigh.minutes, 120)
    val sOk = HabitTracker.setLimit(LearnerProfile(), 30)
    eq("habit.setLimit.30", sOk.minutes, 30)
    eq("habit.setLimit.30.stored", sOk.profile.parentLimitMin, 30)
    val sNull = HabitTracker.setLimit(sOk.profile, null)
    eq("habit.setLimit.nullKeeps", sNull.minutes, 30)
    eq("habit.setLimit.nullProfileKeeps", sNull.profile.parentLimitMin, 30)
    val sNull2 = HabitTracker.setLimit(LearnerProfile(), null)
    eq("habit.setLimit.nullDefaultReturn", sNull2.minutes, 20)
    eq("habit.setLimit.nullDefaultNotStored", sNull2.profile.parentLimitMin, null)

    // 6) shouldRest / 选项 / 文案
    val start = 1_000_000L
    eq("habit.rest.exact", HabitTracker.shouldRest(start, 20, start + 20 * 60_000L), true)
    eq("habit.rest.before", HabitTracker.shouldRest(start, 20, start + 20 * 60_000L - 1), false)
    eq("habit.rest.zeroLimit", HabitTracker.shouldRest(start, 0, start + 999 * 60_000L), false)
    eq("habit.rest.badStart", HabitTracker.shouldRest(0L, 20, start + 999 * 60_000L), false)
    eq("habit.rest.negLimit", HabitTracker.shouldRest(start, -1, start + 999 * 60_000L), false)
    eq("habit.options", HabitTracker.parentLimitOptions().map { it.minutes to it.label },
        listOf(15 to "15 分钟", 20 to "20 分钟", 30 to "30 分钟", 0 to "不限制"))
    eq("habit.restText.30", HabitTracker.restCardText(30), "已经学了 30 分钟啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～")
    eq("habit.restText.unlimited", HabitTracker.restCardText(0), "已经学了好一会儿啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～")
    eq("habit.restText.null", HabitTracker.restCardText(null), "已经学了 20 分钟啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～")

    // 7) 本周小结：weekStartKey（周一为一周开始，周日归属上一周）
    eq("habit.weekStart.monday", HabitTracker.weekStartKey(local(2025, 12, 29, 12)), "2025-12-29")
    eq("habit.weekStart.thursday", HabitTracker.weekStartKey(local(2026, 1, 1, 12)), "2025-12-29")
    eq("habit.weekStart.sunday", HabitTracker.weekStartKey(local(2026, 1, 4, 12)), "2025-12-29")
    eq("habit.weekStart.crossYear", HabitTracker.weekStartKey(local(2026, 1, 1, 0)), "2025-12-29")
    eq("habit.weekStart.nextMonday", HabitTracker.weekStartKey(local(2026, 1, 5, 12)), "2026-01-05")

    // 8) weeklySummary
    val wk = LearnerProfile(habit = HabitData(
        days = listOf("2025-12-29", "2025-12-31", "2026-01-01", "2026-01-05"),
        counts = mapOf("2025-12-29" to 4, "2025-12-31" to 6, "2026-01-01" to 2, "2026-01-05" to 5),
        learned = mapOf(
            "2025-12-29" to mapOf("a" to true, "b" to true),
            "2025-12-31" to mapOf("b" to true, "c" to true),
            "2026-01-01" to mapOf("d" to true),
            "2026-01-05" to mapOf("z" to true)
        ),
        lastAt = day2
    ))
    val nowInWeek = local(2026, 1, 1, 12)
    val ws0 = HabitTracker.weeklySummary(wk, now = nowInWeek)
    eq("habit.weekly.activeDays", ws0.activeDays, 3)
    eq("habit.weekly.attempts", ws0.attempts, 12)
    eq("habit.weekly.learnedCount", ws0.learnedCount, 4)
    eq("habit.weekly.weekStart", ws0.weekStart, "2025-12-29")
    eq("habit.weekly.lines0", ws0.lines, listOf(
        "本周学习 3 天，共练习 12 题",
        "新学会 4 个拼音/汉字",
        "已连续学习 2 天，今天学会 1 个，还差 2 个就完成小目标啦"
    ))
    eq("habit.weekly.text", ws0.text, ws0.lines.joinToString("\n"))

    val full = HabitTracker.WeeklyReportInput(
        pronCount = 4,
        pronAvgScore = 83.6,
        weakTags = listOf(HabitTracker.WeakTag("TONE", 3), HabitTracker.WeakTag("CONFUSION", 1)),
        practiced = 5,
        masteryPct = 42.4
    )
    val ws1 = HabitTracker.weeklySummary(wk, full, nowInWeek)
    eq("habit.weekly.full.lines", ws1.lines, listOf(
        "本周学习 3 天，共练习 12 题",
        "新学会 4 个拼音/汉字",
        "已连续学习 2 天，今天学会 1 个，还差 2 个就完成小目标啦",
        "跟读均分 84 分（练了 4 次）",
        "最常错：声调 3 次、易混声母 / 韵母 1 次"
    ))

    // 掌握度补位：只有 3 条时补成 4 条
    val ws2 = HabitTracker.weeklySummary(wk, HabitTracker.WeeklyReportInput(practiced = 5, masteryPct = 42.4), nowInWeek)
    eq("habit.weekly.masteryLine", ws2.lines.last(), "平均掌握度 42%")
    eq("habit.weekly.masteryCount", ws2.lines.size, 4)

    // 空档案：鼓励语补足 3 条
    val wsEmpty = HabitTracker.weeklySummary(LearnerProfile(), HabitTracker.WeeklyReportInput(), nowInWeek)
    eq("habit.weekly.empty.activeDays", wsEmpty.activeDays, 0)
    eq("habit.weekly.empty.lines", wsEmpty.lines, listOf(
        "这周还没开始练，周末一起读一读拼音吧～",
        "坚持每天练一小会儿，比一次练很久更有用哦～",
        "读一读、拼一拼，把今天学会的读给爸爸妈妈听吧～"
    ))

    // 下周视角：本周数据全部不计入
    val wsNext = HabitTracker.weeklySummary(wk, full, local(2026, 1, 6, 12))
    eq("habit.weekly.nextWeek.activeDays", wsNext.activeDays, 1)  // 2026-01-05 属于下一周
    eq("habit.weekly.nextWeek.attempts", wsNext.attempts, 5)
    eq("habit.weekly.nextWeek.learnedCount", wsNext.learnedCount, 1)
    eq("habit.weekly.nextWeek.weekStart", wsNext.weekStart, "2026-01-05")

    // 今日目标完成 / 连胜文案分支
    val done = LearnerProfile(habit = HabitData(
        days = listOf("2025-12-31", "2026-01-01"),
        counts = mapOf("2026-01-01" to 4),
        learned = mapOf("2026-01-01" to mapOf("a" to true, "b" to true, "c" to true)),
        lastAt = day2
    ))
    val wsDone = HabitTracker.weeklySummary(done, now = nowInWeek)
    eq("habit.weekly.done.line", wsDone.lines[2], "已连续学习 2 天，今天的小目标已完成（3/3），真棒！")
    val streakOnly = LearnerProfile(habit = HabitData(
        days = listOf("2025-12-31"), counts = mapOf("2025-12-31" to 1), lastAt = local(2025, 12, 31, 9)
    ))
    val wsStreakOnly = HabitTracker.weeklySummary(streakOnly, now = nowInWeek)
    eq("habit.weekly.streakOnly.line", wsStreakOnly.lines[1], "已连续学习 1 天，今天还没学会新本领，再读一读吧～")
    eq("habit.weekly.streakOnly.fill", wsStreakOnly.lines[2], "坚持每天练一小会儿，比一次练很久更有用哦～")
    // 本周只练了 1 天但 0 题（counts 缺省）：走 "本周学习 N 天" 分支
    val zeroAttempts = LearnerProfile(habit = HabitData(days = listOf("2025-12-31")))
    val wsZero = HabitTracker.weeklySummary(zeroAttempts, now = nowInWeek)
    eq("habit.weekly.zeroAttempts.line", wsZero.lines[0], "本周学习 1 天")
    // 最常错只列有次数的第二项；Android ErrorTags 也能翻译成中文
    val wsAndroidTags = HabitTracker.weeklySummary(
        wk,
        HabitTracker.WeeklyReportInput(weakTags = listOf(HabitTracker.WeakTag("TONE_ERROR", 2), HabitTracker.WeakTag("FINAL_CONFUSION", 0))),
        nowInWeek
    )
    eq("habit.weekly.androidTag", wsAndroidTags.lines.last(), "最常错：声调 2 次")
}

// ============================ PinyinMapProgress ============================

private fun phoneme(id: String, type: PhonemeType, display: String = id, hanzi: String = "") = Phoneme(
    id = id, type = type, code = display, display = display, calloutHanzi = hanzi,
    groupId = "grp_test", mouthAsset = "", mnemonic = "", audioId = ""
)

private fun testPinyinMap() {
    // 1) levelInfo 口径
    eq("map.level.0", PinyinMapProgress.levelInfo(0.0), PinyinMapProgress.LevelInfo(0, 0, false))
    eq("map.level.2.44", PinyinMapProgress.levelInfo(2.44), PinyinMapProgress.LevelInfo(2, 2, false))
    eq("map.level.3.5", PinyinMapProgress.levelInfo(3.5), PinyinMapProgress.LevelInfo(4, 3, false)) // 亮 4 星但仍 m3、未掌握
    eq("map.level.3.99", PinyinMapProgress.levelInfo(3.99), PinyinMapProgress.LevelInfo(4, 3, false))
    eq("map.level.4.0", PinyinMapProgress.levelInfo(4.0), PinyinMapProgress.LevelInfo(4, 4, true))
    eq("map.level.4.49", PinyinMapProgress.levelInfo(4.49), PinyinMapProgress.LevelInfo(4, 4, true))
    eq("map.level.4.5", PinyinMapProgress.levelInfo(4.5), PinyinMapProgress.LevelInfo(5, 5, true))
    eq("map.level.5", PinyinMapProgress.levelInfo(5.0), PinyinMapProgress.LevelInfo(5, 5, true))

    // 2) units 顺序：声母 → 韵母 → 整体认读，组内保持原顺序，按 id 去重
    val phonemes = listOf(
        phoneme("ini_b", PhonemeType.INITIAL, "b", "波"),
        phoneme("fin_a", PhonemeType.FINAL, "a"),
        phoneme("whl_zhi", PhonemeType.WHOLE, "zhi"),
        phoneme("ini_p", PhonemeType.INITIAL, "p"),
        phoneme("ini_b", PhonemeType.INITIAL, "b", "波"), // 重复 id → 只保留第一个
        phoneme("fin_o", PhonemeType.FINAL, "o")
    )
    val stats = mapOf(
        "ini_b" to PinyinMapProgress.PhonemeStat(4.0, 3),
        "ini_p" to PinyinMapProgress.PhonemeStat(3.6, 5),
        "fin_a" to PinyinMapProgress.PhonemeStat(2.444, 2),
        "fin_o" to PinyinMapProgress.PhonemeStat(4.5, 1)
    )
    val units = PinyinMapProgress.units(phonemes, stats)
    eq("map.units.order", units.map { it.id }, listOf("ini_b", "ini_p", "fin_a", "fin_o", "whl_zhi"))
    eq("map.units.total", units.size, 5)
    val u = units.associateBy { it.id }
    eq("map.unit.ini_b", listOf(u["ini_b"]!!.mastery, u["ini_b"]!!.stars, u["ini_b"]!!.level, u["ini_b"]!!.mastered, u["ini_b"]!!.practiced, u["ini_b"]!!.display, u["ini_b"]!!.calloutHanzi),
        listOf(4.0, 4, 4, true, true, "b", "波"))
    eq("map.unit.ini_p", listOf(u["ini_p"]!!.mastery, u["ini_p"]!!.stars, u["ini_p"]!!.level, u["ini_p"]!!.mastered, u["ini_p"]!!.practiced),
        listOf(3.6, 4, 3, false, true))
    eq("map.unit.fin_a", listOf(u["fin_a"]!!.mastery, u["fin_a"]!!.stars, u["fin_a"]!!.level, u["fin_a"]!!.mastered, u["fin_a"]!!.practiced),
        listOf(2.44, 2, 2, false, true)) // 两位小数
    eq("map.unit.fin_o", listOf(u["fin_o"]!!.mastery, u["fin_o"]!!.stars, u["fin_o"]!!.level, u["fin_o"]!!.mastered, u["fin_o"]!!.practiced),
        listOf(4.5, 5, 5, true, true))
    eq("map.unit.whl_zhi", listOf(u["whl_zhi"]!!.mastery, u["whl_zhi"]!!.stars, u["whl_zhi"]!!.level, u["whl_zhi"]!!.mastered, u["whl_zhi"]!!.practiced),
        listOf(0.0, 0, 0, false, false))

    // 3) summary 口径
    val sum = PinyinMapProgress.summary(phonemes, stats)
    eq("map.summary.learned", sum.learned, 2)
    eq("map.summary.total", sum.total, 5)
    eq("map.summary.pct", sum.pct, 40)
    eq("map.summary.byType.INITIAL", sum.byType[PhonemeType.INITIAL], PinyinMapProgress.TypeCount(1, 2))
    eq("map.summary.byType.FINAL", sum.byType[PhonemeType.FINAL], PinyinMapProgress.TypeCount(1, 2))
    eq("map.summary.byType.WHOLE", sum.byType[PhonemeType.WHOLE], PinyinMapProgress.TypeCount(0, 1))

    // 4) 空档案 / 空数据不报错
    eq("map.emptyProfile.units", PinyinMapProgress.units(emptyList(), emptyMap()), emptyList<PinyinMapProgress.UnitItem>())
    val emptySum = PinyinMapProgress.summary(phonemes)
    eq("map.emptyProfile.learned", emptySum.learned, 0)
    eq("map.emptyProfile.total", emptySum.total, 5)
    eq("map.emptyProfile.pct", emptySum.pct, 0)
    eq("map.noPhonemes.pct", PinyinMapProgress.summary(emptyList()).pct, 0)

    // 5) mastery 越界夹取到 0..5
    val clamped = PinyinMapProgress.units(listOf(phoneme("ini_x", PhonemeType.INITIAL)), mapOf("ini_x" to PinyinMapProgress.PhonemeStat(9.0, 1)))
    eq("map.clamp.high", clamped[0].mastery, 5.0)
    val clampedLow = PinyinMapProgress.units(listOf(phoneme("ini_x", PhonemeType.INITIAL)), mapOf("ini_x" to PinyinMapProgress.PhonemeStat(-2.0, 1)))
    eq("map.clamp.low", clampedLow[0].mastery, 0.0)

    // 6) 63 音规模：23 声母 + 24 韵母 + 16 整体认读 = 63，全掌握 → pct 100
    val full63 = ArrayList<Phoneme>()
    for (i in 0 until 23) full63.add(phoneme("ini_$i", PhonemeType.INITIAL))
    for (i in 0 until 24) full63.add(phoneme("fin_$i", PhonemeType.FINAL))
    for (i in 0 until 16) full63.add(phoneme("whl_$i", PhonemeType.WHOLE))
    val stats63 = full63.associate { it.id to PinyinMapProgress.PhonemeStat(4.0, 2) }
    val sum63 = PinyinMapProgress.summary(full63, stats63)
    eq("map.63.total", sum63.total, 63)
    eq("map.63.learned", sum63.learned, 63)
    eq("map.63.pct", sum63.pct, 100)
    eq("map.63.byType", sum63.byType[PhonemeType.INITIAL]?.total, 23)
    eq("map.63.byTypeFinal", sum63.byType[PhonemeType.FINAL]?.total, 24)
    eq("map.63.byTypeWhole", sum63.byType[PhonemeType.WHOLE]?.total, 16)

    // 7) Android 适配：LearnerState（按 LessonItem.id 存）+ lesson_items → 拼音 id 归并
    val lessonItems = listOf(
        LessonItem("li_01_01", "les_01", ItemType.LISTEN_PICK, "ini_b", 1),
        LessonItem("li_01_02", "les_01", ItemType.READ_CARD, "ini_b", 2),
        LessonItem("li_02_01", "les_02", ItemType.LISTEN_PICK, "ini_p", 1),
        LessonItem("li_03_01", "les_03", ItemType.TONE_DRILL, "syl_ba1", 1)
    )
    val states = mapOf(
        "li_01_01" to LearnerState(itemId = "li_01_01", mastery = 3, attemptCount = 2),
        "li_01_02" to LearnerState(itemId = "li_01_02", mastery = 4, attemptCount = 1),
        "li_02_01" to LearnerState(itemId = "li_02_01", mastery = 2, attemptCount = 3),
        "li_03_01" to LearnerState(itemId = "li_03_01", mastery = 5, attemptCount = 7)
    )
    val adapted = PinyinMapProgress.summary(phonemes, states, lessonItems)
    eq("map.adapted.learned", adapted.learned, 1)      // ini_b 取两次作答的最大 mastery 4 → 掌握
    eq("map.adapted.total", adapted.total, 5)
    eq("map.adapted.pct", adapted.pct, 20)
    val adaptedUnits = PinyinMapProgress.units(phonemes, states, lessonItems).associateBy { it.id }
    eq("map.adapted.ini_b.mastery", adaptedUnits["ini_b"]!!.mastery, 4.0)
    eq("map.adapted.ini_p.mastery", adaptedUnits["ini_p"]!!.mastery, 2.0)
    eq("map.adapted.sylNotPhoneme", adaptedUnits["syl_ba1"], null)
}

// ============================ emit（与 parity.js 逐行对比）============================

private fun entryStr(e: ReviewEntry?): String =
    if (e == null) "null"
    else "stage=${e.stage} due=${e.dueAt} added=${e.addedAt} last=${e.lastAt} wrong=${e.wrong}"

private fun emit() {
    val t0 = local(2025, 12, 31, 10, 0)
    var p = LearnerProfile()
    val rows = ArrayList<String>()
    fun row(label: String, r: ReviewQueue.Outcome) {
        rows.add("$label\t${entryStr(r.entry)}\tsize=${r.profile.reviewQueue.size}")
        p = r.profile
    }
    row("R.correctEmpty", ReviewQueue.onAnswer(p, "syl_ba1", true, t0))
    row("R.wrong1", ReviewQueue.onAnswer(p, "syl_ba1", false, t0))
    row("R.wrongAgain", ReviewQueue.onAnswer(p, "syl_ba1", false, t0 + 300_000L))
    row("R.correctA", ReviewQueue.onAnswer(p, "syl_ba1", true, t0 + D))
    row("R.correctB", ReviewQueue.onAnswer(p, "syl_ba1", true, t0 + 4 * D))
    row("R.graduate", ReviewQueue.onAnswer(p, "syl_ba1", true, t0 + 11 * D))

    var q2 = LearnerProfile()
    q2 = ReviewQueue.onAnswer(q2, "wrd_01", false, t0 + 5).profile
    q2 = ReviewQueue.onAnswer(q2, "syl_ba1", false, t0).profile
    q2 = ReviewQueue.onAnswer(q2, "ini_b", false, t0).profile
    rows.add("R.dueBefore\t" + ReviewQueue.due(q2, t0 + D - 1).joinToString(","))
    rows.add("R.dueAt\t" + ReviewQueue.due(q2, t0 + D).joinToString(","))
    val s = ReviewQueue.summary(q2, t0)
    rows.add("R.summary\t${s.dueCount},${s.todayCount},${s.total},${s.nextDueAt}")
    val s2 = ReviewQueue.summary(q2, t0 + D + 10)
    rows.add("R.summaryDue\t${s2.dueCount},${s2.todayCount},${s2.total},${s2.nextDueAt}")
    val todayDue = q2.copy(reviewQueue = q2.reviewQueue + ("syl_ma1" to ReviewEntry(stage = 0, dueAt = t0 + 3_600_000L, addedAt = t0, lastAt = t0, wrong = 1)))
    val s3 = ReviewQueue.summary(todayDue, t0)
    rows.add("R.summaryToday\t${s3.dueCount},${s3.todayCount},${s3.total},${s3.nextDueAt}")
    val c1 = ReviewQueue.clear(q2, "ini_b")
    val c2 = ReviewQueue.clear(c1.profile, "ini_b")
    rows.add("R.clear\t${c1.removed},${c2.removed},${c1.profile.reviewQueue.size}")
    var q3 = LearnerProfile()
    q3 = ReviewQueue.onAnswer(q3, "  syl_ma1  ", false, t0).profile
    q3 = ReviewQueue.onAnswer(q3, "   ", false, t0).profile
    rows.add("R.trim\t" + q3.reviewQueue.keys.joinToString(","))

    // Habit
    var h = LearnerProfile()
    fun habitRow(label: String, r: HabitTracker.NoteResult) {
        rows.add("$label\tstreak=${r.streak} learned=${r.todayLearned} goal=${r.goal}")
        h = r.profile
    }
    val day1 = local(2025, 12, 31, 9, 0)
    val day2 = local(2026, 1, 1, 9, 0)
    habitRow("H.note1", HabitTracker.noteAnswer(h, "syl_ba1", true, day1))
    habitRow("H.note2", HabitTracker.noteAnswer(h, "syl_ba1", true, day1))
    habitRow("H.note3", HabitTracker.noteAnswer(h, "ini_b", false, day1))
    habitRow("H.note4", HabitTracker.noteAnswer(h, "syl_ma1", true, day1))
    habitRow("H.note5", HabitTracker.noteAnswer(h, "hz_八_ba1", true, day1))
    rows.add("H.countDay1\t" + HabitTracker.todayCount(h, day1))
    habitRow("H.note6", HabitTracker.noteAnswer(h, "ini_b", true, day2))
    rows.add("H.streak\ttoday=${HabitTracker.streak(h, day2)} nextDay=${HabitTracker.streak(h, local(2026, 1, 2, 9))} broken=${HabitTracker.streak(h, local(2026, 1, 3, 9))}")
    rows.add("H.today\ttodayLearned=${HabitTracker.todayLearned(h, day2)} todayCount=${HabitTracker.todayCount(h, day2)}")
    rows.add("H.weekStart\t${HabitTracker.weekStartKey(local(2025, 12, 29, 12))},${HabitTracker.weekStartKey(local(2026, 1, 1, 12))},${HabitTracker.weekStartKey(local(2026, 1, 4, 12))},${HabitTracker.weekStartKey(local(2026, 1, 5, 12))}")

    fun wsRow(label: String, w: HabitTracker.WeeklySummary) {
        rows.add("$label\tactiveDays=${w.activeDays} attempts=${w.attempts} learned=${w.learnedCount} weekStart=${w.weekStart} lines=${w.lines.joinToString(" | ")}")
    }
    val nowInWeek = local(2026, 1, 1, 12)
    wsRow("H.ws.empty", HabitTracker.weeklySummary(LearnerProfile(), HabitTracker.WeeklyReportInput(), nowInWeek))
    wsRow("H.ws.plain", HabitTracker.weeklySummary(h, HabitTracker.WeeklyReportInput(), nowInWeek))
    wsRow("H.ws.full", HabitTracker.weeklySummary(
        h,
        HabitTracker.WeeklyReportInput(
            pronCount = 4, pronAvgScore = 83.6,
            weakTags = listOf(HabitTracker.WeakTag("TONE", 3), HabitTracker.WeakTag("CONFUSION", 1)),
            practiced = 5, masteryPct = 42.4
        ),
        nowInWeek
    ))
    wsRow("H.ws.masteryOnly", HabitTracker.weeklySummary(h, HabitTracker.WeeklyReportInput(practiced = 5, masteryPct = 42.4), nowInWeek))
    wsRow("H.ws.weakZeroSecond", HabitTracker.weeklySummary(
        h, HabitTracker.WeeklyReportInput(weakTags = listOf(HabitTracker.WeakTag("TONE", 3), HabitTracker.WeakTag("CONFUSION", 0))), nowInWeek
    ))
    wsRow("H.ws.nextWeek", HabitTracker.weeklySummary(h, HabitTracker.WeeklyReportInput(), local(2026, 1, 6, 12)))

    rows.add("H.limit\t" + listOf(
        HabitTracker.getLimit(LearnerProfile()),
        HabitTracker.getLimit(LearnerProfile(parentLimitMin = -5)),
        HabitTracker.getLimit(LearnerProfile(parentLimitMin = 0)),
        HabitTracker.getLimit(LearnerProfile(parentLimitMin = 15)),
        HabitTracker.getLimit(LearnerProfile(parentLimitMin = 150))
    ).joinToString(","))
    rows.add("H.setLimit\t" + listOf(
        HabitTracker.setLimit(LearnerProfile(), -3).minutes,
        HabitTracker.setLimit(LearnerProfile(), 500).minutes,
        HabitTracker.setLimit(LearnerProfile(), 30).minutes,
        HabitTracker.setLimit(HabitTracker.setLimit(LearnerProfile(), 30).profile, null).minutes
    ).joinToString(","))
    val st = 1_000_000L
    rows.add("H.rest\t" + listOf(
        HabitTracker.shouldRest(st, 20, st + 20 * 60_000L),
        HabitTracker.shouldRest(st, 20, st + 20 * 60_000L - 1),
        HabitTracker.shouldRest(st, 0, st + 999 * 60_000L),
        HabitTracker.shouldRest(0L, 20, st + 999 * 60_000L)
    ).joinToString(","))
    rows.add("H.restText\t" + HabitTracker.restCardText(30) + " | " + HabitTracker.restCardText(0))
    rows.add("H.options\t" + HabitTracker.parentLimitOptions().joinToString(",") { "${it.minutes}:${it.label}" })

    // Map
    val phonemes = listOf(
        phoneme("ini_b", PhonemeType.INITIAL, "b", "波"),
        phoneme("fin_a", PhonemeType.FINAL, "a"),
        phoneme("whl_zhi", PhonemeType.WHOLE, "zhi"),
        phoneme("ini_p", PhonemeType.INITIAL, "p"),
        phoneme("ini_b", PhonemeType.INITIAL, "b", "波"),
        phoneme("fin_o", PhonemeType.FINAL, "o")
    )
    val stats = mapOf(
        "ini_b" to PinyinMapProgress.PhonemeStat(4.0, 3),
        "ini_p" to PinyinMapProgress.PhonemeStat(3.6, 5),
        "fin_a" to PinyinMapProgress.PhonemeStat(2.444, 2),
        "fin_o" to PinyinMapProgress.PhonemeStat(4.5, 1)
    )
    val units = PinyinMapProgress.units(phonemes, stats)
    rows.add("M.units\t" + units.joinToString(";") { "${it.id}:${it.mastery}:${it.stars}:${it.level}:${it.mastered}:${it.practiced}" })
    val ms = PinyinMapProgress.summary(phonemes, stats)
    rows.add("M.summary\t${ms.learned},${ms.total},${ms.pct},INITIAL=${ms.byType[PhonemeType.INITIAL]?.learned}/${ms.byType[PhonemeType.INITIAL]?.total},FINAL=${ms.byType[PhonemeType.FINAL]?.learned}/${ms.byType[PhonemeType.FINAL]?.total},WHOLE=${ms.byType[PhonemeType.WHOLE]?.learned}/${ms.byType[PhonemeType.WHOLE]?.total}")

    for (r in rows) println(r)
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "emit") {
        emit()
        return
    }
    testReviewQueue()
    testHabitTracker()
    testPinyinMap()
    println("V3LogicCheck: passed=$passed failed=$failed")
    if (failed > 0) {
        kotlin.system.exitProcess(1)
    }
}
