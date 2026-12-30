package com.pinyinstar.engine

import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.Thresholds
import kotlin.math.roundToInt

/**
 * 判分域常量与儿童友好提示文案。
 * 所有判分结论只由规则与阈值产生，端侧 LLM 只能提供展示性说明，不参与分数或正确答案决策。
 */
object JudgementDomain {
    /** ASR 置信度低于此值视为“没听清”，不应惩罚儿童掌握度。 */
    const val LOW_CONFIDENCE_SCORE = 40f

    const val MAX_SCORE = 100
    const val MIN_SCORE = 0

    /** 跟读评分中声调与声韵各占一半。 */
    const val TONE_WEIGHT = 0.5f
    const val PHONE_WEIGHT = 0.5f

    val ERROR_TAG_PRIORITY: List<String> = listOf(
        ErrorTags.LOW_CONFIDENCE,
        ErrorTags.TONE_ERROR,
        ErrorTags.RETROFLEX,
        ErrorTags.FRONT_BACK_NASAL,
        ErrorTags.U_VS_U,
        ErrorTags.INITIAL_CONFUSION,
        ErrorTags.FINAL_CONFUSION,
        ErrorTags.STROKE_ORDER
    )

    fun hintFor(tag: String): String = when (tag) {
        ErrorTags.TONE_ERROR -> "声调有一点点跑调，跟着示范慢慢再读一次吧～"
        ErrorTags.RETROFLEX -> "翘舌音要把舌尖轻轻卷起来，再试一次哦～"
        ErrorTags.FRONT_BACK_NASAL -> "前鼻音和后鼻音要分开，留意尾巴有没有回音呀～"
        ErrorTags.U_VS_U -> "u 和 ü 长得像双胞胎，看看小嘴巴有没有撅圆～"
        ErrorTags.INITIAL_CONFUSION -> "这两个声母很容易混，先听一听再慢慢念～"
        ErrorTags.FINAL_CONFUSION -> "韵母差一点点，把嘴巴张到位再来一次～"
        ErrorTags.STROKE_ORDER -> "笔顺要一笔一笔来，沿着小箭头描一描吧～"
        ErrorTags.LOW_CONFIDENCE -> "声音有点小，靠近话筒再读一遍，不着急～"
        else -> "没关系，跟着示范再试一次，你一定可以～"
    }
}

/** 引擎内部共享的结构化载荷标记（CoreContracts 未设专用字段时使用）。 */
object EngineMarkers {
    const val STROKE_TEMPLATE_PREFIX = "STROKE_TEMPLATE:"
}

/**
 * 判分聚合器：把跟读、精确拼读、混合比对、描红等不同端口的结果统一为 [Judgement]。
 * 顶层函数定义于 com.pinyinstar.engine 包，避免与 core.Judgement 数据类同名冲突。
 */

/** 跟读评测：合成声调分与声韵分，低置信度时不判失败惩罚而是标记需复听。 */
fun fromFollowRead(
    itemId: String,
    toneScore: Float,
    phoneScore: Float,
    targetTone: Int,
    targetPlain: String
): Judgement {
    val safeTone = toneScore.coerceIn(0f, 100f)
    val safePhone = phoneScore.coerceIn(0f, 100f)
    val targetValid = targetPlain.isNotBlank() && targetTone in 0..4
    val lowConfidence = !targetValid ||
        toneScore < 0f || phoneScore < 0f ||
        safePhone < JudgementDomain.LOW_CONFIDENCE_SCORE ||
        (safeTone < JudgementDomain.LOW_CONFIDENCE_SCORE && safePhone < JudgementDomain.LOW_CONFIDENCE_SCORE)

    if (lowConfidence) {
        return Judgement(
            itemId = itemId,
            passed = false,
            score = 0,
            toneScore = safeTone,
            phoneScore = safePhone,
            errorTags = listOf(ErrorTags.LOW_CONFIDENCE),
            needReview = true,
            nextHint = JudgementDomain.hintFor(ErrorTags.LOW_CONFIDENCE)
        )
    }

    val score = ((safeTone * JudgementDomain.TONE_WEIGHT + safePhone * JudgementDomain.PHONE_WEIGHT))
        .roundToInt().coerceIn(JudgementDomain.MIN_SCORE, JudgementDomain.MAX_SCORE)
    val tags = ArrayList<String>()
    if (safeTone < Thresholds.TONE_FAIL) tags.add(ErrorTags.TONE_ERROR)
    if (safePhone < Thresholds.PHONE_FAIL) {
        tags.add(likelyErrorTagForTarget(targetPlain, PinyinRules))
    }
    val passed = score >= Thresholds.PASS_SCORE &&
        safeTone >= Thresholds.TONE_FAIL &&
        safePhone >= Thresholds.PHONE_FAIL

    return Judgement(
        itemId = itemId,
        passed = passed,
        score = score,
        toneScore = safeTone,
        phoneScore = safePhone,
        errorTags = tags.distinct(),
        needReview = false,
        nextHint = if (passed) null else JudgementDomain.hintFor(tags.firstOrNull().orEmpty())
    )
}

/** 客观题精确判分：答对满分，答错按调用方给出的错音标签诊断。 */
fun fromExact(
    itemId: String,
    correct: Boolean,
    errorTags: List<String> = emptyList()
): Judgement = Judgement(
    itemId = itemId,
    passed = correct,
    score = if (correct) JudgementDomain.MAX_SCORE else JudgementDomain.MIN_SCORE,
    errorTags = if (correct) emptyList() else errorTags.filter { it.isNotBlank() }.distinct(),
    needReview = false,
    nextHint = if (correct) null else JudgementDomain.hintFor(errorTags.firstOrNull().orEmpty())
)

/** 拼读比对：调用 PinyinRules.errorTagFor 做最小对立对错因归类。 */
fun fromBlend(
    itemId: String,
    targetPlain: String,
    userPlain: String,
    rules: PinyinRules
): Judgement {
    val target = rules.stripToneMarks(targetPlain.trim().lowercase()).replace('v', 'ü')
    val user = rules.stripToneMarks(userPlain.trim().lowercase()).replace('v', 'ü')
    val correct = target.isNotEmpty() && target == user
    if (correct) return fromExact(itemId, true, emptyList())

    val tag = rules.errorTagFor(targetPlain, userPlain)
        .ifBlank { ErrorTags.LOW_CONFIDENCE }
    val errorTags = if (tag == ErrorTags.LOW_CONFIDENCE) {
        listOf(ErrorTags.LOW_CONFIDENCE, ErrorTags.INITIAL_CONFUSION)
    } else {
        listOf(tag)
    }
    return Judgement(
        itemId = itemId,
        passed = false,
        score = if (tag == ErrorTags.TONE_ERROR) 60 else 0,
        errorTags = errorTags,
        needReview = false,
        nextHint = JudgementDomain.hintFor(errorTags.first())
    )
}

/** 描红 DTW 评分：低于及格线标记 STROKE_ORDER。 */
fun fromTrace(itemId: String, score: Float): Judgement {
    val clamped = score.coerceIn(0f, 100f).roundToInt()
    val passed = clamped >= Thresholds.PASS_SCORE
    return Judgement(
        itemId = itemId,
        passed = passed,
        score = clamped,
        errorTags = if (passed) emptyList() else listOf(ErrorTags.STROKE_ORDER),
        needReview = false,
        nextHint = if (passed) null else JudgementDomain.hintFor(ErrorTags.STROKE_ORDER)
    )
}

/**
 * 当跟读仅给出总分（无用户实际读音串）时，按目标的易混特征推断最可能的错音标签。
 * 通过构造最小对立对并调用 PinyinRules.errorTagFor 保证标签语义与规则引擎一致。
 */
fun likelyErrorTagForTarget(targetPlain: String, rules: PinyinRules): String {
    val normalized = rules.stripToneMarks(targetPlain.trim().lowercase()).replace('v', 'ü')
    val (initial, final) = rules.splitSyllable(normalized)
    val pairs = ArrayList<String>()

    when (initial) {
        "zh" -> pairs.add("z" + final)
        "ch" -> pairs.add("c" + final)
        "sh" -> pairs.add("s" + final)
        "z" -> pairs.add("zh" + final)
        "c" -> pairs.add("ch" + final)
        "s" -> pairs.add("sh" + final)
        "r" -> pairs.add("l" + final)
        "n" -> pairs.add("l" + final)
        "l" -> pairs.add("n" + final)
        "b" -> pairs.add("p" + final)
        "p" -> pairs.add("b" + final)
        "d" -> pairs.add("t" + final)
        "t" -> pairs.add("d" + final)
        "g" -> pairs.add("k" + final)
        "k" -> pairs.add("g" + final)
        "j" -> pairs.add("q" + final)
        "q" -> pairs.add("j" + final)
        "f" -> pairs.add("h" + final)
        "h" -> pairs.add("f" + final)
    }
    if (final.endsWith("ng")) pairs.add(initial.orEmpty() + final.removeSuffix("ng") + "n")
    else if (final.endsWith("n")) pairs.add(initial.orEmpty() + final.removeSuffix("n") + "ng")
    if (final.contains('ü')) pairs.add(initial.orEmpty() + final.replace('ü', 'u'))
    else if (initial == "n" || initial == "l" || initial == null) {
        if (final.startsWith("u")) pairs.add(initial.orEmpty() + "ü" + final.removePrefix("u"))
    }

    val tags = pairs.map { rules.errorTagFor(normalized, it) }
        .filter { it.isNotBlank() && it != ErrorTags.LOW_CONFIDENCE && it != ErrorTags.TONE_ERROR }
    for (priority in JudgementDomain.ERROR_TAG_PRIORITY) {
        if (priority in tags) return priority
    }
    return if (initial == null) ErrorTags.FINAL_CONFUSION else ErrorTags.INITIAL_CONFUSION
}
