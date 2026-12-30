package com.pinyinstar.engine

import com.pinyinstar.core.ItemType
import com.pinyinstar.data.PinyinRepository
import java.time.Instant
import java.time.ZoneId

/**
 * 错题 / 薄弱项间隔复习队列（Kotlin 移植自 Web 版 PinyinStarWeb/js/review-queue.js，PSReviewQueue-1.0）。
 *
 * 一条「答错 → 1 天后复习 → 答对 → 3 天后 → 答对 → 7 天后 → 答对 → 已巩固移出」的轻量间隔重复队列。
 * 数据只存在本机 [LearnerProfile.reviewQueue]，不联网、不上传。
 *
 * 与现有 [SM2Scheduler] 的分工（两套调度不打架）：
 *  - [SM2Scheduler] 继续负责 mastery / easeFactor / intervalDays / nextReviewAt，驱动 AdaptiveEngine 出题权重；
 *  - [ReviewQueue] 是额外的「错题到期清单」，口径严格对齐 Web 版（1/3/7 天三档、连续答对 3 次移出），
 *    只由 [onAnswer] 驱动、只读自己的 reviewQueue，不读写 LearnerState，也不修改 SM-2 的任何字段；
 *  - 两者在同一个作答点（MainActivity.submitJudgement）同步喂入，互不覆盖。
 *
 * 所有函数均为纯函数：不修改入参，返回新的 [LearnerProfile]（不可变拷贝）。
 */
object ReviewQueue {

    const val VERSION = "PSReviewQueue-1.0"
    const val DAY_MS: Long = 24L * 60L * 60L * 1000L

    /** 第 1 档 1 天、第 2 档 3 天、第 3 档 7 天；连续答对 3 次（stage 达到 length）即移出队列。 */
    val INTERVALS_DAYS: List<Int> = listOf(1, 3, 7)
    const val DEFAULT_SIZE = 8
    const val GEN_WHY = "复习"

    /**
     * 题项类别 → 可用题型（轮换顺序即数组顺序，与 JS TYPES_BY_KIND 一致）与示范音 key 前缀（AUDIO_PREFIX）。
     *  - SYLL  音节：TONE_DRILL / LISTEN_PICK / FOLLOW_READ，音频前缀 s_
     *  - PHON  声母/韵母/整体认读：LISTEN_PICK / READ_CARD，音频前缀 p_
     *  - HANZI 汉字：PICK_HANZI，音频前缀 h_
     *  - WORD  词语：FOLLOW_READ，音频前缀 w_
     */
    enum class ReviewKind(val audioPrefix: String, val itemTypes: List<ItemType>) {
        SYLL("s_", listOf(ItemType.TONE_DRILL, ItemType.LISTEN_PICK, ItemType.FOLLOW_READ)),
        PHON("p_", listOf(ItemType.LISTEN_PICK, ItemType.READ_CARD)),
        HANZI("h_", listOf(ItemType.PICK_HANZI)),
        WORD("w_", listOf(ItemType.FOLLOW_READ))
    }

    /** 数据集适配口：以实际索引判断题项类别、校验示范音是否存在（对应 JS 的 ds.syllableById / ds.hasAudio）。 */
    interface Catalog {
        fun kindOf(key: String): ReviewKind?
        fun hasAudio(kind: ReviewKind, key: String): Boolean
    }

    data class Candidate(val kind: ReviewKind, val itemTypes: List<ItemType>, val audioKey: String)

    /** 到期题项转成的可出题条目（对应 JS dueItems 返回的 { itemType, itemId, order, genWhy }）。 */
    data class DueItem(val itemType: ItemType, val itemId: String, val order: Int, val genWhy: String = GEN_WHY)

    /** [onAnswer] 的结果：新档案 + 更新后的条目；entry 为 null 表示「现在不在队列里」。 */
    data class Outcome(val profile: LearnerProfile, val entry: ReviewEntry?)

    data class ClearResult(val profile: LearnerProfile, val removed: Boolean)

    /**
     * 复习概览：dueCount / todayCount / total / nextDueAt
     *  - dueCount  此刻已到期的题项数（dueAt <= now）
     *  - todayCount 今天 23:59:59.999（本地时间）前到期的题项数（含已到期的）
     *  - total     队列里的题项总数（已巩固移出的不算）
     *  - nextDueAt 最近一个「还没到期」的题项的到期时间戳；没有则为 0
     */
    data class Summary(val dueCount: Int, val todayCount: Int, val total: Int, val nextDueAt: Long)

    /** 把外部传入的 key 规整成字符串（去首尾空白）；空 / null 返回 ''。 */
    fun cleanKey(key: String?): String = key?.trim().orEmpty()

    /**
     * 记录一次作答结果，推进 / 回退复习队列（与 JS onAnswer 同口径）。
     *  - correct=true 且队列无此项：什么都不做（不会把「一次答对」当成已加入复习），返回 entry = null；
     *  - 答错：不在队列则新建 {stage:0, dueAt: now+1天, addedAt: now, lastAt: now, wrong: 1}；
     *          已在队列则回退到第一档、wrong+1、dueAt = now+1天（保留原 addedAt）；
     *  - 答对且在队列：stage+1；若达到档位数（3）则移出队列并返回 null；
     *          否则 dueAt = now + INTERVALS_DAYS[stage] 天（stage=1 → 3 天，stage=2 → 7 天）。
     */
    fun onAnswer(
        profile: LearnerProfile,
        key: String?,
        correct: Boolean,
        now: Long = System.currentTimeMillis()
    ): Outcome {
        val k = cleanKey(key)
        if (k.isEmpty()) return Outcome(profile, null)
        val queue = profile.reviewQueue
        val entry = queue[k]

        if (!correct) {
            val next = if (entry == null) {
                ReviewEntry(
                    stage = 0,
                    dueAt = now + INTERVALS_DAYS[0] * DAY_MS,
                    addedAt = now,
                    lastAt = now,
                    wrong = 1
                )
            } else {
                entry.copy(
                    stage = 0,
                    wrong = safeCount(entry.wrong) + 1,
                    lastAt = now,
                    dueAt = now + INTERVALS_DAYS[0] * DAY_MS
                )
            }
            return Outcome(profile.copy(reviewQueue = queue + (k to next)), next)
        }

        // 答对：不在队列里则不做任何事
        if (entry == null) return Outcome(profile, null)
        val step = safeStage(entry.stage) + 1
        if (step >= INTERVALS_DAYS.size) {
            // 已连续通过 1 / 3 / 7 天三档复习：巩固完成，移出队列
            return Outcome(profile.copy(reviewQueue = queue - k), null)
        }
        val next = entry.copy(
            stage = step,
            lastAt = now,
            dueAt = now + INTERVALS_DAYS[step] * DAY_MS,
            wrong = safeCount(entry.wrong)
        )
        return Outcome(profile.copy(reviewQueue = queue + (k to next)), next)
    }

    /** 到期（dueAt <= now）的 itemKey 数组：按 dueAt 升序，dueAt 相同按 key 字典序。 */
    fun dueKeys(profile: LearnerProfile, now: Long = System.currentTimeMillis()): List<String> {
        val queue = profile.reviewQueue
        if (queue.isEmpty()) return emptyList()
        val rows = ArrayList<Pair<String, Long>>(queue.size)
        for ((key, entry) in queue) {
            val dueAt = dueAtOf(entry) ?: continue
            if (dueAt > now) continue
            rows.add(key to dueAt)
        }
        rows.sortWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
        return rows.map { it.first }
    }

    /** 与 JS `due()` 同义（保留 JS 命名，便于对照）。 */
    fun due(profile: LearnerProfile, now: Long = System.currentTimeMillis()): List<String> = dueKeys(profile, now)

    fun dueCount(profile: LearnerProfile, now: Long = System.currentTimeMillis()): Int = dueKeys(profile, now).size

    /** 某题项可用的题型与示范音 key；数据缺失 / 没有示范音时返回 null。 */
    fun candidatesFor(catalog: Catalog, key: String?): Candidate? {
        val k = cleanKey(key)
        if (k.isEmpty()) return null
        val kind = catalog.kindOf(k) ?: return null
        if (!catalog.hasAudio(kind, k)) return null
        return Candidate(kind, kind.itemTypes, kind.audioPrefix + k)
    }

    /**
     * 把到期的 itemKey 转成可出题条目 { itemType, itemId, order, genWhy: '复习' }：
     * 题型按「同类题项轮换」选取，并尽量避免与上一题同题型；数据缺失 / 无示范音的 key 直接跳过；
     * 最多返回 size 个（size 缺省 8，size <= 0 返回空列表）。
     */
    fun dueItems(
        profile: LearnerProfile,
        catalog: Catalog,
        now: Long = System.currentTimeMillis(),
        size: Int = DEFAULT_SIZE
    ): List<DueItem> {
        if (size <= 0) return emptyList()
        val out = ArrayList<DueItem>()
        val keys = dueKeys(profile, now)
        val cursor = HashMap<ReviewKind, Int>()
        var lastType: ItemType? = null
        for (key in keys) {
            if (out.size >= size) break
            val cand = candidatesFor(catalog, key) ?: continue
            val types = cand.itemTypes
            val idx = cursor[cand.kind] ?: 0
            cursor[cand.kind] = idx + 1
            var chosen: ItemType? = null
            for (a in types.indices) {
                val ty = types[(idx + a) % types.size]
                if (ty != lastType) {
                    chosen = ty
                    break
                }
            }
            val pick: ItemType = chosen ?: types[idx % types.size]
            lastType = pick
            out.add(DueItem(itemType = pick, itemId = key, order = out.size + 1))
        }
        return out
    }

    /** 复习概览，口径同 JS summary()。 */
    fun summary(profile: LearnerProfile, now: Long = System.currentTimeMillis()): Summary {
        val queue = profile.reviewQueue
        if (queue.isEmpty()) return Summary(0, 0, 0, 0L)
        val eodTs = endOfLocalDay(now)
        var dueCount = 0
        var todayCount = 0
        var total = 0
        var nextDueAt = 0L
        for ((_, entry) in queue) {
            val dueAt = dueAtOf(entry) ?: continue
            total += 1
            if (dueAt <= now) dueCount += 1
            if (dueAt <= eodTs) todayCount += 1
            if (dueAt > now && (nextDueAt == 0L || dueAt < nextDueAt)) nextDueAt = dueAt
        }
        return Summary(dueCount, todayCount, total, nextDueAt)
    }

    /** 把某个题项从复习队列里移除（例如答对巩固后已自动移出、或家长手动清掉）。 */
    fun clear(profile: LearnerProfile, key: String?): ClearResult {
        val k = cleanKey(key)
        if (k.isEmpty() || k !in profile.reviewQueue) return ClearResult(profile, false)
        return ClearResult(profile.copy(reviewQueue = profile.reviewQueue - k), true)
    }

    /** entry 的到期时间戳；结构损坏（dueAt 为哨兵值）返回 null，视为无效项。 */
    private fun dueAtOf(entry: ReviewEntry?): Long? {
        if (entry == null) return null
        if (entry.dueAt == ReviewEntry.NO_DUE) return null
        return entry.dueAt
    }

    private fun safeStage(v: Int): Int = if (v < 0) 0 else v

    private fun safeCount(v: Int): Int = if (v < 0) 0 else v

    /** 本地时区当天 23:59:59.999 的时间戳（对应 JS `eod.setHours(23, 59, 59, 999)`）。 */
    private fun endOfLocalDay(now: Long): Long {
        val zone = ZoneId.systemDefault()
        val nextDayStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return nextDayStart - 1L
    }
}

/**
 * [ReviewQueue.Catalog] 的仓储实现：以 pinyin_seed.json 的真实索引判断题项类别，并校验示范音存在。
 * 对应 JS：kindOf 依次查 syllableById → phonemeById → hanziById → wordById；hasAudio 校验音频 key。
 * Android 的音频 id 形如 cmn_ba1，因此这里按各类题项自身的 audioId 查 audio_assets 索引。
 */
class RepositoryReviewCatalog(private val repository: PinyinRepository) : ReviewQueue.Catalog {

    override fun kindOf(key: String): ReviewQueue.ReviewKind? {
        if (key.isEmpty()) return null
        if (repository.getSyllable(key) != null) return ReviewQueue.ReviewKind.SYLL
        if (repository.getPhoneme(key) != null) return ReviewQueue.ReviewKind.PHON
        if (repository.getHanzi(key) != null) return ReviewQueue.ReviewKind.HANZI
        if (repository.getWord(key) != null) return ReviewQueue.ReviewKind.WORD
        return null
    }

    override fun hasAudio(kind: ReviewQueue.ReviewKind, key: String): Boolean {
        val audioId: String? = when (kind) {
            ReviewQueue.ReviewKind.SYLL -> repository.getSyllable(key)?.audioId
            ReviewQueue.ReviewKind.PHON -> repository.getPhoneme(key)?.audioId
            // JS 汉字示范音 key 为 h_<hzId>；Android 复用示例音节的真人音节包，故查其音节的 audioId。
            ReviewQueue.ReviewKind.HANZI ->
                repository.getHanzi(key)?.syllableId?.let { repository.getSyllable(it)?.audioId }
            ReviewQueue.ReviewKind.WORD -> repository.getWord(key)?.audioId
        }
        if (audioId.isNullOrBlank()) return false
        return repository.getAudioAsset(audioId) != null
    }
}
