package com.pinyinstar.core

/**
 * PinyinStar 全局共享契约 —— 由主协调器维护，所有并行 Agent 必须严格按此签名实现。
 * 纯 Kotlin、零第三方依赖，保证各模块可独立编译与集成。
 */

enum class PhonemeType { INITIAL, FINAL, WHOLE }

enum class ItemType {
    READ_CARD,      // 点读卡
    TONE_DRILL,     // 四声训练
    BLEND,          // 拼读积木
    LISTEN_PICK,    // 听音选卡 / 听音找字
    FOLLOW_READ,    // 跟读评测
    TRACE,          // 描红手写
    PICK_HANZI      // 看图选字
}

data class Phoneme(
    val id: String,
    val type: PhonemeType,
    val code: String,
    val display: String,
    val calloutHanzi: String,   // 讯飞/开源TTS代理字，如 b -> 波
    val groupId: String,        // 易混组 id，如 grp_bp
    val mouthAsset: String,
    val mnemonic: String,
    val audioId: String
)

data class Syllable(
    val id: String,
    val plain: String,          // ba
    val toneMark: String,       // bā
    val tone: Int,              // 1..4, 0=轻声
    val initialId: String,
    val finalId: String,
    val splitPattern: Int,      // 2=两拼, 3=三拼, 0=整体认读/零声母
    val isCommon: Boolean,
    val exampleHanziId: String,
    val audioId: String
)

data class Hanzi(
    val id: String,
    val char: String,
    val syllableId: String,
    val level: Int,             // 1..12
    val strokes: Int,
    val strokeOrderJson: String,
    val imageAsset: String
)

data class Word(
    val id: String,
    val text: String,
    val pinyinJson: String,
    val hanziIdsJson: String,
    val audioText: String,
    val audioId: String
)

data class Lesson(
    val id: String,
    val unit: Int,
    val title: String,
    val prerequisiteIds: List<String>,
    val modes: List<ItemType>,
    val starThresholds: List<Int>
)

data class LessonItem(
    val id: String,
    val lessonId: String,
    val itemType: ItemType,
    val itemId: String,
    val order: Int
)

data class LearnerState(
    val itemId: String = "",
    val mastery: Int = 0,                 // 0..5
    val easeFactor: Double = 2.5,
    val intervalDays: Int = 0,
    val nextReviewAt: Long = 0L,
    val lastToneScore: Float = 0f,
    val lastPhoneScore: Float = 0f,
    val errorTags: List<String> = emptyList(),
    val attemptCount: Int = 0,
    val avgLatencyMs: Long = 0L
)

data class Judgement(
    val itemId: String,
    val passed: Boolean,
    val score: Int,
    val toneScore: Float? = null,
    val phoneScore: Float? = null,
    val errorTags: List<String> = emptyList(),
    val needReview: Boolean = false,
    val nextHint: String? = null
)

/** 自适应引擎产出的可渲染题目 */
data class LessonQuestion(
    val item: LessonItem,
    val targetText: String,               // b / bā / 八
    val targetAudioId: String? = null,
    val promptText: String,               // 题干（规则模板或端侧 LLM 包装）
    val options: List<String> = emptyList(),
    val correctOption: String? = null,
    val targetTone: Int? = null,
    val targetPlain: String? = null,
    val explanation: String? = null,      // 答错后的错因诊断（仅展示、不改判分）
    val difficulty: Int = 1
)

object ErrorTags {
    const val TONE_ERROR = "TONE_ERROR"
    const val INITIAL_CONFUSION = "INITIAL_CONFUSION"
    const val FINAL_CONFUSION = "FINAL_CONFUSION"
    const val RETROFLEX = "RETROFLEX"
    const val FRONT_BACK_NASAL = "FRONT_BACK_NASAL"
    const val U_VS_U = "U_VS_Ü"
    const val STROKE_ORDER = "STROKE_ORDER"
    const val LOW_CONFIDENCE = "LOW_CONFIDENCE"
}

object Thresholds {
    const val PASS_SCORE = 80
    const val TONE_FAIL = 70f
    const val PHONE_FAIL = 70f
    const val MAX_RETRY = 3
    const val MASTERY_PASS = 3
}

/** 音频端口：Agent C 实现 AudioRouter 并继承此接口 */
interface AudioPlayerPort {
    fun playAudio(audioId: String, speed: Float = 1.0f)
    fun speakText(text: String, voiceId: String = "zf_xiaoxiao")
    fun stop()
    fun isModelReady(): Boolean
}

/** 声调评分端口：Agent D 实现 ToneScorer */
interface ToneScorerPort {
    fun score(pcm: ShortArray, sampleRate: Int, targetTone: Int): Float
}

/** 声韵识别端口：Agent D 实现 AsrJudge，返回 Pair(score, errorTags) */
interface AsrJudgePort {
    fun score(pcm: ShortArray, sampleRate: Int, targetPlain: String): Pair<Float, List<String>>
}

/** 笔顺评分端口：Agent D 实现 StrokeDtw */
interface StrokeJudgePort {
    fun score(userStrokes: List<List<Pair<Float, Float>>>, templateJson: String): Float
}
