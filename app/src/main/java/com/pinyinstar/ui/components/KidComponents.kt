package com.pinyinstar.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinyinstar.core.AudioPlayerPort
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarShapes
import com.pinyinstar.ui.theme.PinyinStarTypography
import com.pinyinstar.ui.theme.drawFivePointStar
import com.pinyinstar.ui.theme.drawFourPointStar
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Q 版「拼音小精灵」表情。 */
enum class MascotMood { Idle, Happy, Encourage }

/** 四声归一化 F0 曲线（与 assets/tone_templates.json 一致）。 */
private val TONE_F0 = mapOf(
    1 to listOf(0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f, 0.72f),
    2 to listOf(0.45f, 0.50f, 0.55f, 0.60f, 0.65f, 0.70f, 0.75f, 0.80f, 0.85f, 0.90f, 0.95f),
    3 to listOf(0.65f, 0.60f, 0.55f, 0.45f, 0.35f, 0.25f, 0.35f, 0.48f, 0.60f, 0.70f, 0.80f),
    4 to listOf(0.95f, 0.875f, 0.80f, 0.725f, 0.65f, 0.575f, 0.50f, 0.425f, 0.35f, 0.275f, 0.20f)
)

private val TONE_LABELS = mapOf(
    1 to "一声 · 平平的",
    2 to "二声 · 往上扬",
    3 to "三声 · 拐个小弯",
    4 to "四声 · 往下滑"
)

/** Canvas 自绘 Q 版拼音小精灵：粉色圆脸 + 猫耳 + 蝴蝶结 + 腮红 + 随反馈变化的表情。 */
@Composable
fun MascotSprite(
    modifier: Modifier = Modifier,
    mood: MascotMood = MascotMood.Idle,
    size: Dp = 120.dp,
    animate: Boolean = true
) {
    val bob = if (animate) {
        val transition = rememberInfiniteTransition()
        transition.animateFloat(
            initialValue = -3f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Reverse)
        ).value
    } else 0f

    Canvas(modifier = modifier.size(size)) {
        val cw = this.size.width
        val ch = this.size.height
        val u = minOf(cw, ch) / 100f
        fun p(v: Number) = v.toFloat() * u
        val c = PinyinStarColors
        translate(0f, p(bob)) {
            // 柔和落影
            drawOval(
                color = c.SoftShadow.copy(alpha = 0.30f),
                topLeft = Offset(p(20), p(85)),
                size = Size(p(60), p(10))
            )
            // 小猫耳
            drawCatEar(p(18), p(34), p(15), p(8), p(40), p(26), c.SakuraPink)
            drawCatEar(p(82), p(34), p(85), p(8), p(60), p(26), c.SakuraPink)
            drawCatEar(p(22), p(31), p(19), p(15), p(36), p(27), c.BlushPink)
            drawCatEar(p(78), p(31), p(81), p(15), p(64), p(27), c.BlushPink)
            // 圆脸
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(c.SakuraSoft, c.SakuraPink),
                    center = Offset(p(40), p(38)),
                    radius = p(46)
                ),
                radius = p(33),
                center = Offset(p(50), p(54))
            )
            // 高光
            drawOval(
                color = c.White.copy(alpha = 0.55f),
                topLeft = Offset(p(29), p(30)),
                size = Size(p(16), p(8))
            )
            // 蝴蝶结（左耳旁）
            drawBow(Offset(p(25), p(23)), p(11), c.TaroPurple, c.TaroDeep)
            // 腮红
            drawOval(
                color = c.SakuraDeep.copy(alpha = 0.42f),
                topLeft = Offset(p(23), p(59)),
                size = Size(p(13), p(8))
            )
            drawOval(
                color = c.SakuraDeep.copy(alpha = 0.42f),
                topLeft = Offset(p(64), p(59)),
                size = Size(p(13), p(8))
            )
            // 表情
            when (mood) {
                MascotMood.Idle -> {
                    drawRoundEye(p(39), p(51), p(3.4), c.CaramelBrown)
                    drawRoundEye(p(61), p(51), p(3.4), c.CaramelBrown)
                    drawSmile(Offset(p(50), p(62)), p(7), c.CaramelBrown, filled = false)
                }
                MascotMood.Happy -> {
                    drawHappyEye(p(39), p(51), p(5), c.CaramelBrown)
                    drawHappyEye(p(61), p(51), p(5), c.CaramelBrown)
                    drawSmile(Offset(p(50), p(61)), p(8.5f), c.SakuraDeep, filled = true)
                }
                MascotMood.Encourage -> {
                    drawRoundEye(p(38), p(50), p(4.6), c.CaramelBrown)
                    drawRoundEye(p(62), p(50), p(4.6), c.CaramelBrown)
                    drawFourPointStar(Offset(p(39), p(48)), p(1.6), c.White)
                    drawFourPointStar(Offset(p(63), p(48)), p(1.6), c.White)
                    drawOval(
                        color = c.SakuraDeep,
                        topLeft = Offset(p(44), p(59)),
                        size = Size(p(12), p(11))
                    )
                    drawOval(
                        color = c.PeachOrange,
                        topLeft = Offset(p(46.5f), p(65)),
                        size = Size(p(7), p(4))
                    )
                }
            }
            // 奖励小星星
            if (mood != MascotMood.Idle) {
                drawFourPointStar(Offset(p(86), p(22)), p(5), c.PeachDeep.copy(alpha = 0.85f))
                drawFourPointStar(Offset(p(12), p(48)), p(3.5), c.TaroPurple.copy(alpha = 0.8f))
                drawFourPointStar(Offset(p(84), p(66)), p(3), c.MintDeep.copy(alpha = 0.8f))
            }
        }
    }
}

private fun DrawScope.drawCatEar(
    x1: Float, y1: Float, tipX: Float, tipY: Float, x2: Float, y2: Float, color: Color
) {
    val path = Path().apply {
        moveTo(x1, y1)
        quadraticBezierTo(tipX - 4f, tipY + 8f, tipX, tipY)
        quadraticBezierTo(tipX + 5f, tipY + 9f, x2, y2)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawBow(center: Offset, radius: Float, color: Color, accent: Color) {
    rotate(-25f, center) {
        drawOval(
            color = color,
            topLeft = Offset(center.x - radius * 1.55f, center.y - radius * 0.72f),
            size = Size(radius * 1.5f, radius * 1.44f)
        )
    }
    rotate(25f, center) {
        drawOval(
            color = color,
            topLeft = Offset(center.x + radius * 0.05f, center.y - radius * 0.72f),
            size = Size(radius * 1.5f, radius * 1.44f)
        )
    }
    drawCircle(color = accent, radius = radius * 0.45f, center = center)
    drawCircle(color = PinyinStarColors.White.copy(alpha = 0.6f), radius = radius * 0.18f, center = center)
}

private fun DrawScope.drawRoundEye(x: Float, y: Float, r: Float, color: Color) {
    drawCircle(color = color, radius = r, center = Offset(x, y))
    drawCircle(color = PinyinStarColors.White, radius = r * 0.34f, center = Offset(x - r * 0.3f, y - r * 0.3f))
}

private fun DrawScope.drawHappyEye(x: Float, y: Float, r: Float, color: Color) {
    val path = Path().apply {
        moveTo(x - r, y + r * 0.3f)
        quadraticBezierTo(x, y - r * 1.2f, x + r, y + r * 0.3f)
    }
    drawPath(path, color, style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round))
}

private fun DrawScope.drawSmile(center: Offset, r: Float, color: Color, filled: Boolean) {
    if (filled) {
        val path = Path().apply {
            moveTo(center.x - r, center.y - r * 0.2f)
            quadraticBezierTo(center.x, center.y + r * 1.6f, center.x + r, center.y - r * 0.2f)
            close()
        }
        drawPath(path, color)
    } else {
        val path = Path().apply {
            moveTo(center.x - r * 0.6f, center.y)
            quadraticBezierTo(center.x, center.y + r * 0.9f, center.x + r * 0.6f, center.y)
        }
        drawPath(path, color, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** 五角星图标（实心 / 空心）。 */
@Composable
fun StarIcon(
    filled: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    color: Color = PinyinStarColors.PeachDeep
) {
    Canvas(modifier = modifier.size(size)) {
        val c = center
        drawFivePointStar(
            center = c,
            radius = minOf(this.size.width, this.size.height) * 0.46f,
            color = if (filled) color else PinyinStarColors.White.copy(alpha = 0.65f),
            stroke = if (filled) null else PinyinStarColors.DisabledGray
        )
    }
}

/** 蝴蝶结装饰徽章。 */
@Composable
fun BowDecoration(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    color: Color = PinyinStarColors.TaroPurple
) {
    Canvas(modifier = modifier.size(size)) {
        drawBow(center, minOf(this.size.width, this.size.height) * 0.28f, color, PinyinStarColors.SakuraDeep)
    }
}

/** 小喇叭图标，可绘制声波表示播放中。 */
@Composable
fun SpeakerIcon(
    modifier: Modifier = Modifier,
    color: Color = PinyinStarColors.CaramelBrown,
    sounding: Boolean = false
) {
    Canvas(modifier = modifier.size(32.dp)) {
        val w = size.width
        val h = size.height
        val body = Path().apply {
            moveTo(w * 0.12f, h * 0.38f)
            lineTo(w * 0.34f, h * 0.38f)
            lineTo(w * 0.56f, h * 0.18f)
            lineTo(w * 0.56f, h * 0.82f)
            lineTo(w * 0.34f, h * 0.62f)
            lineTo(w * 0.12f, h * 0.62f)
            close()
        }
        drawPath(body, color)
        val waveColor = if (sounding) PinyinStarColors.SakuraDeep else color.copy(alpha = 0.75f)
        drawArc(
            color = waveColor,
            startAngle = -48f,
            sweepAngle = 96f,
            useCenter = false,
            topLeft = Offset(w * 0.42f, h * 0.28f),
            size = Size(w * 0.32f, h * 0.44f),
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )
        if (sounding) {
            drawArc(
                color = waveColor.copy(alpha = 0.7f),
                startAngle = -48f,
                sweepAngle = 96f,
                useCenter = false,
                topLeft = Offset(w * 0.32f, h * 0.16f),
                size = Size(w * 0.52f, h * 0.68f),
                style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

/** 圆润糖果按钮，触控目标高度 ≥64dp。 */
@Composable
fun CandyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = PinyinStarColors.SakuraPink,
    contentColor: Color = PinyinStarColors.CaramelBrown,
    icon: (@Composable () -> Unit)? = null,
    fontSize: Int = 20
) {
    val startColor = if (enabled) containerColor else PinyinStarColors.DisabledGray
    val endColor = if (enabled) {
        when (containerColor) {
            PinyinStarColors.SakuraPink -> PinyinStarColors.SakuraDeep
            PinyinStarColors.MintGreen -> PinyinStarColors.MintDeep
            PinyinStarColors.TaroPurple -> PinyinStarColors.TaroDeep
            PinyinStarColors.PeachOrange -> PinyinStarColors.PeachDeep
            else -> containerColor
        }
    } else PinyinStarColors.DisabledGray

    Box(
        modifier = modifier
            .heightIn(min = 64.dp)
            .shadow(6.dp, PinyinStarShapes.Button, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Button)
            .background(Brush.verticalGradient(listOf(startColor, endColor)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                icon()
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = text,
                color = if (enabled) contentColor else PinyinStarColors.DisabledText,
                fontSize = fontSize.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** 答对星星 + 花瓣粒子动效。 */
@Composable
fun StarBurst(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onFinished: (() -> Unit)? = null
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible) {
            progress.snapTo(0f)
            progress.animateTo(1f, animationSpec = tween(1000, easing = FastOutSlowInEasing))
            onFinished?.invoke()
        }
    }
    if (visible) {
        Canvas(modifier = modifier) {
            val p = progress.value
            val cx = size.width / 2f
            val cy = size.height / 2f
            val maxR = minOf(size.width, size.height) * 0.42f
            val alpha = (1f - p).coerceIn(0f, 1f)
            val c = PinyinStarColors
            for (i in 0 until 16) {
                val angle = (i * 2 * PI / 16 + 0.2).toFloat()
                val distance = maxR * (0.25f + 0.9f * p)
                val x = cx + cos(angle) * distance
                val y = cy + sin(angle) * distance + p * p * maxR * 0.25f
                val particleColor = when (i % 4) {
                    0 -> c.SakuraDeep
                    1 -> c.MintDeep
                    2 -> c.PeachDeep
                    else -> c.TaroPurple
                }.copy(alpha = alpha)
                if (i % 2 == 0) {
                    rotate((i * 37 + p * 180).toFloat(), Offset(x, y)) {
                        drawOval(
                            color = particleColor,
                            topLeft = Offset(x - 9f, y - 5f),
                            size = Size(18f, 10f)
                        )
                    }
                } else {
                    drawFourPointStar(Offset(x, y), 10f * (1f - 0.35f * p), particleColor)
                }
            }
            drawFourPointStar(Offset(cx, cy), 22f * (1.1f - 0.4f * p), c.PeachDeep.copy(alpha = alpha * 0.9f))
        }
    }
}

/** 全屏彩纸与花瓣庆祝动效，不拦截触摸事件。 */
@Composable
fun ConfettiOverlay(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onFinished: (() -> Unit)? = null
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible) {
            progress.snapTo(0f)
            progress.animateTo(1f, animationSpec = tween(1600, easing = FastOutSlowInEasing))
            onFinished?.invoke()
        }
    }
    if (visible) {
        Canvas(modifier = modifier) {
            val p = progress.value
            val c = PinyinStarColors
            val colors = listOf(c.SakuraPink, c.MintGreen, c.TaroPurple, c.PeachOrange, c.SakuraDeep)
            for (i in 0 until 28) {
                val seedX = ((i * 37) % 100) / 100f
                val seedY = ((i * 53) % 100) / 100f
                val x = size.width * seedX + sin(p * 6f + i) * 22f
                val y = size.height * (seedY + p * 0.55f - 0.2f)
                if (y < -20f || y > size.height + 20f) continue
                val alpha = (1f - p * 0.8f).coerceIn(0f, 1f)
                val color = colors[i % colors.size].copy(alpha = alpha)
                rotate((i * 43 + p * 320).toFloat(), Offset(x, y)) {
                    if (i % 3 == 0) {
                        drawFourPointStar(Offset(x, y), 7f + (i % 3) * 2f, color)
                    } else {
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(x - 7f, y - 4f),
                            size = Size(14f, 8f),
                            cornerRadius = CornerRadius(4f)
                        )
                    }
                }
            }
        }
    }
}

/** 点读卡：大字展示 + 喇叭点读，调用 [AudioPlayerPort]。 */
@Composable
fun PinyinCard(
    text: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    audioId: String? = null,
    audioPlayer: AudioPlayerPort? = null,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    speed: Float = 1f,
    showSpeaker: Boolean = true,
    minHeight: Dp = 148.dp
) {
    var sounding by remember { mutableStateOf(false) }
    val play: () -> Unit = {
        if (enabled) {
            sounding = true
            if (!audioId.isNullOrBlank()) {
                audioPlayer?.playAudio(audioId, speed)
            } else {
                audioPlayer?.speakText(text)
            }
            onClick?.invoke()
        }
    }
    LaunchedEffect(sounding) {
        if (sounding) {
            kotlinx.coroutines.delay(900)
            sounding = false
        }
    }
    val bg = if (selected) PinyinStarColors.MintSoft else PinyinStarColors.BlushPink
    val borderColor = if (selected) PinyinStarColors.MintDeep else PinyinStarColors.SakuraSoft

    Box(
        modifier = modifier
            .heightIn(min = minHeight)
            .shadow(6.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Card)
            .background(bg)
            .border(2.dp, borderColor, PinyinStarShapes.Card)
            .clickable(enabled = enabled, onClick = play)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = text,
                style = PinyinStarTypography.displayMedium,
                textAlign = TextAlign.Center,
                color = PinyinStarColors.CaramelBrown
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = PinyinStarTypography.labelMedium,
                    textAlign = TextAlign.Center
                )
            }
            if (showSpeaker) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    SpeakerIcon(sounding = sounding)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "点我听一听",
                        color = PinyinStarColors.MutedBrown,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/** 四声曲线动画：绘制五线格与归一化 F0 走向，附带声调名称。 */
@Composable
fun ToneCurve(
    tone: Int,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    showLabel: Boolean = true,
    highlight: Boolean = false
) {
    val safeTone = tone.coerceIn(1, 4)
    val f0 = TONE_F0.getValue(safeTone)
    val curveAnim = remember { Animatable(0f) }
    LaunchedEffect(safeTone, animate) {
        if (animate) {
            curveAnim.snapTo(0f)
            curveAnim.animateTo(1f, animationSpec = tween(700))
        }
    }
    val progress = if (animate) curveAnim.value else 1f
    val curveColor = if (highlight) PinyinStarColors.SakuraDeep else PinyinStarColors.TaroDeep

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            modifier = Modifier
                .size(width = 140.dp, height = 84.dp)
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.CreamWhite)
        ) {
            val c = PinyinStarColors
            val padX = size.width * 0.14f
            val padY = size.height * 0.16f
            val innerW = size.width - padX * 2f
            val innerH = size.height - padY * 2f
            // 柔和三线格
            for (i in 0..2) {
                val y = padY + innerH * (i / 2f)
                drawLine(
                    color = c.PeachOrange.copy(alpha = 0.65f),
                    start = Offset(padX * 0.5f, y),
                    end = Offset(size.width - padX * 0.5f, y),
                    strokeWidth = 1.2.dp.toPx()
                )
            }
            drawLine(
                color = c.BlushPink,
                start = Offset(size.width / 2f, padY * 0.6f),
                end = Offset(size.width / 2f, size.height - padY * 0.6f),
                strokeWidth = 1.2.dp.toPx()
            )
            val pointAt = { index: Int ->
                val ratio = index / (f0.size - 1).toFloat()
                Offset(padX + innerW * ratio, padY + innerH * (1f - f0[index]))
            }
            val totalSegments = (f0.size - 1) * progress
            val full = totalSegments.toInt()
            val path = Path().apply {
                moveTo(pointAt(0).x, pointAt(0).y)
                for (i in 1..full) {
                    val pt = pointAt(i)
                    lineTo(pt.x, pt.y)
                }
                if (full < f0.size - 1) {
                    val fraction = totalSegments - full
                    val a = pointAt(full)
                    val b = pointAt(full + 1)
                    lineTo(a.x + (b.x - a.x) * fraction, a.y + (b.y - a.y) * fraction)
                }
            }
            drawPath(path, curveColor, style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            val marker = pointAt(full.coerceAtMost(f0.size - 1))
            drawCircle(c.White, radius = 6.dp.toPx(), center = marker)
            drawCircle(c.SakuraDeep, radius = 4.dp.toPx(), center = marker)
        }
        if (showLabel) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = TONE_LABELS.getValue(safeTone),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = PinyinStarColors.MutedBrown
            )
        }
    }
}

/** 关卡进度星星条。 */
@Composable
fun ProgressStarBar(
    current: Int,
    total: Int,
    modifier: Modifier = Modifier,
    label: String? = null
) {
    val safeTotal = total.coerceAtLeast(1)
    val fraction = (current.coerceIn(0, safeTotal)).toFloat() / safeTotal
    Column(modifier = modifier) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = PinyinStarTypography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        Box(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clip(PinyinStarShapes.Chip)
                .background(PinyinStarColors.BlushPink)
        ) {
            Box(
                modifier = Modifier
                    .fillWidthFraction(fraction)
                    .height(36.dp)
                    .clip(PinyinStarShapes.Chip)
                    .background(
                        Brush.horizontalGradient(
                            listOf(PinyinStarColors.MintGreen, PinyinStarColors.SakuraPink)
                        )
                    )
            )
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                for (i in 1..minOf(total, 10)) {
                    StarIcon(filled = i <= current, size = 22.dp)
                }
            }
        }
    }
}

/** 按 [fraction] 填充宽度的辅助修饰符，避免依赖特定 Compose 版本 API。 */
private fun Modifier.fillWidthFraction(fraction: Float): Modifier =
    this.fillMaxWidth(fraction.coerceIn(0f, 1f))

/** 圆形小图标底托，供录音/设置等按钮复用。 */
@Composable
fun RoundIconBadge(
    modifier: Modifier = Modifier,
    backgroundColor: Color = PinyinStarColors.White,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** 轻柔的弹跳缩放状态，用于答对反馈。 */
@Composable
fun rememberBounceScale(active: Boolean): Float {
    val value by animateFloatAsState(
        targetValue = if (active) 1.08f else 1f,
        animationSpec = tween(260, easing = FastOutSlowInEasing)
    )
    return value
}

/** 小嘴巴口型示意（无外部图片资源）。 */
@Composable
fun MouthDiagram(
    modifier: Modifier = Modifier,
    open: Boolean = false,
    rounded: Boolean = true
) {
    Canvas(modifier = modifier.size(72.dp)) {
        val c = PinyinStarColors
        drawCircle(c.BlushPink, radius = size.minDimension * 0.46f, center = center)
        val w = size.width * (if (open) 0.42f else 0.36f)
        val h = size.height * (if (open) 0.36f else 0.14f)
        drawOval(
            color = c.SakuraDeep,
            topLeft = Offset(center.x - w / 2f, center.y - h / 2f),
            size = Size(w, h)
        )
        if (open && rounded) {
            drawOval(
                color = c.PeachOrange,
                topLeft = Offset(center.x - w * 0.25f, center.y + h * 0.05f),
                size = Size(w * 0.5f, h * 0.35f)
            )
        }
        drawFourPointStar(Offset(size.width * 0.82f, size.height * 0.2f), 6f, c.PeachDeep)
    }
}
