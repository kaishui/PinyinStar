package com.pinyinstar.judge

import com.pinyinstar.core.ToneScorerPort
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 离线声调评分器（纯 Kotlin，零 Android 依赖）。
 *
 * 流程：YIN 差分函数 + 累积均值归一化提取 F0（滞后范围适配儿童 150–500Hz）
 * → 中值滤波与离群点剔除 → 按发声时长归一化到 11 点曲线
 * → 以说话人 F0 中位数做半音对数归一化（消除儿童/成人绝对音高差异）
 * → 与四声模板做带局部斜率约束的 DTW 距离 → 0..100 分。
 *
 * 有效帧不足时 score() 返回 0f、detectTone() 返回 0，由上层按低置信度处理。
 */
class ToneScorer(
    private val templates: Map<Int, FloatArray> = DEFAULT_TEMPLATES
) : ToneScorerPort {

    /** 便于单测注入 1..4 声模板数组（下标 0..3 对应一声..四声）。 */
    constructor(templateArray: Array<FloatArray>) : this(
        templateArray.mapIndexed { index, curve -> (index + 1) to curve.copyOf() }.toMap()
    )

    override fun score(pcm: ShortArray, sampleRate: Int, targetTone: Int): Float {
        if (pcm.isEmpty() || sampleRate <= 0 || targetTone !in 1..4) return 0f
        val template = templates[targetTone] ?: return 0f
        val curve = extractCurve(pcm, sampleRate) ?: return 0f
        val distance = dtwDistance(curve, template)
        return (100.0 * exp(-3.5 * distance)).toFloat().coerceIn(0f, 100f)
    }

    /** 诊断用：返回实际调类 1..4；有效帧不足返回 0。 */
    fun detectTone(pcm: ShortArray, sampleRate: Int): Int {
        if (pcm.isEmpty() || sampleRate <= 0) return 0
        val curve = extractCurve(pcm, sampleRate) ?: return 0
        var bestTone = 0
        var bestDistance = Float.MAX_VALUE
        for (tone in 1..4) {
            val template = templates[tone] ?: continue
            val distance = dtwDistance(curve, template)
            if (distance < bestDistance) {
                bestDistance = distance
                bestTone = tone
            }
        }
        return bestTone
    }

    /** 11 点对数归一化曲线与模板的 DTW 距离（已做基线偏移校正，越小越接近）。 */
    fun dtwDistance(curve: FloatArray, template: FloatArray): Float {
        var best = Float.MAX_VALUE
        for (offset in BASELINE_OFFSETS) {
            val d = dtwWithSlopeConstraint(curve, template, offset)
            if (d < best) best = d
        }
        return if (best == Float.MAX_VALUE) 1f else best
    }

    // ---- 特征提取 ----

    /** 提取对数半音归一化后的 11 点 F0 曲线； voiced 帧不足返回 null。 */
    private fun extractCurve(pcm: ShortArray, sampleRate: Int): FloatArray? {
        val minF0 = 150.0
        val maxF0 = 500.0
        val minLag = max(2, floor(sampleRate / maxF0).toInt())
        val maxLag = min(pcm.size / 2, ceil(sampleRate / minF0).toInt())
        if (maxLag <= minLag + 2) return null

        val frameSize = nextPow2(max(256, maxLag * 3))
        val usable = frameSize - maxLag
        if (usable < 64) return null
        val hop = max(1, frameSize / 5)
        if (pcm.size < frameSize + hop * MIN_VOICED_FRAMES) return null

        val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
        val frameCount = (pcm.size - frameSize) / hop + 1
        val rms = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            val start = f * hop
            var sum = 0f
            for (i in 0 until frameSize) {
                val v = samples[start + i]
                sum += v * v
            }
            rms[f] = kotlin.math.sqrt(sum / frameSize)
            if (rms[f] > maxRms) maxRms = rms[f]
        }
        val energyGate = max(0.004f, 0.10f * maxRms)
        if (maxRms < 0.004f) return null // 静音

        val times = ArrayList<Float>(frameCount)
        val rawF0 = ArrayList<Float>(frameCount)
        val diff = FloatArray(maxLag + 1)

        for (f in 0 until frameCount) {
            if (rms[f] < energyGate) continue
            val start = f * hop
            // YIN 差值函数 d(tau)
            diff[0] = 0f
            for (tau in 1..maxLag) {
                var sum = 0f
                for (i in 0 until usable) {
                    val delta = samples[start + i] - samples[start + i + tau]
                    sum += delta * delta
                }
                diff[tau] = sum
            }
            // 累积均值归一化 CMND
            var running = 0f
            var cmndMin = Float.MAX_VALUE
            var cmndArg = -1
            var firstDip = -1
            for (tau in 1..maxLag) {
                running += diff[tau]
                val cmnd = if (running > 1e-9f) diff[tau] * tau / running else 1f
                diff[tau] = cmnd
                if (cmnd < cmndMin) {
                    cmndMin = cmnd
                    cmndArg = tau
                }
                if (firstDip < 0 && cmnd < YIN_THRESHOLD && tau > minLag) {
                    firstDip = tau
                }
            }
            val chosen = when {
                firstDip > 0 && firstDip < maxLag &&
                    diff[firstDip] <= diff[firstDip - 1] && diff[firstDip] <= diff[firstDip + 1] -> firstDip
                cmndArg in minLag..maxLag && cmndMin < 0.30f -> cmndArg
                else -> -1
            }
            if (chosen < 0) continue

            // 抛物线插值细化周期
            var tau = chosen.toFloat()
            if (chosen in (minLag + 1) until maxLag) {
                val y0 = diff[chosen - 1]
                val y1 = diff[chosen]
                val y2 = diff[chosen + 1]
                val denom = 2f * (2f * y1 - y0 - y2)
                if (abs(denom) > 1e-9f) {
                    val shift = (y0 - y2) / denom
                    if (abs(shift) <= 1f) tau = chosen + shift
                }
            }
            val f0 = sampleRate / tau
            if (f0 in minF0..maxF0 && tau > 1f) {
                times.add(start / sampleRate.toFloat())
                rawF0.add(f0.toFloat())
            }
        }
        if (rawF0.size < MIN_VOICED_FRAMES) return null

        // 中值滤波去毛刺
        val filtered = medianFilter(rawF0, 5)
        val speakerMedian = median(filtered)
        val cleanTimes = ArrayList<Float>(filtered.size)
        val cleanF0 = ArrayList<Float>(filtered.size)
        for (i in filtered.indices) {
            val f0 = filtered[i]
            if (abs(ln(f0 / speakerMedian)) <= ln(1.45)) {
                cleanTimes.add(times[i])
                cleanF0.add(f0)
            }
        }
        if (cleanF0.size < MIN_VOICED_FRAMES) return null

        val tStart = cleanTimes.first()
        val tEnd = cleanTimes.last()
        if (tEnd - tStart < 0.035f) return null

        // 按发声时长重采样到 11 点
        val resampled = FloatArray(SAMPLE_COUNT)
        var cursor = 0
        for (k in 0 until SAMPLE_COUNT) {
            val target = tStart + (tEnd - tStart) * k / (SAMPLE_COUNT - 1)
            while (cursor < cleanTimes.size - 2 && cleanTimes[cursor + 1] < target) cursor++
            val t0 = cleanTimes[cursor]
            val t1 = cleanTimes[min(cursor + 1, cleanTimes.size - 1)]
            val v0 = cleanF0[cursor]
            val v1 = cleanF0[min(cursor + 1, cleanF0.size - 1)]
            val ratio = if (t1 > t0) ((target - t0) / (t1 - t0)).coerceIn(0f, 1f) else 0f
            resampled[k] = v0 + (v1 - v0) * ratio
        }

        // 说话人 F0 中位数对数归一化：±6 半音映射到 0..1，消除绝对音高差异
        val logMedian = ln(speakerMedian)
        val ln2 = ln(2.0)
        for (k in resampled.indices) {
            val semitone = 12.0 * (ln(resampled[k].toDouble()) - logMedian) / ln2
            resampled[k] = (0.5 + semitone / 10.0).toFloat().coerceIn(0f, 1f)
        }
        return resampled
    }

    // ---- DTW（Sakoe-Chiba 带 + 局部斜率约束，禁止连续两步同向） ----

    private fun dtwWithSlopeConstraint(a: FloatArray, b: FloatArray, offset: Float): Float {
        val n = a.size
        val m = b.size
        val band = max(2, min(n, m) / 3)
        val inf = 1e9f
        val dpD = Array(n) { FloatArray(m) { inf } }
        val dpH = Array(n) { FloatArray(m) { inf } }
        val dpV = Array(n) { FloatArray(m) { inf } }

        dpD[0][0] = abs(a[0] - (b[0] + offset))
        for (i in 0 until n) {
            for (j in max(0, i - band)..min(m - 1, i + band)) {
                if (i == 0 && j == 0) continue
                val cost = abs(a[i] - (b[j] + offset))
                if (i > 0 && j > 0) {
                    val bestPrev = min(dpD[i - 1][j - 1], min(dpH[i - 1][j - 1], dpV[i - 1][j - 1]))
                    if (bestPrev < inf) dpD[i][j] = bestPrev + cost
                }
                if (i > 0) {
                    // 竖向移动只能接对角或竖向，避免连续两步纵向弯折
                    val bestPrev = min(dpD[i - 1][j], dpV[i - 1][j])
                    if (bestPrev < inf) dpV[i][j] = bestPrev + cost
                }
                if (j > 0) {
                    // 横向移动只能接对角或横向
                    val bestPrev = min(dpD[i][j - 1], dpH[i][j - 1])
                    if (bestPrev < inf) dpH[i][j] = bestPrev + cost
                }
            }
        }
        val end = min(dpD[n - 1][m - 1], min(dpH[n - 1][m - 1], dpV[n - 1][m - 1]))
        return if (end >= inf) 1f else end / ((n + m) / 2f)
    }

    private fun medianFilter(values: List<Float>, window: Int): List<Float> {
        val half = window / 2
        return values.indices.map { i ->
            val from = max(0, i - half)
            val to = min(values.lastIndex, i + half)
            val buf = FloatArray(to - from + 1) { values[from + it] }
            buf.sort()
            buf[buf.size / 2]
        }
    }

    private fun median(values: List<Float>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[mid - 1].toDouble() + sorted[mid].toDouble()) / 2.0
        } else {
            sorted[mid].toDouble()
        }
    }

    private fun nextPow2(value: Int): Int {
        var p = 1
        while (p < value) p = p shl 1
        return p
    }

    companion object {
        const val SAMPLE_COUNT = 11
        private const val MIN_VOICED_FRAMES = 6
        private const val YIN_THRESHOLD = 0.16f
        private val BASELINE_OFFSETS = floatArrayOf(
            -0.25f, -0.20f, -0.15f, -0.10f, -0.05f, 0f,
            0.05f, 0.10f, 0.15f, 0.20f, 0.25f
        )

        /** 与 assets/tone_templates.json 一致的四声 11 点归一化 F0 曲线。 */
        val DEFAULT_TEMPLATES: Map<Int, FloatArray> = mapOf(
            1 to floatArrayOf(0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f),
            2 to floatArrayOf(0.45f, 0.50f, 0.55f, 0.60f, 0.65f, 0.70f, 0.75f, 0.80f, 0.85f, 0.90f, 0.95f),
            3 to floatArrayOf(0.65f, 0.60f, 0.55f, 0.45f, 0.35f, 0.25f, 0.35f, 0.48f, 0.60f, 0.70f, 0.80f),
            4 to floatArrayOf(0.95f, 0.875f, 0.80f, 0.725f, 0.65f, 0.575f, 0.50f, 0.425f, 0.35f, 0.275f, 0.20f)
        )

        /**
         * 从 tone_templates.json 内容解析模板（支持顶层 "tone1".."tone4" 或
         * "templates" 下的 "f0" 数组）；解析失败时回退到内置默认曲线。
         */
        fun fromJson(json: String): ToneScorer {
            val parsed = parseTemplates(json)
            return ToneScorer(if (parsed.size == 4) parsed else DEFAULT_TEMPLATES)
        }

        private fun parseTemplates(json: String): Map<Int, FloatArray> {
            val result = LinkedHashMap<Int, FloatArray>()
            for (tone in 1..4) {
                parseFloatArrayAfterKey(json, "tone$tone")?.let { result[tone] = it }
            }
            if (result.size == 4) return result
            result.clear()
            var searchFrom = 0
            for (tone in 1..4) {
                val idx = json.indexOf("\"f0\"", searchFrom)
                if (idx < 0) break
                val arr = parseFloatArrayFrom(json, idx + 4) ?: break
                result[tone] = arr
                searchFrom = idx + 4
            }
            return result
        }

        private fun parseFloatArrayAfterKey(json: String, key: String): FloatArray? {
            val keyIdx = json.indexOf("\"$key\"")
            if (keyIdx < 0) return null
            return parseFloatArrayFrom(json, keyIdx + key.length + 2)
        }

        private fun parseFloatArrayFrom(json: String, from: Int): FloatArray? {
            val start = json.indexOf('[', from)
            if (start < 0) return null
            val end = json.indexOf(']', start)
            if (end < 0) return null
            val body = json.substring(start + 1, end)
            if (body.isBlank()) return null
            val values = body.split(',').mapNotNull { it.trim().toFloatOrNull() }
            return if (values.size >= SAMPLE_COUNT) FloatArray(SAMPLE_COUNT) { values[it] } else null
        }
    }
}
