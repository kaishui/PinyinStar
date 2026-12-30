package com.pinyinstar.engine

import com.pinyinstar.core.ErrorTags

/**
 * 纯 Kotlin 汉语拼音规则引擎（零 Android 依赖，可直接 JVM 单测）。
 *
 * 术语约定：
 * - plain：无声调拼写，如 "ba"、"ju"、"lü"；
 * - 底层韵母（underlying final）：与声母拼合前的韵母，如 "j" + "ü" = "ju"，"j" + "üan" = "juan"；
 * - 书写韵母（written final）：ü 在 j/q/x/y 后省略两点的形式，如 "u"、"ue"、"uan"、"un"；
 * - 舌尖元音：zhi/chi/shi/ri/zi/ci/si 中的 "i" 用 "-i" 表示，以区别于普通韵母 "i"。
 */
object PinyinRules {

    /** 23 声母 → TTS 代理字（波坡摸佛得特讷勒哥科喝鸡七西知吃诗日资次思衣乌）。 */
    private val CALLOUT_HANZI: Map<String, String> = linkedMapOf(
        "b" to "波", "p" to "坡", "m" to "摸", "f" to "佛",
        "d" to "得", "t" to "特", "n" to "讷", "l" to "勒",
        "g" to "哥", "k" to "科", "h" to "喝",
        "j" to "鸡", "q" to "七", "x" to "西",
        "zh" to "知", "ch" to "吃", "sh" to "诗", "r" to "日",
        "z" to "资", "c" to "次", "s" to "思",
        "y" to "衣", "w" to "乌"
    )

    /** 标准带调字母表（i 标调时去点，ü 保留两点）。 */
    private val TONED_LETTERS: Map<Char, List<Char>> = mapOf(
        'a' to listOf('ā', 'á', 'ǎ', 'à'),
        'o' to listOf('ō', 'ó', 'ǒ', 'ò'),
        'e' to listOf('ē', 'é', 'ě', 'è'),
        'i' to listOf('ī', 'í', 'ǐ', 'ì'),
        'u' to listOf('ū', 'ú', 'ǔ', 'ù'),
        'ü' to listOf('ǖ', 'ǘ', 'ǚ', 'ǜ'),
        'v' to listOf('ǖ', 'ǘ', 'ǚ', 'ǜ') // v 作为 ü 的键盘别名
    )

    private val TONE_TO_BASE: Map<Char, Char> = TONED_LETTERS
        .flatMap { (base, marks) -> marks.map { it to base } }
        .toMap()

    /** 按长度降序排列的 23 个声母，保证 zh/ch/sh 优先于 z/c/s 匹配。 */
    private val INITIALS_BY_LENGTH: List<String> =
        CALLOUT_HANZI.keys.sortedByDescending { it.length }

    private val JQXY = setOf("j", "q", "x", "y")
    private val APICAL_INITIALS = setOf("zh", "ch", "sh", "r", "z", "c", "s")
    private val RETROFLEX_INITIALS = setOf("zh", "ch", "sh", "r")
    private val DENTAL_INITIALS = setOf("z", "c", "s")

    private val U_FAMILY = setOf("ü", "üe", "üan", "ün")

    /** ü 在 j/q/x/y 后省略两点后的书写形式。 */
    private val DOTLESS_U: Map<String, String> = mapOf(
        "ü" to "u", "üe" to "ue", "üan" to "uan", "ün" to "un"
    )

    /** 书写形式还原为底层 ü 韵母。 */
    private val RESTORE_DOTTED_U: Map<String, String> =
        DOTLESS_U.entries.associate { (dotted, dotless) -> dotless to dotted }

    /** y 开头的音节中，y 替代 i 介母，拆分时还原底层 i 系列韵母。 */
    private val Y_MEDIAL_RESTORE: Map<String, String> = mapOf(
        "a" to "ia", "e" to "ie", "ao" to "iao",
        "an" to "ian", "ang" to "iang", "ong" to "iong"
    )

    private val FRONT_BACK_NASAL_PAIRS: Set<Pair<String, String>> = setOf(
        "an" to "ang", "en" to "eng", "in" to "ing",
        "ian" to "iang", "uan" to "uang", "un" to "ong",
        "uen" to "ueng", "ün" to "ong"
    ).flatMap { setOf(it, it.second to it.first) }.toSet()

    /** 常见声母最小对立对（含平翘舌）。 */
    private val INITIAL_MINIMAL_PAIRS: Set<Pair<String, String>> = setOf(
        "b" to "p", "d" to "t", "g" to "k", "j" to "q", "z" to "c",
        "zh" to "ch", "n" to "l", "f" to "h", "r" to "l",
        "zh" to "z", "ch" to "c", "sh" to "s"
    ).flatMap { setOf(it, it.second to it.first) }.toSet()

    // ---- 合法声韵组合白名单（按现代汉语拼音方案） ----
    private val LABIAL_BP = setOf(
        "a", "o", "ai", "ei", "ao", "an", "en", "ang", "eng",
        "i", "ie", "iao", "ian", "in", "iang", "ing", "u"
    )
    private val LABIAL_M = LABIAL_BP + setOf("e", "iu")
    private val LABIAL_F = setOf("a", "o", "ai", "ei", "an", "en", "ang", "eng", "ou", "u")
    private val DENTAL_DT = setOf(
        "a", "e", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
        "i", "ie", "iao", "iu", "ian", "in", "iang", "ing",
        "u", "uo", "ui", "uan", "un", "uang"
    )
    private val NASAL_LIQUID = DENTAL_DT + setOf(
        "ia", "ua", "uai", "ü", "üe", "üan"
    ) + setOf("o") // lo（咯）等罕见音节
    private val VELAR_GKH = setOf(
        "a", "e", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
        "u", "ua", "uo", "uai", "ui", "uan", "un", "uang", "ueng"
    )
    private val RETROFLEX = VELAR_GKH + "-i"
    private val DENTAL_ZCS = setOf(
        "a", "e", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
        "u", "uo", "ui", "uan", "un", "-i"
    )
    private val PALATAL_JQX = setOf(
        "i", "ia", "ie", "iao", "iu", "ian", "in", "iang", "ing", "iong",
        "ü", "üe", "üan", "ün"
    )
    private val SEMI_Y = PALATAL_JQX + "ou"
    private val SEMI_W = setOf("a", "o", "ai", "ei", "an", "en", "ang", "eng", "u")
    private val ZERO_INITIAL = setOf("a", "o", "e", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "er")

    private val ALLOWED_FINALS: Map<String, Set<String>> = mapOf(
        "b" to LABIAL_BP, "p" to LABIAL_BP, "m" to LABIAL_M, "f" to LABIAL_F,
        "d" to DENTAL_DT, "t" to DENTAL_DT, "n" to NASAL_LIQUID, "l" to NASAL_LIQUID,
        "g" to VELAR_GKH, "k" to VELAR_GKH, "h" to VELAR_GKH,
        "j" to PALATAL_JQX, "q" to PALATAL_JQX, "x" to PALATAL_JQX,
        "zh" to RETROFLEX, "ch" to RETROFLEX, "sh" to RETROFLEX, "r" to RETROFLEX,
        "z" to DENTAL_ZCS, "c" to DENTAL_ZCS, "s" to DENTAL_ZCS,
        "y" to SEMI_Y, "w" to SEMI_W
    )

    /** 规范化：去首尾空格、转小写、带调字母还原为基字母、v 统一为 ü。 */
    private fun normalize(value: String): String =
        stripToneMarks(value.trim().lowercase()).replace('v', 'ü')

    /** 去除拼音中的声调符号，返回无声调拼写；非拼音字符原样保留。 */
    fun stripToneMarks(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) sb.append(TONE_TO_BASE[ch] ?: ch)
        return sb.toString()
    }

    /**
     * 返回 23 声母对应的 TTS 代理字，如 "b" → "波"、"zh" → "知"。
     * 未知声母（含韵母、整体认读音节）返回空字符串，避免误读代理字。
     */
    fun calloutHanziFor(phonemeCode: String): String =
        CALLOUT_HANZI[normalize(phonemeCode)].orEmpty()

    /**
     * 处理 j/q/x/y 后 ü 去两点的拼写规则，返回书写形式（韵母部分）。
     * 例：applyURule("j", "ü") = "u"，applyURule("y", "üe") = "ue"；
     * 非 j/q/x/y 声母（如 n、l）保留两点：applyURule("n", "ü") = "ü"。
     * 已去两点的写法 "u"/"ue"/"uan"/"un" 在 j/q/x/y 后原样返回。
     */
    fun applyURule(initial: String, final: String): String {
        val ini = normalize(initial)
        val fin = normalize(final)
        if (ini in JQXY) {
            DOTLESS_U[fin]?.let { return it }
            if (fin in RESTORE_DOTTED_U) return fin
        }
        return fin
    }

    /**
     * 还原缩写复韵母：iu → iou、ui → uei、un → uen、ün → üen。
     * 只传入韵母时使用默认展开；如需区分 j/q/x/y 后的 un（实为 ün），请使用双参数重载。
     */
    fun expandDiphthong(final: String): String = when (normalize(final)) {
        "iu" -> "iou"
        "ui" -> "uei"
        "un" -> "uen"
        "ün" -> "üen"
        else -> normalize(final)
    }

    /**
     * 结合声母还原韵母：j/q/x/y 后的书写 u/ue/uan/un 底层是 ü/üe/üan/ün，
     * 因此 expandDiphthong("j", "un") = "ün"，而 expandDiphthong("g", "un") = "uen"。
     */
    fun expandDiphthong(initial: String?, final: String): String {
        val ini = normalize(initial.orEmpty())
        val fin = normalize(final)
        if (ini in JQXY) {
            RESTORE_DOTTED_U[fin]?.let { return it }
        }
        return expandDiphthong(fin)
    }

    /**
     * 计算标调位置（返回下标），无声调或无可标调元音时返回 -1。
     * 优先级 a > o > e > (i / u / ü)，其中 i 与 u（或 ü）并列时标在后者（iu 标 u、ui 标 i）。
     */
    fun toneMarkPosition(plain: String): Int {
        val p = normalize(plain)
        when {
            p.indexOf('a') >= 0 -> return p.indexOf('a')
            p.indexOf('o') >= 0 -> return p.indexOf('o')
            p.indexOf('e') >= 0 -> return p.indexOf('e')
        }
        val candidates = p.indices.filter { p[it] == 'i' || p[it] == 'u' || p[it] == 'ü' }
        return candidates.maxOrNull() ?: -1
    }

    /** 带声调重载：tone == 0 或 tone 不在 1..4 时返回 -1（轻声不标调）。 */
    fun toneMarkPosition(plain: String, tone: Int): Int =
        if (tone in 1..4) toneMarkPosition(plain) else -1

    /**
     * 输出标准带调拼音。tone 为 0（轻声）或超出 1..4 时返回无声调拼写；
     * 输入已带调时会先去调再重新标注，避免重复标调。
     * 例：markTone("ba", 1) = "bā"，markTone("liu", 2) = "liú"，markTone("nü", 3) = "nǚ"。
     */
    fun markTone(plain: String, tone: Int): String {
        val p = normalize(plain)
        val pos = toneMarkPosition(p, tone)
        if (pos < 0) return p
        val marks = TONED_LETTERS[p[pos]] ?: return p
        return p.substring(0, pos) + marks[tone - 1] + p.substring(pos + 1)
    }

    /**
     * 声韵合法拼读校验。initial 为 null/空串表示零声母；final 为底层韵母。
     * 关键规则：
     * - j/q/x/y 不与普通 u 系列相拼（j + "u" = false，j + "ü" = true）；
     * - zh/ch/sh/r/z/c/s 不与普通 i 相拼（zh + "i" = false，舌尖元音写作 "-i"）；
     * - b/p/m/f、d/t/g/k/h 等不与 ü 系列相拼，仅 n/l 与 j/q/x/y 可拼 ü 系列；
     * - 零声母仅允许 a/o/e/ai/ei/ao/ou/an/en/ang/eng/er。
     */
    fun isValidCombination(initial: String?, final: String): Boolean {
        val ini = normalize(initial.orEmpty())
        val fin = normalize(final)
        if (fin.isEmpty()) return false
        if (ini.isNotEmpty() && ini !in ALLOWED_FINALS) return false

        if (ini in JQXY) {
            // j/q/x/y 绝不与普通 u 系列相拼
            if (fin.startsWith('u') && fin !in U_FAMILY) return false
        }
        if (ini in APICAL_INITIALS) {
            // 平翘舌/平舌音只与舌尖元音 "-i" 相拼，不与普通 "i" 相拼
            if (fin == "i") return false
        }
        if (ini.isNotEmpty() && ini !in setOf("n", "l") && ini !in JQXY) {
            if (fin in U_FAMILY) return false
        }

        val allowed = if (ini.isEmpty()) ZERO_INITIAL else ALLOWED_FINALS[ini]
        return allowed?.contains(fin) == true
    }

    /**
     * 将无声调（或已带调）音节拆为 Pair(声母?, 底层韵母)。
     * - 两拼：splitSyllable("ba") = ("b", "a")
     * - 三拼：splitSyllable("jia") = ("j", "ia")，三拼的介母并入韵母
     * - ü 省略两点还原：splitSyllable("ju") = ("j", "ü")，splitSyllable("yuan") = ("y", "üan")
     * - 舌尖元音：splitSyllable("zhi") = ("zh", "-i")
     * - 零声母：splitSyllable("ai") = (null, "ai")
     * 无法识别的输入返回 (null, 规范化后的字符串)，空输入返回 (null, "")。
     */
    fun splitSyllable(plain: String): Pair<String?, String> {
        val p = normalize(plain)
        if (p.isEmpty()) return null to ""
        val ini = INITIALS_BY_LENGTH.firstOrNull { p.startsWith(it) }
        val rest0 = if (ini == null) p else p.substring(ini.length)
        // 防止把单个声母代码（如 "zh"）误当作音节拆分
        if (ini != null && rest0.isEmpty()) return null to p
        var rest = rest0
        if (ini in JQXY) {
            RESTORE_DOTTED_U[rest]?.let { rest = it }
        }
        if (ini == "y") {
            Y_MEDIAL_RESTORE[rest]?.let { rest = it }
        }
        if (ini in APICAL_INITIALS && rest == "i") rest = "-i"
        return ini to rest
    }

    /**
     * 三拼拆分为 Triple(声母?, 介母 i/u/ü, 核心韵母)。
     * 例：splitSyllableThreePart("jia") = ("j", "i", "a")；
     * 两拼音节介母为空串，零声母声母为 null。
     */
    fun splitSyllableThreePart(plain: String): Triple<String?, String, String> {
        val (ini, final) = splitSyllable(plain)
        for (medial in listOf("i", "u", "ü")) {
            if (final.startsWith(medial) && final.length > medial.length) {
                val core = final.substring(medial.length)
                if (core in ZERO_INITIAL) return Triple(ini, medial, core)
            }
        }
        return Triple(ini, "", final)
    }

    /**
     * 根据最小对立对返回 ErrorTags 常量：
     * - 仅声调不同 → TONE_ERROR
     * - zh/z、ch/c、sh/s 平翘舌混淆 → RETROFLEX
     * - an/ang、en/eng、in/ing、un/ong 等前后鼻音混淆 → FRONT_BACK_NASAL
     * - n/l 后 u/ü、u/üe 混淆 → U_VS_U
     * - 同韵母不同声母（如 b/p、d/t、n/l）→ INITIAL_CONFUSION
     * - 同声母不同韵母 → FINAL_CONFUSION
     * target 与 actual 完全一致（含声调）或均为空时返回空字符串。
     */
    fun errorTagFor(target: String, actual: String): String {
        val tRaw = target.trim()
        val aRaw = actual.trim()
        if (tRaw.isEmpty() && aRaw.isEmpty()) return ""
        if (tRaw.equals(aRaw, ignoreCase = true)) return ""

        val t = normalize(tRaw)
        val a = normalize(aRaw)
        if (t == a) return ErrorTags.TONE_ERROR
        if (t.isEmpty() || a.isEmpty()) return ErrorTags.LOW_CONFIDENCE

        val (ti, tf) = splitForDiagnosis(t)
        val (ai, af) = splitForDiagnosis(a)

        // 1. 平翘舌最小对立对
        if ((ti in RETROFLEX_INITIALS && ai in DENTAL_INITIALS) ||
            (ti in DENTAL_INITIALS && ai in RETROFLEX_INITIALS)
        ) {
            return ErrorTags.RETROFLEX
        }
        if (ti != null && ai != null && (ti to ai) in INITIAL_MINIMAL_PAIRS &&
            (tf == af || tf.isEmpty() || af.isEmpty())
        ) {
            return ErrorTags.INITIAL_CONFUSION
        }

        // 2. 前后鼻音最小对立对
        if (isFrontBackNasalPair(tf, af)) return ErrorTags.FRONT_BACK_NASAL

        // 3. u / ü 混淆（如 nǔ vs nǚ、lù vs lǜ）
        if (ti == ai && (ti == "n" || ti == "l" || ti == null)) {
            if (isU_vs_U(tf, af)) return ErrorTags.U_VS_U
        }
        if (t.replace('ü', 'u') == a.replace('ü', 'u') && t != a) return ErrorTags.U_VS_U

        // 4. 声母 / 韵母单一维度差异
        if (ti != ai && (tf == af || tf.isEmpty() || af.isEmpty())) return ErrorTags.INITIAL_CONFUSION
        if (ti == ai && tf != af) return ErrorTags.FINAL_CONFUSION

        // 5. 声母与韵母同时不同：按最小对立对就近归类
        if ((ti to ai) in INITIAL_MINIMAL_PAIRS && tf.length == af.length) return ErrorTags.INITIAL_CONFUSION
        return if (ti == ai) ErrorTags.FINAL_CONFUSION else ErrorTags.INITIAL_CONFUSION
    }

    /** 诊断用拆分：同时支持完整音节与单独声母/韵母代码。 */
    private fun splitForDiagnosis(normalized: String): Pair<String?, String> {
        if (normalized in CALLOUT_HANZI) return normalized to ""
        val (ini, rest) = splitSyllable(normalized)
        if (ini == null && normalized in ZERO_INITIAL) return null to normalized
        return ini to rest
    }

    /** 判断两个韵母是否构成前后鼻音对立（忽略 i/u/ü 介母差异）。 */
    private fun isFrontBackNasalPair(f1: String, f2: String): Boolean {
        if (f1 == f2 || f1.isEmpty() || f2.isEmpty()) return false
        if ((f1 to f2) in FRONT_BACK_NASAL_PAIRS) return true
        val n1 = f1.trimStart('i', 'u', 'ü')
        val n2 = f2.trimStart('i', 'u', 'ü')
        return (n1 == "n" && n2 == "ng") || (n1 == "ng" && n2 == "n") ||
            (n1 to n2) in FRONT_BACK_NASAL_PAIRS || (n2 to n1) in FRONT_BACK_NASAL_PAIRS
    }

    /** 判断两韵母是否仅在 u / ü 上有差异，如 u↔ü、ue↔üe。 */
    private fun isU_vs_U(f1: String, f2: String): Boolean {
        if (f1 == f2) return false
        return f1.replace('ü', 'u') == f2.replace('ü', 'u') &&
            (f1.contains('ü') || f2.contains('ü'))
    }
}
