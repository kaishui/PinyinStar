package com.pinyinstar.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinyinstar.core.AudioPlayerPort
import com.pinyinstar.core.Lesson
import com.pinyinstar.ui.components.BowDecoration
import com.pinyinstar.ui.components.MascotSprite
import com.pinyinstar.ui.components.MascotMood
import com.pinyinstar.ui.components.StarIcon
import com.pinyinstar.ui.theme.CandyNebulaBackground
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarShapes
import com.pinyinstar.ui.theme.PinyinStarTypography
import com.pinyinstar.ui.theme.drawFourPointStar
import kotlin.math.sin

/** 与 assets/pinyin_seed.json 对齐的 8 个关卡，供未注入仓储时的展示兜底。 */
val DEFAULT_COURSE_LESSONS: List<Lesson> = listOf(
    Lesson("les_01", 1, "声母启蒙：b p m f d t n l", emptyList(), listOf(
        com.pinyinstar.core.ItemType.READ_CARD, com.pinyinstar.core.ItemType.LISTEN_PICK
    ), listOf(60, 80, 95)),
    Lesson("les_02", 1, "声母进阶：g k h j q x", listOf("les_01"), listOf(
        com.pinyinstar.core.ItemType.READ_CARD, com.pinyinstar.core.ItemType.BLEND
    ), listOf(60, 80, 95)),
    Lesson("les_03", 2, "易混声母辨正：平翘舌与 n/l", listOf("les_01", "les_02"), listOf(
        com.pinyinstar.core.ItemType.LISTEN_PICK, com.pinyinstar.core.ItemType.FOLLOW_READ
    ), listOf(65, 82, 95)),
    Lesson("les_04", 2, "单韵母与四声练习", listOf("les_01"), listOf(
        com.pinyinstar.core.ItemType.TONE_DRILL, com.pinyinstar.core.ItemType.READ_CARD
    ), listOf(60, 80, 95)),
    Lesson("les_05", 3, "复韵母与鼻韵母", listOf("les_04"), listOf(
        com.pinyinstar.core.ItemType.BLEND, com.pinyinstar.core.ItemType.TONE_DRILL
    ), listOf(60, 80, 95)),
    Lesson("les_06", 3, "两拼与三拼拼读", listOf("les_02", "les_05"), listOf(
        com.pinyinstar.core.ItemType.BLEND, com.pinyinstar.core.ItemType.FOLLOW_READ
    ), listOf(65, 82, 95)),
    Lesson("les_07", 4, "整体认读音节", listOf("les_04", "les_06"), listOf(
        com.pinyinstar.core.ItemType.READ_CARD, com.pinyinstar.core.ItemType.LISTEN_PICK,
        com.pinyinstar.core.ItemType.FOLLOW_READ
    ), listOf(65, 82, 95)),
    Lesson("les_08", 4, "常用汉字、词语与描红", listOf("les_06", "les_07"), listOf(
        com.pinyinstar.core.ItemType.TRACE, com.pinyinstar.core.ItemType.PICK_HANZI,
        com.pinyinstar.core.ItemType.FOLLOW_READ
    ), listOf(65, 82, 95))
)

/**
 * 课程地图首页：8 个关卡卡片、每日挑战、家长中心与吉祥物欢迎语。
 * [audioPlayer] 通常注入 AudioRouter（实现 AudioPlayerPort），进入页面时通过 speakText 播放欢迎语。
 */
@Composable
fun HomeScreen(
    onLessonClick: (String) -> Unit = {},
    onDailyChallenge: () -> Unit = {},
    onParentCenter: () -> Unit = {},
    modifier: Modifier = Modifier,
    lessons: List<Lesson> = DEFAULT_COURSE_LESSONS,
    lessonStars: Map<String, Int> = emptyMap(),
    lockedLessonIds: Set<String> = emptySet(),
    audioPlayer: AudioPlayerPort? = null,
    welcomeMessage: String = "欢迎来到拼音星球！今天也一起和拼音小精灵学拼音吧～",
    dailyChallengeDone: Boolean = false,
    totalStars: Int = lessonStars.values.sum(),
    // ---- V3 学习节奏（与 Web 版 habit.js / review-queue.js 同口径，默认值保证旧调用方兼容）----
    habitStreak: Int = 0,
    todayLearned: Int = 0,
    dailyGoal: Int = 3,
    dueReviewCount: Int = 0,
    onReviewClick: () -> Unit = {}
) {
    val displayLessons = if (lessons.size >= 8) {
        lessons.take(8)
    } else {
        (lessons + DEFAULT_COURSE_LESSONS).distinctBy { it.id }.take(8)
    }

    LaunchedEffect(Unit) {
        audioPlayer?.speakText(welcomeMessage)
    }

    CandyNebulaBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 顶部标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BowDecoration(size = 40.dp)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "拼音星球",
                            style = PinyinStarTypography.displayMedium,
                            fontSize = 34.sp
                        )
                        Text(
                            text = "和拼音小精灵一起，甜甜地学会拼音～",
                            style = PinyinStarTypography.labelMedium
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(PinyinStarShapes.Chip)
                        .background(PinyinStarColors.White)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StarIcon(filled = true, size = 24.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "$totalStars / 24",
                        color = PinyinStarColors.CaramelBrown,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // 吉祥物欢迎语气泡
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(6.dp, PinyinStarShapes.Panel, ambientColor = PinyinStarColors.SoftShadow)
                    .clip(PinyinStarShapes.Panel)
                    .background(PinyinStarColors.White.copy(alpha = 0.88f))
                    .clickable { audioPlayer?.speakText(welcomeMessage) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MascotSprite(mood = MascotMood.Happy, size = 96.dp)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "小精灵说：",
                        color = PinyinStarColors.TaroDeep,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = welcomeMessage,
                        style = PinyinStarTypography.bodyLarge,
                        fontSize = 17.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "点一点气泡，再听一遍～",
                        color = PinyinStarColors.MutedBrown,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // V3 学习节奏卡片：连胜火焰 + 今日目标（x/3）进度条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(6.dp, PinyinStarShapes.Panel, ambientColor = PinyinStarColors.SoftShadow)
                    .clip(PinyinStarShapes.Panel)
                    .background(PinyinStarColors.White.copy(alpha = 0.9f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (habitStreak > 0) "🔥 连续学习 $habitStreak 天" else "🔥 今天开始连续学习吧",
                        style = PinyinStarTypography.titleMedium,
                        fontSize = 18.sp,
                        color = PinyinStarColors.CaramelBrown
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "今日目标 $todayLearned/${dailyGoal.coerceAtLeast(1)} 个",
                            style = PinyinStarTypography.labelMedium,
                            color = PinyinStarColors.TaroDeep
                        )
                        Text(
                            text = when {
                                dailyGoal > 0 && todayLearned >= dailyGoal -> "完成啦，真棒！"
                                todayLearned > 0 -> "还差 ${(dailyGoal - todayLearned).coerceAtLeast(0)} 个"
                                else -> "答对 3 个就完成小目标"
                            },
                            style = PinyinStarTypography.labelMedium,
                            color = PinyinStarColors.SakuraDeep
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    DailyGoalBar(
                        progress = when {
                            dailyGoal <= 0 -> 0f
                            else -> todayLearned.toFloat() / dailyGoal.toFloat()
                        }
                    )
                }
            }

            // V3 到期复习卡片：只在有到期错题时显示，点击进入复习模式（从 dueItems 出题）
            if (dueReviewCount > 0) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(6.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
                        .clip(PinyinStarShapes.Card)
                        .background(PinyinStarColors.MintSoft)
                        .border(2.dp, PinyinStarColors.MintGreen.copy(alpha = 0.6f), PinyinStarShapes.Card)
                        .clickable(onClick = onReviewClick)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "📚 有 $dueReviewCount 个小本领该复习啦～",
                        style = PinyinStarTypography.titleMedium,
                        fontSize = 16.sp,
                        color = PinyinStarColors.CaramelBrown,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "去复习 →",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = PinyinStarColors.SakuraDeep
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 每日挑战 + 家长中心入口
            Row(modifier = Modifier.fillMaxWidth()) {
                EntryCard(
                    title = if (dailyChallengeDone) "今日挑战已完成" else "每日小挑战",
                    subtitle = if (dailyChallengeDone) "明天再来收集星星吧" else "答对可得香芋紫徽章",
                    tint = PinyinStarColors.TaroSoft,
                    accent = PinyinStarColors.TaroPurple,
                    iconKind = EntryIcon.STAR,
                    onClick = onDailyChallenge,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                EntryCard(
                    title = "家长中心",
                    subtitle = "报告 · 模型 · 隐私",
                    tint = PinyinStarColors.PeachOrange,
                    accent = PinyinStarColors.PeachDeep,
                    iconKind = EntryIcon.GEAR,
                    onClick = onParentCenter,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = "✿  闯关地图  ✿",
                style = PinyinStarTypography.headlineMedium,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))

            // 8 关樱花粉路径地图（手机单列、平板双列自适应）
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 620.dp
                Box(modifier = Modifier.fillMaxWidth()) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        drawCoursePath(size.width, size.height, wide)
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (wide) {
                            for ((rowIndex, pair) in displayLessons.chunked(2).withIndex()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    pair.forEachIndexed { colIndex, lesson ->
                                        val index = rowIndex * 2 + colIndex
                                        LessonMapCard(
                                            lesson = lesson,
                                            index = index,
                                            stars = lessonStars[lesson.id] ?: 0,
                                            locked = lesson.id in lockedLessonIds,
                                            onClick = { onLessonClick(lesson.id) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(
                                                    start = if (colIndex == 0) 4.dp else 12.dp,
                                                    end = if (colIndex == 0) 12.dp else 4.dp,
                                                    bottom = 16.dp,
                                                    top = if (rowIndex % 2 == 1 && colIndex == 1) 12.dp else 0.dp
                                                )
                                        )
                                    }
                                }
                            }
                        } else {
                            displayLessons.forEachIndexed { index, lesson ->
                                LessonMapCard(
                                    lesson = lesson,
                                    index = index,
                                    stars = lessonStars[lesson.id] ?: 0,
                                    locked = lesson.id in lockedLessonIds,
                                    onClick = { onLessonClick(lesson.id) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            start = if (index % 2 == 0) 4.dp else 28.dp,
                                            end = if (index % 2 == 0) 28.dp else 4.dp,
                                            bottom = 14.dp
                                        )
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 今日目标进度条（樱花粉 → 香芋紫渐变，与家长中心进度条同一视觉语言）。 */
@Composable
private fun DailyGoalBar(progress: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(PinyinStarShapes.Chip)
            .background(PinyinStarColors.BlushPink)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(12.dp)
                .clip(PinyinStarShapes.Chip)
                .background(
                    Brush.horizontalGradient(
                        listOf(PinyinStarColors.SakuraPink, PinyinStarColors.TaroPurple)
                    )
                )
        )
    }
}

@Composable
private fun EntryCard(
    title: String,
    subtitle: String,
    tint: Color,
    accent: Color,
    iconKind: EntryIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .heightIn(min = 104.dp)
            .shadow(6.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Card)
            .background(tint)
            .border(2.dp, accent.copy(alpha = 0.45f), PinyinStarShapes.Card)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(modifier = Modifier.size(48.dp)) {
            val c = PinyinStarColors
            drawCircle(c.White.copy(alpha = 0.85f), radius = size.minDimension * 0.46f, center = center)
            if (iconKind == EntryIcon.STAR) {
                drawFourPointStar(center, size.minDimension * 0.32f, accent)
                drawFourPointStar(
                    Offset(size.width * 0.78f, size.height * 0.24f),
                    size.minDimension * 0.10f,
                    c.SakuraDeep
                )
            } else {
                drawCircle(accent, radius = size.minDimension * 0.22f, center = center)
                for (i in 0 until 8) {
                    val angle = i * Math.PI / 4
                    drawLine(
                        color = accent,
                        start = Offset(
                            center.x + Math.cos(angle).toFloat() * size.minDimension * 0.22f,
                            center.y + Math.sin(angle).toFloat() * size.minDimension * 0.22f
                        ),
                        end = Offset(
                            center.x + Math.cos(angle).toFloat() * size.minDimension * 0.34f,
                            center.y + Math.sin(angle).toFloat() * size.minDimension * 0.34f
                        ),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(c.White, radius = size.minDimension * 0.09f, center = center)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = PinyinStarTypography.titleMedium, fontSize = 17.sp)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = PinyinStarTypography.labelMedium, fontSize = 12.sp)
        }
    }
}

private enum class EntryIcon { STAR, GEAR }

@Composable
private fun LessonMapCard(
    lesson: Lesson,
    index: Int,
    stars: Int,
    locked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cardBg = if (index % 4 == 3) PinyinStarColors.TaroSoft else PinyinStarColors.BlushPink
    val badgeBg = if (index % 4 == 3) PinyinStarColors.TaroPurple else PinyinStarColors.SakuraPink
    val earned = stars.coerceIn(0, 3)

    Row(
        modifier = modifier
            .heightIn(min = 118.dp)
            .alpha(if (locked) 0.62f else 1f)
            .shadow(6.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Card)
            .background(cardBg)
            .border(2.dp, PinyinStarColors.SakuraPink.copy(alpha = 0.65f), PinyinStarShapes.Card)
            .clickable(enabled = !locked, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${index + 1}",
                color = PinyinStarColors.CaramelBrown,
                fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold
            )
            BowDecoration(
                size = 26.dp,
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "第 ${index + 1} 关 · 第 ${lesson.unit} 单元",
                color = PinyinStarColors.TaroDeep,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = lesson.title,
                style = PinyinStarTypography.titleMedium,
                fontSize = 17.sp,
                maxLines = 2
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (s in 1..3) StarIcon(filled = s <= earned, size = 22.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (locked) "先完成前一关哦" else if (earned == 3) "满星通关！" else "去闯关 →",
                    color = if (locked) PinyinStarColors.MutedBrown else PinyinStarColors.SakuraDeep,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        if (locked) {
            Spacer(Modifier.width(6.dp))
            Canvas(modifier = Modifier.size(32.dp)) {
                val c = PinyinStarColors
                drawRoundRect(
                    color = c.MutedBrown,
                    topLeft = Offset(size.width * 0.18f, size.height * 0.44f),
                    size = Size(size.width * 0.64f, size.height * 0.46f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx())
                )
                drawArc(
                    color = c.MutedBrown,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.30f, size.height * 0.16f),
                    size = Size(size.width * 0.40f, size.height * 0.50f),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
    }
}

/** 背景樱花粉弯曲路径 + 云朵节点，串联 8 个关卡。 */
private fun DrawScope.drawCoursePath(width: Float, height: Float, wide: Boolean) {
    val c = PinyinStarColors
    val path = Path()
    if (wide) {
        val leftX = width * 0.28f
        val rightX = width * 0.72f
        path.moveTo(leftX, 0f)
        val steps = 8
        for (i in 0 until steps) {
            val y0 = height * i / steps
            val y1 = height * (i + 1) / steps
            val x0 = if (i % 2 == 0) leftX else rightX
            val x1 = if ((i + 1) % 2 == 0) leftX else rightX
            path.cubicTo(x0, y0 + (y1 - y0) * 0.5f, x1, y0 + (y1 - y0) * 0.5f, x1, y1)
        }
    } else {
        path.moveTo(width * 0.22f, 0f)
        val steps = 8
        for (i in 0 until steps) {
            val y0 = height * i / steps
            val y1 = height * (i + 1) / steps
            val x0 = if (i % 2 == 0) width * 0.18f else width * 0.82f
            val x1 = if ((i + 1) % 2 == 0) width * 0.18f else width * 0.82f
            path.cubicTo(x0, y0 + (y1 - y0) * 0.45f, x1, y0 + (y1 - y0) * 0.55f, x1, y1)
        }
    }
    drawPath(path, c.SakuraPink.copy(alpha = 0.45f), style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, c.White.copy(alpha = 0.55f), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
    for (i in 0 until 8) {
        val y = height * (i + 0.5f) / 8f
        val x = width * (0.5f + 0.28f * sin(i * 1.1f))
        drawFourPointStar(Offset(x, y), 6.dp.toPx(), c.PeachDeep.copy(alpha = 0.5f))
    }
}
