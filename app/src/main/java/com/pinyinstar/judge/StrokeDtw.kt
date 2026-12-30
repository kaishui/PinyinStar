package com.pinyinstar.judge

import com.pinyinstar.core.StrokeJudgePort
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 描红笔顺判分器（纯 Kotlin，零 Android 依赖）。
 *
 * 解析 strokeOrderJson（`[[[x,y],[x,y]],...]`，按笔顺、坐标归一化 0..1），
 * 笔数不符直接返回低分（由上层 fromTrace 标记 STROKE_ORDER）；
 * 笔数一致时逐笔等弧长重采样 + 带 Sakoe-Chiba 带的 DTW 轨迹相似度，
 * 并兼顾起笔/收笔方向、位置和整体走向。综合分 = 笔顺 40% + 轨迹 60%。
 */
class StrokeDtw : StrokeJudgePort {

    override fun score(
        userStrokes: List<List<Pair<Float, Float>>>,
        templateJson: String
    ): Float {
        val template = try {
            parseTemplate(templateJson)
        } catch (_: Throwable) {
            emptyList()
        }
        if (template.isEmpty() || userStrokes.isEmpty()) return 0f
        // 笔数不符：直接低分，上层据此标记 STROKE_ORDER
        if (userStrokes.size != template.size) return 0f

        var trajectorySum = 0f
        var correctDirection = 0
        for (i in template.indices) {
            val user = resample(userStrokes[i], RESAMPLE_COUNT)
            val target = resample(template[i], RESAMPLE_COUNT)
            val cosine = directionCosine(user, target)
            if (cosine >= 0.3f) correctDirection++

            val dtwAvg = dtwDistance(user, target)
            val dtwScore = 100.0 * exp(-6.0 * dtwAvg)
            val startEnd = (distance(user.first(), target.first()) + distance(user.last(), target.last())) / 2.0
            val endpointScore = 100.0 * exp(-8.0 * startEnd)
            val directionScore = if (cosine > 0f) 100.0 * cosine.toDouble().pow(1.5) else 0.0

            trajectorySum += (0.70 * dtwScore + 0.15 * endpointScore + 0.15 * directionScore).toFloat()
        }
        val orderScore = 100f * correctDirection / template.size
        val trajectoryScore = trajectorySum / template.size
        return (ORDER_WEIGHT * orderScore + TRAJECTORY_WEIGHT * trajectoryScore).coerceIn(0f, 100f)
    }

    /** 解析 `[[[x,y],[x,y]],...]` 格式的笔顺模板。 */
    fun parseTemplate(json: String): List<List<Pair<Float, Float>>> {
        val cursor = Cursor(json)
        cursor.skipWhitespace()
        cursor.expect('[')
        val strokes = ArrayList<List<Pair<Float, Float>>>()
        cursor.skipWhitespace()
        while (!cursor.atEnd() && cursor.peek() != ']') {
            cursor.expect('[')
            val points = ArrayList<Pair<Float, Float>>()
            cursor.skipWhitespace()
            while (!cursor.atEnd() && cursor.peek() != ']') {
                cursor.expect('[')
                val x = cursor.readNumber()
                cursor.expect(',')
                val y = cursor.readNumber()
                cursor.expect(']')
                points.add(x to y)
                cursor.skipWhitespace()
                if (cursor.peek() == ',') cursor.advance()
                cursor.skipWhitespace()
            }
            cursor.expect(']')
            strokes.add(points)
            cursor.skipWhitespace()
            if (cursor.peek() == ',') cursor.advance()
            cursor.skipWhitespace()
        }
        return strokes
    }

    /** 等弧长重采样到固定点数，保证不同采样密度的轨迹可比。 */
    fun resample(points: List<Pair<Float, Float>>, count: Int = RESAMPLE_COUNT): List<Pair<Float, Float>> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return List(count) { points.first() }

        val lengths = FloatArray(points.size)
        var total = 0f
        for (i in 1 until points.size) {
            total += distance(points[i - 1], points[i])
            lengths[i] = total
        }
        if (total < 1e-6f) return List(count) { points.first() }

        val result = ArrayList<Pair<Float, Float>>(count)
        var seg = 1
        for (k in 0 until count) {
            val target = total * k / (count - 1)
            while (seg < lengths.lastIndex && lengths[seg] < target) seg++
            val segStart = lengths[seg - 1]
            val segLength = lengths[seg] - segStart
            val ratio = if (segLength > 1e-6f) ((target - segStart) / segLength).coerceIn(0f, 1f) else 0f
            val p0 = points[seg - 1]
            val p1 = points[seg]
            result.add(p0.first + (p1.first - p0.first) * ratio to
                p0.second + (p1.second - p0.second) * ratio)
        }
        return result
    }

    /** 带 Sakoe-Chiba 约束带的 DTW 平均点距（归一化坐标空间）。 */
    fun dtwDistance(
        a: List<Pair<Float, Float>>,
        b: List<Pair<Float, Float>>,
        band: Int = DTW_BAND
    ): Float {
        if (a.isEmpty() || b.isEmpty()) return 1f
        val n = a.size
        val m = b.size
        val width = max(band, abs(n - m) + 1)
        val inf = 1e9f
        val dp = Array(n) { FloatArray(m) { inf } }
        dp[0][0] = distance(a[0], b[0])
        for (i in 0 until n) {
            for (j in max(0, i - width)..min(m - 1, i + width)) {
                if (i == 0 && j == 0) continue
                val cost = distance(a[i], b[j])
                val bestPrev = when {
                    i > 0 && j > 0 -> min(dp[i - 1][j - 1], min(dp[i - 1][j], dp[i][j - 1]))
                    i > 0 -> dp[i - 1][j]
                    else -> dp[i][j - 1]
                }
                if (bestPrev < inf) dp[i][j] = bestPrev + cost
            }
        }
        val total = dp[n - 1][m - 1]
        return if (total >= inf) 1f else total / ((n + m) / 2f)
    }

    private fun directionCosine(
        a: List<Pair<Float, Float>>,
        b: List<Pair<Float, Float>>
    ): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val ax = a.last().first - a.first().first
        val ay = a.last().second - a.first().second
        val bx = b.last().first - b.first().first
        val by = b.last().second - b.first().second
        val na = hypot(ax, ay)
        val nb = hypot(bx, by)
        if (na < 1e-6f && nb < 1e-6f) return 1f
        if (na < 1e-6f || nb < 1e-6f) return 0f
        return ((ax * bx + ay * by) / (na * nb)).coerceIn(-1f, 1f)
    }

    private fun distance(a: Pair<Float, Float>, b: Pair<Float, Float>): Float =
        sqrt((a.first - b.first).toDouble().pow(2) + (a.second - b.second).toDouble().pow(2)).toFloat()

    private class Cursor(private val text: String) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length
        fun peek(): Char = text[pos]
        fun advance() { pos++ }
        fun skipWhitespace() {
            while (!atEnd() && text[pos].isWhitespace()) pos++
        }
        fun expect(ch: Char) {
            skipWhitespace()
            if (atEnd() || text[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at $pos in $text")
            }
            pos++
        }
        fun readNumber(): Float {
            skipWhitespace()
            val start = pos
            if (!atEnd() && (text[pos] == '-' || text[pos] == '+')) pos++
            while (!atEnd() && (text[pos].isDigit() || text[pos] == '.' || text[pos] == 'e' || text[pos] == 'E' ||
                text[pos] == '-' || text[pos] == '+')) pos++
            return text.substring(start, pos).toFloat()
        }
    }

    companion object {
        const val RESAMPLE_COUNT = 24
        const val DTW_BAND = 4
        const val ORDER_WEIGHT = 0.4f
        const val TRAJECTORY_WEIGHT = 0.6f
    }
}
