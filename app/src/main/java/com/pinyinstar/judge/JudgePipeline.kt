package com.pinyinstar.judge

import com.pinyinstar.core.AsrJudgePort
import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.ItemType
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.LessonItem
import com.pinyinstar.core.LessonQuestion
import com.pinyinstar.core.StrokeJudgePort
import com.pinyinstar.core.ToneScorerPort
import com.pinyinstar.engine.EngineMarkers
import com.pinyinstar.engine.JudgementDomain
import com.pinyinstar.engine.PinyinRules
import com.pinyinstar.engine.fromBlend
import com.pinyinstar.engine.fromExact
import com.pinyinstar.engine.fromFollowRead
import com.pinyinstar.engine.fromTrace

/**
 * 离线自动判题总入口，按 [ItemType] 分派至各判分端口与聚合器。
 * 全程 try/catch 兜底，任何异常都返回安全的 needReview Judgement，绝不崩溃。
 */
object JudgePipeline {

    const val DEFAULT_SAMPLE_RATE = 16000

    fun judge(
        item: LessonItem,
        question: LessonQuestion,
        pcm: ShortArray?,
        userStrokes: List<List<Pair<Float, Float>>>?,
        exactAnswer: String?,
        rules: PinyinRules,
        toneScorer: ToneScorerPort,
        asrJudge: AsrJudgePort,
        strokeJudge: StrokeJudgePort
    ): Judgement = try {
        when (item.itemType) {
            ItemType.READ_CARD -> Judgement(itemId = item.id, passed = true, score = 100)

            ItemType.LISTEN_PICK, ItemType.PICK_HANZI, ItemType.TONE_DRILL -> {
                val correctTarget = question.correctOption ?: question.targetText
                val answer = exactAnswer?.trim().orEmpty()
                val correct = answer.isNotEmpty() && answer.equals(correctTarget.trim(), ignoreCase = true)
                fromExact(item.id, correct, objectiveErrorTags(correctTarget, answer, rules))
            }

            ItemType.BLEND -> fromBlend(
                itemId = item.id,
                targetPlain = question.targetPlain ?: question.targetText,
                userPlain = exactAnswer.orEmpty(),
                rules = rules
            )

            ItemType.FOLLOW_READ -> judgeFollowRead(
                item, question, pcm, rules, toneScorer, asrJudge
            )

            ItemType.TRACE -> judgeTrace(item, question, userStrokes, exactAnswer, strokeJudge)
        }
    } catch (_: Throwable) {
        safeReview(item.id)
    }

    private fun judgeFollowRead(
        item: LessonItem,
        question: LessonQuestion,
        pcm: ShortArray?,
        rules: PinyinRules,
        toneScorer: ToneScorerPort,
        asrJudge: AsrJudgePort
    ): Judgement {
        val audio = pcm
        if (audio == null || audio.isEmpty()) return safeReview(item.id)

        val targetTone = question.targetTone ?: 0
        val targetPlain = question.targetPlain ?: rules.stripToneMarks(question.targetText)
        val toneScore = if (targetTone in 1..4) {
            toneScorer.score(audio, DEFAULT_SAMPLE_RATE, targetTone)
        } else {
            100f
        }
        val (phoneScore, asrTags) = asrJudge.score(audio, DEFAULT_SAMPLE_RATE, targetPlain)

        // ToneScorer 有效帧不足返回 0 分，或 ASR 低置信/过短：统一走 needReview
        if (toneScore <= 0f || phoneScore <= 0f || ErrorTags.LOW_CONFIDENCE in asrTags) {
            return Judgement(
                itemId = item.id,
                passed = false,
                score = 0,
                toneScore = toneScore.coerceIn(0f, 100f),
                phoneScore = phoneScore.coerceIn(0f, 100f),
                errorTags = listOf(ErrorTags.LOW_CONFIDENCE),
                needReview = true,
                nextHint = JudgementDomain.hintFor(ErrorTags.LOW_CONFIDENCE)
            )
        }
        val base = fromFollowRead(item.id, toneScore, phoneScore, targetTone, targetPlain)
        val extraTags = asrTags.filter { it != ErrorTags.LOW_CONFIDENCE }
        return if (extraTags.isEmpty()) base else base.copy(errorTags = (base.errorTags + extraTags).distinct())
    }

    private fun judgeTrace(
        item: LessonItem,
        question: LessonQuestion,
        userStrokes: List<List<Pair<Float, Float>>>?,
        exactAnswer: String?,
        strokeJudge: StrokeJudgePort
    ): Judgement {
        val template = traceTemplate(question, exactAnswer)
        if (template.isNullOrBlank() || userStrokes.isNullOrEmpty()) return safeReview(item.id)
        val score = strokeJudge.score(userStrokes, template)
        // fromTrace 在低于及格线时自动标记 STROKE_ORDER
        return fromTrace(item.id, score)
    }

    /** 优先读取题目 explanation 中的 STROKE_TEMPLATE: 标记，其次允许 exactAnswer 直接携带模板。 */
    private fun traceTemplate(question: LessonQuestion, exactAnswer: String?): String? {
        val explanation = question.explanation.orEmpty()
        if (explanation.startsWith(EngineMarkers.STROKE_TEMPLATE_PREFIX)) {
            return explanation.removePrefix(EngineMarkers.STROKE_TEMPLATE_PREFIX)
                .substringBefore('\n').trim().takeIf { it.isNotBlank() }
        }
        val answer = exactAnswer?.trim().orEmpty()
        return when {
            answer.isEmpty() -> null
            answer.startsWith(EngineMarkers.STROKE_TEMPLATE_PREFIX) ->
                answer.removePrefix(EngineMarkers.STROKE_TEMPLATE_PREFIX).trim().takeIf { it.isNotBlank() }
            answer.startsWith('[') -> answer
            else -> null
        }
    }

    /** 客观题错因诊断：仅当目标与作答均为拼音串时调用 PinyinRules。 */
    private fun objectiveErrorTags(target: String, answer: String, rules: PinyinRules): List<String> {
        if (answer.isEmpty() || target.isEmpty()) return emptyList()
        if (!isPinyinLike(target) || !isPinyinLike(answer)) return emptyList()
        val tag = rules.errorTagFor(target, answer)
        return if (tag.isBlank()) emptyList() else listOf(tag)
    }

    private fun isPinyinLike(value: String): Boolean =
        PINYIN_LIKE.matches(value.trim())

    private fun safeReview(itemId: String): Judgement = Judgement(
        itemId = itemId,
        passed = false,
        score = 0,
        errorTags = listOf(ErrorTags.LOW_CONFIDENCE),
        needReview = true,
        nextHint = JudgementDomain.hintFor(ErrorTags.LOW_CONFIDENCE)
    )

    private val PINYIN_LIKE = Regex(
        "^[a-zA-ZüÜvVāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜ\\s]+$"
    )
}

/** 与 [JudgePipeline.judge] 等价的顶层便捷入口。 */
fun judge(
    item: LessonItem,
    question: LessonQuestion,
    pcm: ShortArray?,
    userStrokes: List<List<Pair<Float, Float>>>?,
    exactAnswer: String?,
    rules: PinyinRules,
    toneScorer: ToneScorerPort,
    asrJudge: AsrJudgePort,
    strokeJudge: StrokeJudgePort
): Judgement = JudgePipeline.judge(
    item, question, pcm, userStrokes, exactAnswer, rules, toneScorer, asrJudge, strokeJudge
)
