package com.pinyinstar.engine

import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.Hanzi
import com.pinyinstar.core.ItemType
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.LearnerState
import com.pinyinstar.core.LessonItem
import com.pinyinstar.core.LessonQuestion
import com.pinyinstar.core.Phoneme
import com.pinyinstar.core.Syllable
import com.pinyinstar.core.Thresholds
import com.pinyinstar.data.PinyinRepository
import java.util.Random
import kotlin.math.abs
import kotlin.math.max

/**
 * 自适应自动出题引擎。
 *
 * 闭环：按 SM-2 紧迫度、错音标签命中数、近 3 次答错率、课程难度带衰减进行权重采样；
 * 题型依据掌握度 / 上次失败标签 / 连续正确数选择；客观题干扰项取自最小对立对池，
 * 正确答案完全由本地数据确定；规则模板始终兜底，端侧 LLM 只做温柔题干包装与错因说明。
 */
class AdaptiveEngine(
    private val repository: PinyinRepository,
    private val rules: PinyinRules,
    private val scheduler: SM2Scheduler = SM2Scheduler(),
    private val enhancer: LlmQuestionEnhancer = LlmQuestionEnhancer(),
    private val seed: Long = DEFAULT_SEED
) {
    companion object {
        const val DEFAULT_SEED = 20261230L
        const val STROKE_TEMPLATE_PREFIX = EngineMarkers.STROKE_TEMPLATE_PREFIX
        const val MAX_OPTIONS = 4
        private const val FNV_OFFSET = -3750763034362895579L // 0xcbf29ce484222325L 的有符号补码
        private const val FNV_PRIME = 1099511628211L          // 0x100000001b3L
        private val QUOTED_ID = Regex("\"([^\"]+)\"")

        /** 从 TRACE 题的 explanation 中提取笔顺模板 JSON（存在时）。 */
        fun strokeTemplateOf(question: LessonQuestion): String? {
            val text = question.explanation ?: return null
            if (!text.startsWith(STROKE_TEMPLATE_PREFIX)) return null
            return text.removePrefix(STROKE_TEMPLATE_PREFIX).substringBefore('\n').takeIf { it.isNotBlank() }
        }
    }

    /** 记录最近 3 次作答结果，用于“近 3 次答错率”计算。 */
    private val recentOutcomes = LinkedHashMap<String, ArrayDeque<Boolean>>()

    /**
     * 出题主入口：相同 states + lessonId + seed 产生稳定输出。
     *
     * @param focusItemIds 复习模式（V3 错题间隔复习队列）：非 null 时只从这些题项 itemId（如 ini_b / syl_ba1）
     *   对应的 lesson_items 里出题（跨关卡取全部题型变体；种子数据里没有的按类别合成一题）；
     *   为 null 时保持原有按关卡 / 每日挑战的候选池逻辑不变。
     */
    @Synchronized
    fun nextQuestion(
        states: Map<String, LearnerState>,
        lessonId: String?,
        focusItemIds: Set<String>? = null
    ): LessonQuestion {
        val random = deterministicRandom(states, lessonId)
        val candidates = if (focusItemIds != null) {
            reviewCandidates(focusItemIds)
        } else {
            candidatesFor(lessonId, states)
        }
        if (candidates.isEmpty()) return fallbackQuestion(lessonId)

        val bandCenter = difficultyBandCenter(lessonId)
        val scored = candidates.map { item ->
            val state = states[item.itemId] ?: LearnerState(itemId = item.itemId)
            val resolved = resolve(item, lessonId)
            val weight = samplingWeight(state, item, resolved.difficulty, bandCenter)
            item to (weight * (1.0 + random.nextDouble() * 1e-6))
        }
        val chosen = weightedPick(scored, random)
        val state = states[chosen.itemId] ?: LearnerState(itemId = chosen.itemId)
        val resolved = resolve(chosen, lessonId)
        val built = buildQuestion(chosen, resolved, state)
        return enhancer.enhance(built, rules, repository)
    }

    /** 记录一次作答并推进 SM-2 状态，同时通知 LLM 增强器做答错触发。 */
    @Synchronized
    fun recordResult(state: LearnerState, judgement: Judgement, latencyMs: Long): LearnerState {
        val history = recentOutcomes.getOrPut(judgement.itemId) { ArrayDeque() }
        history.addLast(judgement.passed)
        while (history.size > 3) history.removeFirst()
        enhancer.notifyResult(judgement.passed)
        return scheduler.update(state, judgement, latencyMs)
    }

    /** 清空近期作答历史，保证测试用例间互不干扰。 */
    @Synchronized
    fun clearHistory() = recentOutcomes.clear()

    /** 获取某题（TRACE）的笔顺模板；优先读取题目携带的标记，其次回查字表。 */
    fun strokeTemplateFor(question: LessonQuestion): String? =
        strokeTemplateOf(question) ?: strokeTemplateFor(question.item.itemId)

    /** 按 itemId 从分级字表取笔顺模板 JSON。 */
    fun strokeTemplateFor(itemId: String): String? = repository.getHanzi(itemId)?.strokeOrderJson

    /**
     * 权重采样公式：
     * SM2_urgency × (1 + 2.0 × 命中错音标签数) × (1 + 0.5 × 近3次答错率) × 课程难度带衰减
     */
    fun samplingWeight(
        state: LearnerState,
        item: LessonItem,
        itemDifficulty: Int,
        bandCenter: Double
    ): Double {
        val urgency = sm2Urgency(state)
        val tagHits = state.errorTags.count { it in SM2Scheduler.KNOWN_TAGS }
        val failureRate = recentErrorRateFor(state)
        val bandDecay = 1.0 / (1.0 + 0.35 * abs(itemDifficulty - bandCenter))
        return urgency * (1.0 + 2.0 * tagHits) * (1.0 + 0.5 * failureRate) * bandDecay
    }

    /** SM-2 紧迫度：掌握度越低、重复间隔越短越紧急；到期项额外加权。 */
    fun sm2Urgency(state: LearnerState): Double {
        val base = (1.0 + (5 - state.mastery.coerceIn(0, 5)) * 0.2) / (1.0 + max(0, state.intervalDays))
        // 不依赖墙钟：间隔归零（答错重置）即视为待立即复习。
        val dueBonus = if (state.intervalDays == 0 && state.nextReviewAt > 0L) 1.25 else 1.0
        val unseenBonus = if (state.attemptCount == 0) 1.15 else 1.0
        return base * dueBonus * unseenBonus
    }

    /** 近 3 次答错率：优先使用引擎内记录的真实作答，否则由状态确定性估算。 */
    fun recentErrorRateFor(state: LearnerState): Double {
        val history = recentOutcomes[state.itemId]
        if (!history.isNullOrEmpty()) {
            return history.count { !it } / history.size.toDouble()
        }
        if (state.attemptCount == 0) return 0.0
        val tagSignal = state.errorTags.count { it in SM2Scheduler.KNOWN_TAGS }.coerceAtMost(3) / 3.0
        val masterySignal = (5 - state.mastery.coerceIn(0, 5)) / 5.0
        return (0.6 * tagSignal + 0.4 * masterySignal).coerceIn(0.0, 1.0)
    }

    /** 连续正确数：优先由真实历史尾部统计，否则按掌握度与作答次数估算。 */
    fun consecutiveCorrectFor(state: LearnerState): Int {
        val history = recentOutcomes[state.itemId]
        if (!history.isNullOrEmpty()) {
            var streak = 0
            for (i in history.size - 1 downTo 0) {
                if (!history[i]) break
                streak++
            }
            return streak
        }
        return if (state.mastery >= 3 && state.attemptCount >= 3) state.mastery - 2 else 0
    }

    /** 按掌握度 / 上次失败类型 / 连续正确数决定优先题型集合。 */
    fun preferredTypes(state: LearnerState, consecutiveCorrect: Int = consecutiveCorrectFor(state)): Set<ItemType> {
        val tags = state.errorTags.toSet()
        return when {
            ErrorTags.STROKE_ORDER in tags -> setOf(ItemType.TRACE, ItemType.PICK_HANZI)
            ErrorTags.TONE_ERROR in tags || ErrorTags.LOW_CONFIDENCE in tags ->
                setOf(ItemType.FOLLOW_READ, ItemType.TONE_DRILL)
            tags.any { it in setOf(ErrorTags.RETROFLEX, ErrorTags.INITIAL_CONFUSION, ErrorTags.FINAL_CONFUSION,
                ErrorTags.U_VS_U, ErrorTags.FRONT_BACK_NASAL) } ->
                setOf(ItemType.LISTEN_PICK, ItemType.BLEND, ItemType.FOLLOW_READ)
            consecutiveCorrect >= 2 || state.mastery >= Thresholds.MASTERY_PASS ->
                setOf(ItemType.FOLLOW_READ, ItemType.TRACE, ItemType.PICK_HANZI, ItemType.LISTEN_PICK)
            state.attemptCount == 0 || state.mastery == 0 ->
                setOf(ItemType.READ_CARD, ItemType.LISTEN_PICK, ItemType.BLEND, ItemType.TONE_DRILL)
            else -> setOf(ItemType.READ_CARD, ItemType.BLEND, ItemType.FOLLOW_READ, ItemType.TONE_DRILL)
        }
    }

    private fun candidatesFor(lessonId: String?, states: Map<String, LearnerState>): List<LessonItem> {
        val base = if (lessonId == null) {
            repository.lessonItems()
        } else {
            repository.lessonItemsFor(lessonId)
        }
        if (lessonId == null) return base
        // 跨关卡错音复习：曾出错的条目即使属于别的关卡也会进入候选池，由难度带衰减控制影响。
        val errorItemIds = states.filter { (_, s) ->
            s.errorTags.any { it in SM2Scheduler.KNOWN_TAGS && it != ErrorTags.LOW_CONFIDENCE }
        }.keys
        val reviewItems = repository.lessonItems().filter { it.itemId in errorItemIds && it.lessonId != lessonId }
        val combined = (base + reviewItems).distinctBy { it.id }
        val preferred = preferredTypesForCandidates(combined, states)
        val preferredPool = combined.filter { it.itemType in preferred }
        return if (preferredPool.isNotEmpty()) preferredPool else combined
    }

    /**
     * 复习模式候选池：只用 focusItemIds（题项 itemId）对应的题项，跨关卡收集全部题型变体；
     * 种子数据的 lesson_items 里没有该题项时，按类别合成一题（音节→TONE_DRILL、拼音→LISTEN_PICK、
     * 汉字→PICK_HANZI、词语→FOLLOW_READ，与 review-queue.js 的 TYPES_BY_KIND 首选题型一致）。
     */
    private fun reviewCandidates(focusItemIds: Set<String>): List<LessonItem> {
        if (focusItemIds.isEmpty()) return emptyList()
        val byItemId = repository.lessonItems().groupBy { it.itemId }
        val out = ArrayList<LessonItem>()
        for (key in focusItemIds) {
            val existing = byItemId[key]
            if (!existing.isNullOrEmpty()) {
                out.addAll(existing)
            } else {
                synthesizeReviewItem(key)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun synthesizeReviewItem(itemId: String): LessonItem? {
        val type = when {
            repository.getSyllable(itemId) != null -> ItemType.TONE_DRILL
            repository.getPhoneme(itemId) != null -> ItemType.LISTEN_PICK
            repository.getHanzi(itemId) != null -> ItemType.PICK_HANZI
            repository.getWord(itemId) != null -> ItemType.FOLLOW_READ
            else -> return null
        }
        return LessonItem(id = "review_$itemId", lessonId = "", itemType = type, itemId = itemId, order = 0)
    }

    /** 依据每个候选条目自身状态与总体最紧急错音状态确定题型偏好。 */
    private fun preferredTypesForCandidates(
        items: List<LessonItem>,
        states: Map<String, LearnerState>
    ): Set<ItemType> {
        val urgentError = states.values.firstOrNull { s ->
            s.errorTags.any { it in SM2Scheduler.KNOWN_TAGS && it != ErrorTags.LOW_CONFIDENCE }
        }
        return if (urgentError != null) preferredTypes(urgentError) else emptySet()
    }

    private fun difficultyBandCenter(lessonId: String?): Double =
        lessonId?.let { repository.getLesson(it) }?.unit?.toDouble() ?: 2.5

    private fun weightedPick(
        scored: List<Pair<LessonItem, Double>>,
        random: Random
    ): LessonItem {
        val total = scored.sumOf { max(1e-6, it.second) }
        var cursor = random.nextDouble() * total
        for ((item, weight) in scored) {
            cursor -= max(1e-6, weight)
            if (cursor <= 0.0) return item
        }
        return scored.last().first
    }

    /** 同一 states + 固定 seed → 同一 Random 序列。 */
    private fun deterministicRandom(states: Map<String, LearnerState>, lessonId: String?): Random {
        var hash = FNV_OFFSET xor seed
        fun mix(value: Long) {
            hash = (hash xor value) * FNV_PRIME
        }
        fun mix(value: String) {
            for (ch in value) mix(ch.code.toLong())
        }
        mix(lessonId.orEmpty())
        for (key in states.keys.sorted()) {
            val s = states[key] ?: continue
            mix(key)
            mix(s.itemId)
            mix(s.mastery.toLong())
            mix(s.intervalDays.toLong())
            mix(s.attemptCount.toLong())
            mix(s.avgLatencyMs)
            mix(s.easeFactor.toBits())
            for (tag in s.errorTags.sorted()) mix(tag)
        }
        return Random(hash)
    }

    // ---- 题目构建 ----

    private data class Resolved(
        val targetText: String,
        val targetAudioId: String?,
        val plain: String?,
        val tone: Int?,
        val toneMark: String?,
        val groupId: String,
        val difficulty: Int,
        val strokeOrderJson: String? = null,
        val hanziChar: String? = null
    )

    private fun resolve(item: LessonItem, lessonId: String?): Resolved {
        val unit = lessonId?.let { repository.getLesson(it) }?.unit ?: 2
        return when {
            item.itemId.startsWith("ini_") || item.itemId.startsWith("fin_") || item.itemId.startsWith("whl_") -> {
                val p = repository.getPhoneme(item.itemId)
                if (p != null) {
                    Resolved(
                        targetText = p.display.ifBlank { p.code },
                        targetAudioId = p.audioId,
                        plain = rules.stripToneMarks(p.code),
                        tone = null,
                        toneMark = null,
                        groupId = p.groupId,
                        difficulty = unit.coerceIn(1, 5)
                    )
                } else unitResolved(unit)
            }
            item.itemId.startsWith("syl_") -> {
                val s = repository.getSyllable(item.itemId)
                if (s != null) {
                    val initialGroup = s.initialId.let { repository.getPhoneme(it)?.groupId }.orEmpty()
                    val exampleLevel = s.exampleHanziId.let { repository.getHanzi(it)?.level } ?: 3
                    Resolved(
                        targetText = s.toneMark.ifBlank { s.plain },
                        targetAudioId = s.audioId,
                        plain = s.plain,
                        tone = s.tone,
                        toneMark = s.toneMark.ifBlank { s.plain },
                        groupId = initialGroup,
                        difficulty = ((exampleLevel + 3) / 3).coerceIn(1, 5)
                    )
                } else unitResolved(unit)
            }
            item.itemId.startsWith("hz_") -> {
                val h = repository.getHanzi(item.itemId)
                if (h != null) {
                    val s = repository.getSyllable(h.syllableId)
                    val initialGroup = s?.initialId?.let { repository.getPhoneme(it)?.groupId }.orEmpty()
                    Resolved(
                        targetText = h.char,
                        targetAudioId = s?.audioId,
                        plain = s?.plain,
                        tone = s?.tone,
                        toneMark = s?.toneMark,
                        groupId = initialGroup,
                        difficulty = ((h.level + 3) / 3).coerceIn(1, 5),
                        strokeOrderJson = h.strokeOrderJson,
                        hanziChar = h.char
                    )
                } else unitResolved(unit)
            }
            else -> {
                val w = repository.getWord(item.itemId)
                if (w != null) {
                    // 词语型跟读：取首字音节作为声调/拼写目标，保证 FOLLOW_READ 总有 targetTone / targetPlain。
                    val firstHanziId = QUOTED_ID.find(w.hanziIdsJson)?.groupValues?.get(1)
                    val firstSyllable = firstHanziId?.let { repository.getHanzi(it)?.syllableId }
                        ?.let { repository.getSyllable(it) }
                    Resolved(
                        targetText = w.text,
                        targetAudioId = w.audioId,
                        plain = firstSyllable?.plain,
                        tone = firstSyllable?.tone,
                        toneMark = firstSyllable?.toneMark,
                        groupId = firstSyllable?.initialId?.let { repository.getPhoneme(it)?.groupId }.orEmpty(),
                        difficulty = unit.coerceIn(1, 5)
                    )
                } else unitResolved(unit)
            }
        }
    }

    private fun unitResolved(unit: Int) = Resolved(
        targetText = "b",
        targetAudioId = null,
        plain = null,
        tone = null,
        toneMark = null,
        groupId = "grp_bp",
        difficulty = unit.coerceIn(1, 5)
    )

    private fun buildQuestion(item: LessonItem, resolved: Resolved, state: LearnerState): LessonQuestion {
        val random = deterministicRandom(mapOf(state.itemId to state), item.id)
        val tags = state.errorTags.filter { it in SM2Scheduler.KNOWN_TAGS }
        val diagnosis = tags.firstOrNull()?.let { JudgementDomain.hintFor(it) }

        val objective = when (item.itemType) {
            ItemType.READ_CARD, ItemType.LISTEN_PICK, ItemType.TONE_DRILL,
            ItemType.BLEND, ItemType.PICK_HANZI -> true
            else -> false
        }
        val options = if (objective) optionsFor(item, resolved, random) else emptyList()
        val correctOption = if (objective) resolved.targetText else null
        val promptText = promptFor(item.itemType, resolved, tags)
        val explanation = if (item.itemType == ItemType.TRACE && resolved.strokeOrderJson != null) {
            STROKE_TEMPLATE_PREFIX + resolved.strokeOrderJson
        } else {
            diagnosis
        }

        return LessonQuestion(
            item = item,
            targetText = resolved.targetText,
            targetAudioId = resolved.targetAudioId,
            promptText = promptText,
            options = options,
            correctOption = correctOption,
            targetTone = resolved.tone,
            targetPlain = resolved.plain,
            explanation = explanation,
            difficulty = resolved.difficulty
        )
    }

    /** 规则模板兜底题干：温柔儿童语气。 */
    private fun promptFor(type: ItemType, resolved: Resolved, tags: List<String>): String {
        val target = resolved.targetText
        val base = when (type) {
            ItemType.LISTEN_PICK -> "听一听，哪个是 $target 呀？"
            ItemType.READ_CARD -> "看一看，跟着小嘴巴读一读「$target」吧～"
            ItemType.TONE_DRILL -> "听一听，「${resolved.toneMark ?: target}」是第几声呀？"
            ItemType.BLEND -> "把声母和韵母轻轻拼起来，哪个是 $target 呀？"
            ItemType.FOLLOW_READ -> "跟着读一读「${resolved.toneMark ?: target}」，把声调读得甜甜的～"
            ItemType.PICK_HANZI -> "看图找一找，哪个字读「${resolved.toneMark ?: target}」呀？"
            ItemType.TRACE -> "用小手指沿着笔顺，慢慢描一描「$target」吧～"
        }
        return if (tags.isNotEmpty() && ErrorTags.LOW_CONFIDENCE !in tags) {
            "$base 上次有一点点小混淆，不着急哦～"
        } else {
            base
        }
    }

    /** 干扰项来自 PinyinRepository.getConfusableGroup 最小对立对池，并保证唯一。 */
    private fun optionsFor(item: LessonItem, resolved: Resolved, random: Random): List<String> {
        val target = resolved.targetText
        if (item.itemType == ItemType.TONE_DRILL && resolved.plain != null) {
            val tones = (1..4).map { rules.markTone(resolved.plain, it) }
                .filter { it.isNotBlank() && it != target }
                .distinct()
                .shuffled(random)
                .take(MAX_OPTIONS - 1)
            return (listOf(target) + tones).shuffled(random)
        }

        val groupPool = repository.getConfusableGroup(resolved.groupId)
        val fromGroup = groupPool.mapNotNull { displayFor(it, item, resolved) }
            .filter { it != target }
            .distinct()
            .shuffled(random)
        val distractors = ArrayList<String>()
        for (candidate in fromGroup) {
            if (distractors.size >= MAX_OPTIONS - 1) break
            distractors.add(candidate)
        }
        if (distractors.size < MAX_OPTIONS - 1) {
            for (fallback in sameKindPool(item, resolved)) {
                if (distractors.size >= MAX_OPTIONS - 1) break
                if (fallback != target && fallback !in distractors) distractors.add(fallback)
            }
        }
        return (listOf(target) + distractors.take(MAX_OPTIONS - 1)).shuffled(random)
    }

    private fun displayFor(phoneme: Phoneme, item: LessonItem, resolved: Resolved): String? = when {
        item.itemId.startsWith("ini_") || item.itemId.startsWith("fin_") || item.itemId.startsWith("whl_") ->
            phoneme.display.ifBlank { phoneme.code }
        item.itemType == ItemType.PICK_HANZI || item.itemId.startsWith("hz_") ->
            hanziForPhoneme(phoneme, resolved)
        else -> {
            // 音节题：在同组声母与同一已选韵母的合法拼合中取最小对立对
            val finalCode = resolved.plain?.let { rules.splitSyllable(it).second }
            if (finalCode.isNullOrBlank()) null
            else {
                val written = rules.applyURule(phoneme.code, finalCode)
                val candidate = phoneme.code + written
                val (ini, fin) = rules.splitSyllable(candidate)
                if (rules.isValidCombination(ini, fin)) candidate else null
            }
        }
    }

    private fun hanziForPhoneme(phoneme: Phoneme, resolved: Resolved): String? {
        val requestedTone = resolved.tone
        return repository.hanzi().firstOrNull { h ->
            val s = repository.getSyllable(h.syllableId) ?: return@firstOrNull false
            val (ini, _) = rules.splitSyllable(s.plain)
            ini == phoneme.code && (requestedTone == null || s.tone == requestedTone)
        }?.char
    }

    /** 最小对立对不足时的同类补充池（仍限定本地分级字表）。 */
    private fun sameKindPool(item: LessonItem, resolved: Resolved): List<String> = when {
        item.itemId.startsWith("ini_") || item.itemId.startsWith("fin_") || item.itemId.startsWith("whl_") ->
            repository.phonemes().filter { it.type == repository.getPhoneme(item.itemId)?.type }
                .map { it.display.ifBlank { it.code } }
        item.itemId.startsWith("hz_") || item.itemType == ItemType.PICK_HANZI ->
            repository.hanzi().filter { (repository.getSyllable(it.syllableId)?.tone ?: -1) == resolved.tone }
                .map { it.char }
        else -> repository.syllables()
            .filter { it.tone == resolved.tone && rules.splitSyllable(it.plain).second == rules.splitSyllable(resolved.plain.orEmpty()).second }
            .map { it.toneMark.ifBlank { it.plain } }
    }

    /** 数据为空或课程不存在时的安全兜底题。 */
    private fun fallbackQuestion(lessonId: String?): LessonQuestion = LessonQuestion(
        item = LessonItem(id = "fallback", lessonId = lessonId.orEmpty(), itemType = ItemType.READ_CARD,
            itemId = "ini_b", order = 0),
        targetText = "b",
        targetAudioId = repository.getPhoneme("ini_b")?.audioId,
        promptText = "听一听，哪个是 b 呀？",
        options = listOf("b", "p"),
        correctOption = "b",
        difficulty = 1
    )
}
