package com.pinyinstar.engine

import com.pinyinstar.core.LessonQuestion
import com.pinyinstar.data.PinyinRepository
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * 端侧 Qwen3-0.6B（llama.cpp）出题包装与错因诊断。
 *
 * 安全边界：
 * - LLM 只负责把规则引擎已确定的题干包装得更温柔、并生成展示用错因说明；
 * - 正确答案、分值、题型、选项集合一律由规则与本地数据决定；
 * - 返回 JSON 经 PinyinRules + PinyinRepository 双重护栏校验，不合法直接回退规则模板。
 */

/** 可插拔推理后端：CLI 进程、JNI 本地库或低端机 Noop 降级均实现此接口。 */
interface LlmBackend {
    fun infer(prompt: String, maxTokens: Int, timeoutMs: Long): String?
}

/** 默认 CLI 桥接：通过 ProcessBuilder 调用本地 llama-cli，可执行文件路径与模型路径可配置。 */
class ProcessLlmBackend(
    private val executablePath: String = "llama-cli",
    private val modelPath: String = "",
    private val threads: Int = 2,
    private val extraArgs: List<String> = emptyList(),
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "pinyinstar-llm").apply { isDaemon = true }
    }
) : LlmBackend {

    companion object {
        const val DEFAULT_MAX_TOKENS = 160
    }

    override fun infer(prompt: String, maxTokens: Int, timeoutMs: Long): String? {
        val command = buildList {
            add(executablePath)
            if (modelPath.isNotBlank()) {
                add("-m")
                add(modelPath)
            }
            add("-p")
            add(prompt)
            add("-n")
            add(maxTokens.coerceIn(16, 512).toString())
            add("-t")
            add(threads.coerceIn(1, 8).toString())
            add("--no-conversation")
            addAll(extraArgs)
        }
        var process: Process? = null
        var future: Future<String?>? = null
        return try {
            future = executor.submit(Callable {
                val started = ProcessBuilder(command).redirectErrorStream(true).start()
                process = started
                val output = started.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                if (!started.waitFor(5_000L, TimeUnit.MILLISECONDS)) started.destroyForcibly()
                if (started.exitValue() == 0) output else null
            })
            future.get(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            future?.cancel(true)
            process?.destroyForcibly()
            null
        }
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}

/** 可选 JNI 桥接：未编译 native 库时安静降级，永不抛异常。 */
class JniLlmBackend : LlmBackend {
    @Volatile
    private var loaded = false

    init {
        loaded = try {
            System.loadLibrary("pinyinstar_llm")
            true
        } catch (e: Throwable) {
            false
        }
    }

    override fun infer(prompt: String, maxTokens: Int, timeoutMs: Long): String? {
        if (!loaded) return null
        return try {
            NativeBridge.infer(prompt, maxTokens, timeoutMs)
        } catch (e: Throwable) {
            null
        }
    }

    private object NativeBridge {
        external fun infer(prompt: String, maxTokens: Int, timeoutMs: Long): String?
    }
}

/** 低端机降级实现：始终不产出内容、不启动进程、不崩溃。 */
class NoopLlmBackend : LlmBackend {
    override fun infer(prompt: String, maxTokens: Int, timeoutMs: Long): String? = null
}

/** LLM 输出解析后的草稿；不包含正确答案与分值字段。 */
data class LlmDraft(
    val questionType: String = "",
    val promptText: String = "",
    val explanation: String = "",
    val audioText: String = "",
    val options: List<String> = emptyList()
)

/**
 * 端侧出题增强器：节流触发（每 3~5 题或答错时），3 秒超时即回退规则模板。
 * 线程安全，构造参数均可注入以便单元测试。
 */
class LlmQuestionEnhancer(
    private val backend: LlmBackend = NoopLlmBackend(),
    private val triggerEvery: Int = 4,
    private val timeoutMs: Long = 3_000L,
    private val maxTokens: Int = ProcessLlmBackend.DEFAULT_MAX_TOKENS
) {
    companion object {
        const val SYSTEM_PROMPT = """你是「拼音星」的儿童汉语拼音启蒙老师，面向 4~8 岁孩子。
请只输出一个严格合法的 JSON 对象，不要输出任何解释文字或 Markdown 代码块：
{"questionType":"","promptText":"","explanation":"","audioText":"","options":[]}
硬性约束：
1. questionType 必须原样复制输入题目的题型，不得更改；
2. options 必须原样复制输入题目的选项数组，不得增删改写，不得给出正确答案或分数；
3. promptText 用温柔、简短（不超过 60 个汉字）的儿童语气包装题干，只可使用输入中出现的拼音与分级字词；
4. explanation 仅写一句鼓励式错因提示（不超过 60 个汉字），绝不改变判分；
5. audioText 仅可为空或输入中已有的标准拼音/词语。"""

        /** 检索所有已知错音标签的中文诊断提示，供 LLM 生成 explanation 时参考。 */
        fun diagnosisHints(errorTags: List<String>): String =
            errorTags.map { JudgementDomain.hintFor(it) }.joinToString(" ")

        /** 从 llama.cpp 原始输出中定位第一个完整 JSON 对象（容忍日志前缀与代码围栏）。 */
        fun extractJsonObject(raw: String): String? {
            var depth = 0
            var inString = false
            var escaped = false
            var start = -1
            for (i in raw.indices) {
                val ch = raw[i]
                if (inString) {
                    when {
                        escaped -> escaped = false
                        ch == '\\' -> escaped = true
                        ch == '"' -> inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> {
                        if (depth > 0) {
                            depth--
                            if (depth == 0 && start >= 0) return raw.substring(start, i + 1)
                        }
                    }
                }
            }
            return null
        }

        /** 轻量纯 Kotlin JSON 解析，避免引入 org.json / 第三方库依赖。 */
        fun parseDraft(raw: String): LlmDraft? {
            val json = extractJsonObject(raw) ?: return null
            val value = MiniJson(json).parseValue() ?: return null
            if (value !is Map<*, *>) return null
            fun str(key: String): String = (value[key] as? String)?.trim().orEmpty()
            val rawOptions = value["options"]
            val options = if (rawOptions is List<*>) rawOptions.mapNotNull { it as? String }.map { it.trim() } else emptyList()
            return LlmDraft(
                questionType = str("questionType"),
                promptText = str("promptText"),
                explanation = str("explanation"),
                audioText = str("audioText"),
                options = options
            )
        }
    }

    private var sinceLastCall = 0
    private var lastFailed = false
    private var consecutiveFailures = 0
    @Volatile
    private var disabled = false

    /** 记录作答结果：答错时让下一题触发 LLM 诊断包装。 */
    @Synchronized
    fun notifyResult(passed: Boolean) {
        lastFailed = !passed
        if (!passed) sinceLastCall = triggerEvery.coerceIn(3, 5) - 1
    }

    /** 手动重置节流状态（如切换课程或低端机恢复）。 */
    @Synchronized
    fun reset(enableAgain: Boolean = true) {
        sinceLastCall = 0
        lastFailed = false
        consecutiveFailures = 0
        if (enableAgain) disabled = false
    }

    /**
     * 在规则模板题目之上尝试 LLM 包装；超时、非法 JSON、护栏不通过或降级时原样返回输入题目。
     */
    @Synchronized
    fun enhance(
        question: LessonQuestion,
        rules: PinyinRules,
        repository: PinyinRepository,
        force: Boolean = false
    ): LessonQuestion {
        if (disabled || backend is NoopLlmBackend) return question
        val period = triggerEvery.coerceIn(3, 5)
        sinceLastCall++
        val shouldTrigger = force || lastFailed || sinceLastCall >= period
        if (!shouldTrigger) return question

        val prompt = buildPrompt(question, rules, repository)
        val raw = try {
            backend.infer(prompt, maxTokens, timeoutMs)
        } catch (e: Throwable) {
            null
        }
        val draft = raw?.let { parseDraft(it) }?.let { validate(it, question, rules, repository) }
        if (draft == null) {
            consecutiveFailures++
            sinceLastCall = 0
            lastFailed = false
            if (consecutiveFailures >= 3) disabled = true
            return question
        }
        consecutiveFailures = 0
        sinceLastCall = 0
        lastFailed = false

        val keepTraceMarker = question.explanation.orEmpty().startsWith(EngineMarkers.STROKE_TEMPLATE_PREFIX)
        return question.copy(
            promptText = draft.promptText,
            explanation = if (keepTraceMarker || draft.explanation.isBlank()) question.explanation else draft.explanation
        )
    }

    /** 组装系统化提示词 + 唯一合法题干/选项上下文，不给 LLM 任何决定答案的空间。 */
    fun buildPrompt(question: LessonQuestion, rules: PinyinRules, repository: PinyinRepository): String {
        val item = question.item
        val targetSyllable = repository.getSyllable(item.itemId)
        val targetPlain = question.targetPlain ?: targetSyllable?.plain.orEmpty()
        val existingExplanation = question.explanation.orEmpty().lines()
            .filter { !it.startsWith(EngineMarkers.STROKE_TEMPLATE_PREFIX) }
            .joinToString(" ")
            .trim()
        return buildString {
            append(SYSTEM_PROMPT).append('\n')
            append("输入题目：\n")
            append("questionType=").append(item.itemType.name).append('\n')
            append("targetText=").append(question.targetText).append('\n')
            append("targetPlain=").append(targetPlain).append('\n')
            append("targetTone=").append(question.targetTone ?: targetSyllable?.tone).append('\n')
            append("options=").append(question.options.joinToString("|")).append('\n')
            append("toneMarkCheck=").append(
                if (targetPlain.isNotBlank()) rules.markTone(targetPlain, question.targetTone ?: 1) else ""
            ).append('\n')
            if (existingExplanation.isNotBlank()) append("existingExplanation=").append(existingExplanation).append('\n')
            append("请输出 JSON：")
        }
    }

    /**
     * 护栏校验：
     * 1. 题型与选项集合必须与规则题目完全一致、选项唯一；
     * 2. 所有拉丁词必须是规则合法的拼音且存在于本地字表；
     * 3. 所有汉字必须存在于分级字表（汉字表 / 词语表）。
     * 任一不通过返回 null，由调用方回退规则模板。
     */
    fun validate(
        draft: LlmDraft,
        question: LessonQuestion,
        rules: PinyinRules,
        repository: PinyinRepository
    ): LlmDraft? {
        if (draft.questionType.isNotBlank() &&
            !draft.questionType.equals(question.item.itemType.name, ignoreCase = true)
        ) return null
        if (draft.promptText.isBlank() || draft.promptText.length > 120) return null
        // 题干必须仍指向规则题目已确定的目标，不允许 LLM 偷偷替换考查内容。
        if (!draft.promptText.contains(question.targetText)) return null
        if (draft.explanation.length > 240) return null
        if (draft.audioText.length > 80) return null

        if (draft.options.isNotEmpty()) {
            if (question.options.isEmpty()) return null
            if (draft.options.size != draft.options.distinct().size) return null
            if (draft.options.size > 4) return null
            if (draft.options.toSet() != question.options.toSet()) return null
        }

        val catalog = buildCatalog(repository, rules)
        // 选项与朗读文本属于学习内容，必须严格落在分级字表内；
        // 题干与诊断说明另允许教学语气词（引擎模板与本地口诀/课题用字）。
        if (!textPassesGuard(draft.promptText, catalog.instructionChars, catalog)) return null
        if (draft.explanation.isNotBlank() && !textPassesGuard(draft.explanation, catalog.instructionChars, catalog)) return null
        if (draft.audioText.isNotBlank() && !textPassesGuard(draft.audioText, catalog.gradedChars, catalog)) return null
        if (draft.options.isNotEmpty() && !draft.options.all { optionPassesGuard(it, catalog) }) return null
        return draft
    }

    private class Catalog(
        val legalPinyin: Set<String>,
        val gradedChars: Set<Char>,
        val instructionChars: Set<Char>
    )

    private fun buildCatalog(repository: PinyinRepository, rules: PinyinRules): Catalog {
        val phonemeCodes = repository.phonemes().map { rules.stripToneMarks(it.code.trim().lowercase()).replace('v', 'ü') }.toSet()
        val syllablePlains = repository.syllables().map { rules.stripToneMarks(it.plain.trim().lowercase()).replace('v', 'ü') }.toSet()
        val legal = HashSet<String>(phonemeCodes.size + syllablePlains.size)
        legal.addAll(phonemeCodes)
        for (plain in syllablePlains) {
            val (initial, final) = rules.splitSyllable(plain)
            if (rules.isValidCombination(initial, final)) legal.add(plain)
        }
        val chars = HashSet<Char>()
        for (hanzi in repository.hanzi()) {
            for (ch in hanzi.char) if (ch.isChinese()) chars.add(ch)
        }
        for (word in repository.words()) {
            for (ch in word.text) if (ch.isChinese()) chars.add(ch)
        }
        for (asset in repository.audioAssets()) {
            for (ch in asset.text) if (ch.isChinese()) chars.add(ch)
        }
        val instructional = HashSet<Char>(chars)
        for (phoneme in repository.phonemes()) {
            for (ch in phoneme.mnemonic) if (ch.isChinese()) instructional.add(ch)
        }
        for (lesson in repository.lessons()) {
            for (ch in lesson.title) if (ch.isChinese()) instructional.add(ch)
        }
        // 规则模板与儿童语气所需的通用教学虚词（与「一/呀/着」等高频语气字）。
        for (ch in "一二三四五六七八九十不不着了吧哦吗呢啦哇真棒再跟小嘴巴慢轻甜的和把就好来看听读拼描写第几声哪个是呀") {
            if (ch.isChinese()) instructional.add(ch)
        }
        return Catalog(legal, chars, instructional)
    }

    private fun textPassesGuard(text: String, allowedChars: Set<Char>, catalog: Catalog): Boolean {
        if (text.contains("correctOption", ignoreCase = true) || text.contains("score", ignoreCase = true)) return false
        val latin = LATIN_TOKEN.findAll(text)
        for (match in latin) {
            val norm = PinyinRules.stripToneMarks(match.value.lowercase()).replace('v', 'ü')
            if (norm !in catalog.legalPinyin) return false
        }
        val hanzi = CHINESE_CHAR.findAll(text)
        for (match in hanzi) {
            if (match.value.first() !in allowedChars) return false
        }
        return true
    }

    /** 选项既要是规则给定的原文，也必须在分级字表 / 合法拼音集合内。 */
    private fun optionPassesGuard(option: String, catalog: Catalog): Boolean {
        for (ch in option) {
            when {
                ch.isWhitespace() -> continue
                ch.isChinese() -> if (ch !in catalog.gradedChars) return false
                ch in OPTION_LETTERS -> continue
                else -> return false
            }
        }
        for (match in LATIN_TOKEN.findAll(option)) {
            val norm = PinyinRules.stripToneMarks(match.value.lowercase()).replace('v', 'ü')
            if (norm !in catalog.legalPinyin) return false
        }
        return true
    }

    private fun Char.isChinese(): Boolean = this in '\u4e00'..'\u9fff'

    /** 支持声调字母与 ü 的拼音词元。 */
    private val LATIN_TOKEN = Regex("[A-Za-zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüÜvV]+")
    private val CHINESE_CHAR = Regex("[\\u4e00-\\u9fff]")
    private val OPTION_LETTERS = LATIN_TOKEN.pattern.removeSuffix("+").toSet()

    /** 无第三方依赖的最小 JSON 解析器，支持对象、数组、字符串转义、数字与字面量。 */
    private class MiniJson(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // {
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return result
            }
            while (pos < src.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') break
                pos++
                result[key] = parseValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < src.length && src[pos] == '}') pos++
                break
            }
            return result
        }

        private fun parseArray(): List<Any?> {
            pos++ // [
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return result
            }
            while (pos < src.length) {
                result.add(parseValue())
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < src.length && src[pos] == ']') pos++
                break
            }
            return result
        }

        private fun parseString(): String {
            if (pos >= src.length || src[pos] != '"') return ""
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') break
                if (ch == '\\' && pos < src.length) {
                    when (val escaped = src[pos++]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"', '\\', '/' -> sb.append(escaped)
                        'u' -> {
                            if (pos + 4 <= src.length) {
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                                pos += 4
                            }
                        }
                        else -> sb.append(escaped)
                    }
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Any? {
            val start = pos
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '-' || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E')) {
                pos++
            }
            return src.substring(start, pos).ifEmpty { null }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (src.startsWith(literal, pos)) {
                pos += literal.length
                return value
            }
            pos++
            return null
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
