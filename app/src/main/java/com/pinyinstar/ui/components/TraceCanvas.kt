package com.pinyinstar.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarShapes
import com.pinyinstar.ui.theme.PinyinStarTypography
import org.json.JSONArray
import kotlin.math.hypot

/**
 * 描红手写画布。
 *
 * 通过 [pointerInput] 采集归一化到 0..1 的笔迹 `List<List<Pair<Float, Float>>>`，
 * 与 StrokeDtw.parseTemplate 的模板坐标系一致，可直接交给 [com.pinyinstar.core.StrokeJudgePort] 判分。
 * 支持半透明字/拼音底图、引导路径、撤销 / 重做 / 清空与提交。
 */
@Composable
fun TraceCanvas(
    guideText: String,
    modifier: Modifier = Modifier,
    templateJson: String? = null,
    guidePath: List<List<Pair<Float, Float>>> = emptyList(),
    strokes: List<List<Pair<Float, Float>>>? = null,
    onStrokesChange: (List<List<Pair<Float, Float>>>) -> Unit = {},
    onSubmit: (List<List<Pair<Float, Float>>>) -> Unit = {},
    strokeColor: Color = PinyinStarColors.SakuraDeep,
    showGuide: Boolean = true,
    enabled: Boolean = true,
    showControls: Boolean = true
) {
    val parsedTemplate = remember(templateJson) { parseStrokeTemplate(templateJson) }
    val path = remember(guidePath, parsedTemplate) {
        if (guidePath.isNotEmpty()) guidePath else parsedTemplate
    }

    val userStrokes = remember { mutableStateListOf<List<Pair<Float, Float>>>() }
    val redoStack = remember { mutableStateListOf<List<Pair<Float, Float>>>() }
    var activeStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }

    LaunchedEffect(strokes) {
        if (strokes != null && strokes != userStrokes.toList()) {
            userStrokes.clear()
            userStrokes.addAll(strokes)
            redoStack.clear()
        }
    }

    val notify: () -> Unit = { onStrokesChange(userStrokes.toList()) }

    fun commit(points: List<Pair<Float, Float>>) {
        val normalized = when {
            points.isEmpty() -> emptyList()
            points.size == 1 -> listOf(points.first(), points.first())
            else -> points
        }
        if (normalized.isNotEmpty()) {
            userStrokes.add(normalized)
            redoStack.clear()
            notify()
        }
        activeStroke = emptyList()
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.CreamWhite)
                .border(2.dp, PinyinStarColors.SakuraSoft, PinyinStarShapes.Card)
        ) {
            // 半透明字 / 拼音底图
            if (showGuide) {
                Text(
                    text = guideText,
                    fontSize = 112.sp,
                    fontWeight = FontWeight.Bold,
                    color = PinyinStarColors.CaramelBrown.copy(alpha = 0.16f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        var current = mutableListOf<Pair<Float, Float>>()
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                current = mutableListOf(normalize(startOffset, size))
                                activeStroke = current.toList()
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val p = normalize(change.position, size)
                                val last = current.lastOrNull()
                                if (last == null || hypot(p.first - last.first, p.second - last.second) > 0.005f) {
                                    current.add(p)
                                    activeStroke = current.toList()
                                }
                            },
                            onDragEnd = { commit(current) },
                            onDragCancel = { commit(current) }
                        )
                    }
            ) {
                val c = PinyinStarColors
                val pad = size.minDimension * 0.07f
                val grid = Size(size.width - pad * 2f, size.height - pad * 2f)
                val gx = pad
                val gy = pad
                // 米字格与外框
                drawRoundRect(
                    color = c.SakuraSoft,
                    topLeft = Offset(gx, gy),
                    size = grid,
                    cornerRadius = CornerRadius(16.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx())
                )
                drawLine(
                    color = c.PeachOrange.copy(alpha = 0.6f),
                    start = Offset(gx + grid.width / 2f, gy),
                    end = Offset(gx + grid.width / 2f, gy + grid.height),
                    strokeWidth = 1.2.dp.toPx()
                )
                drawLine(
                    color = c.PeachOrange.copy(alpha = 0.6f),
                    start = Offset(gx, gy + grid.height / 2f),
                    end = Offset(gx + grid.width, gy + grid.height / 2f),
                    strokeWidth = 1.2.dp.toPx()
                )
                drawLine(
                    color = c.PeachOrange.copy(alpha = 0.32f),
                    start = Offset(gx, gy),
                    end = Offset(gx + grid.width, gy + grid.height),
                    strokeWidth = 1.dp.toPx()
                )
                drawLine(
                    color = c.PeachOrange.copy(alpha = 0.32f),
                    start = Offset(gx + grid.width, gy),
                    end = Offset(gx, gy + grid.height),
                    strokeWidth = 1.dp.toPx()
                )

                fun toCanvas(points: List<Pair<Float, Float>>): List<Offset> =
                    points.map { (x, y) ->
                        Offset(gx + x.coerceIn(0f, 1f) * grid.width, gy + y.coerceIn(0f, 1f) * grid.height)
                    }

                // 引导路径（淡紫色半透明虚线感轨迹 + 起笔小星星）
                if (showGuide) {
                    for (stroke in path) {
                        val pts = toCanvas(stroke)
                        if (pts.size >= 2) {
                            val guidePathObj = Path().apply {
                                moveTo(pts.first().x, pts.first().y)
                                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                            }
                            drawPath(
                                guidePathObj,
                                c.TaroPurple.copy(alpha = 0.42f),
                                style = Stroke(
                                    width = 10.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                            drawCircle(
                                color = c.TaroDeep.copy(alpha = 0.7f),
                                radius = 5.dp.toPx(),
                                center = pts.first()
                            )
                        }
                    }
                }

                // 用户已提交笔迹
                for (stroke in userStrokes) {
                    drawStroke(toCanvas(stroke), strokeColor, 8.dp.toPx())
                }
                // 正在书写的笔迹
                if (activeStroke.isNotEmpty()) {
                    drawStroke(toCanvas(activeStroke), c.MintDeep, 9.dp.toPx())
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = if (path.isEmpty()) {
                "用小手指沿着淡淡的字影慢慢描吧～ 已写 ${userStrokes.size} 笔"
            } else {
                "按笔顺描一描：第 ${(userStrokes.size + 1).coerceAtMost(path.size)} / ${path.size} 笔 · 已写 ${userStrokes.size} 笔"
            },
            style = PinyinStarTypography.labelMedium,
            textAlign = TextAlign.Center
        )

        if (showControls) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CandyButton(
                    text = "撤销",
                    onClick = {
                        if (userStrokes.isNotEmpty()) {
                            redoStack.add(userStrokes.removeAt(userStrokes.lastIndex))
                            notify()
                        }
                    },
                    enabled = enabled && userStrokes.isNotEmpty(),
                    containerColor = PinyinStarColors.PeachOrange,
                    fontSize = 16,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                CandyButton(
                    text = "重做",
                    onClick = {
                        if (redoStack.isNotEmpty()) {
                            userStrokes.add(redoStack.removeAt(redoStack.lastIndex))
                            notify()
                        }
                    },
                    enabled = enabled && redoStack.isNotEmpty(),
                    containerColor = PinyinStarColors.TaroPurple,
                    fontSize = 16,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                CandyButton(
                    text = "清空",
                    onClick = {
                        userStrokes.clear()
                        redoStack.clear()
                        activeStroke = emptyList()
                        notify()
                    },
                    enabled = enabled && userStrokes.isNotEmpty(),
                    containerColor = PinyinStarColors.BlushPink,
                    fontSize = 16,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(10.dp))
            CandyButton(
                text = "描好啦，交给老师看看",
                onClick = { onSubmit(userStrokes.toList()) },
                enabled = enabled && userStrokes.isNotEmpty(),
                containerColor = PinyinStarColors.MintGreen,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
            )
        }
    }
}

private fun normalize(position: Offset, canvasSize: IntSize): Pair<Float, Float> {
    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
    return (position.x / w).coerceIn(0f, 1f) to (position.y / h).coerceIn(0f, 1f)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStroke(
    points: List<Offset>,
    color: Color,
    width: Float
) {
    if (points.size < 2) {
        if (points.isNotEmpty()) {
            drawCircle(color, radius = width / 2f, center = points.first())
        }
        return
    }
    val path = Path().apply {
        moveTo(points.first().x, points.first().y)
        for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
    }
    drawPath(
        path,
        color,
        style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}

/** 解析 StrokeDtw 使用的 `[[[x,y],[x,y]],...]` 归一化笔顺模板 JSON。 */
fun parseStrokeTemplate(json: String?): List<List<Pair<Float, Float>>> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val root = JSONArray(json)
        val result = ArrayList<List<Pair<Float, Float>>>()
        for (i in 0 until root.length()) {
            val strokeArr = root.optJSONArray(i) ?: continue
            val pts = ArrayList<Pair<Float, Float>>()
            for (j in 0 until strokeArr.length()) {
                val point = strokeArr.optJSONArray(j) ?: continue
                if (point.length() < 2) continue
                pts.add(
                    point.optDouble(0, 0.0).toFloat().coerceIn(0f, 1f) to
                        point.optDouble(1, 0.0).toFloat().coerceIn(0f, 1f)
                )
            }
            if (pts.isNotEmpty()) result.add(pts)
        }
        result
    } catch (_: Exception) {
        emptyList()
    }
}
