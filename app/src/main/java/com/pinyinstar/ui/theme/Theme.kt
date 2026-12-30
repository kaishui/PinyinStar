package com.pinyinstar.ui.theme

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/** PinyinStar 少女风低饱和护眼色板。 */
object PinyinStarColors {
    val SakuraPink = Color(0xFFFFB7C5)      // 主色 樱花粉
    val CreamWhite = Color(0xFFFFF9F5)      // 底色 奶油白
    val MintGreen = Color(0xFFA8E6CF)       // 正确 薄荷绿
    val TaroPurple = Color(0xFFC9B6E4)      // 关卡/奖励 香芋紫
    val CaramelBrown = Color(0xFF6B4F4F)    // 文字 焦糖棕（不使用纯黑）
    val PeachOrange = Color(0xFFFFD3B6)     // 提示 蜜桃橙
    val BlushPink = Color(0xFFFFE4EC)       // 卡片 浅粉

    // 同色系深浅辅助色，仅用于渐变、描边与投影，保持柔和低饱和
    val SakuraDeep = Color(0xFFF392A9)
    val SakuraSoft = Color(0xFFFFD6E0)
    val MintDeep = Color(0xFF74CDB0)
    val MintSoft = Color(0xFFDDF6EC)
    val TaroDeep = Color(0xFFA38AC9)
    val TaroSoft = Color(0xFFEAE0F7)
    val PeachDeep = Color(0xFFF6B78D)
    val MutedBrown = Color(0xFF9C8282)
    val SoftShadow = Color(0x26779A9B)
    val White = Color(0xFFFFFFFF)
    val DisabledGray = Color(0xFFDDD1D5)
    val DisabledText = Color(0xFFA99599)
}

/** 偏大字号、圆润字重的儿童友好排版。 */
val PinyinStarTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.ExtraBold,
        fontSize = 44.sp, lineHeight = 56.sp, color = PinyinStarColors.CaramelBrown
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 36.sp, lineHeight = 46.sp, color = PinyinStarColors.CaramelBrown
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 40.sp, color = PinyinStarColors.CaramelBrown
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 34.sp, color = PinyinStarColors.CaramelBrown
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 30.sp, color = PinyinStarColors.CaramelBrown
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 19.sp, lineHeight = 26.sp, color = PinyinStarColors.CaramelBrown
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 26.sp, color = PinyinStarColors.CaramelBrown
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 16.sp, lineHeight = 24.sp, color = PinyinStarColors.CaramelBrown
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 17.sp, lineHeight = 24.sp, color = PinyinStarColors.CaramelBrown
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp, color = PinyinStarColors.MutedBrown
    )
)

/** 24–32dp 大圆角统一形状。 */
object PinyinStarShapes {
    val Card = androidx.compose.foundation.shape.RoundedCornerShape(28.dp)
    val Button = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
    val Chip = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
    val Panel = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
    val Badge = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
}

val LocalKidColors = staticCompositionLocalOf { PinyinStarColors }

/** 全局主题入口：固定少女风配色，不跟随系统深色模式，保护儿童视力。 */
@Composable
fun PinyinStarTheme(
    darkTheme: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = lightColorScheme(
        primary = PinyinStarColors.SakuraPink,
        onPrimary = PinyinStarColors.CaramelBrown,
        primaryContainer = PinyinStarColors.BlushPink,
        onPrimaryContainer = PinyinStarColors.CaramelBrown,
        secondary = PinyinStarColors.TaroPurple,
        onSecondary = PinyinStarColors.CaramelBrown,
        secondaryContainer = PinyinStarColors.TaroSoft,
        onSecondaryContainer = PinyinStarColors.CaramelBrown,
        tertiary = PinyinStarColors.MintGreen,
        onTertiary = PinyinStarColors.CaramelBrown,
        tertiaryContainer = PinyinStarColors.MintSoft,
        onTertiaryContainer = PinyinStarColors.CaramelBrown,
        background = PinyinStarColors.CreamWhite,
        onBackground = PinyinStarColors.CaramelBrown,
        surface = PinyinStarColors.BlushPink,
        onSurface = PinyinStarColors.CaramelBrown,
        surfaceVariant = PinyinStarColors.PeachOrange,
        onSurfaceVariant = PinyinStarColors.CaramelBrown,
        error = PinyinStarColors.SakuraDeep,
        onError = PinyinStarColors.CaramelBrown,
        outline = PinyinStarColors.SakuraSoft
    )
    CompositionLocalProvider(LocalKidColors provides PinyinStarColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PinyinStarTypography,
            shapes = androidx.compose.material3.Shapes(
                small = PinyinStarShapes.Chip,
                medium = PinyinStarShapes.Card,
                large = PinyinStarShapes.Panel
            ),
            content = content
        )
    }
}

/**
 * 少女风渐变背景 + 星云装饰：奶油白到浅粉的柔和渐变，叠加云朵、小星星与光晕。
 * 作为所有页面的底层容器使用，无外部图片资源。
 */
@Composable
fun CandyNebulaBackground(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    content: @Composable () -> Unit
) {
    val drift = if (animate) {
        val transition = rememberInfiniteTransition()
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(9000), RepeatMode.Reverse)
        ).value
    } else 0.5f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        PinyinStarColors.CreamWhite,
                        PinyinStarColors.BlushPink,
                        PinyinStarColors.CreamWhite
                    )
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawNebulaDecorations(size.width, size.height, drift)
        }
        content()
    }
}

private fun DrawScope.drawNebulaDecorations(width: Float, height: Float, drift: Float) {
    val c = PinyinStarColors
    // 柔和星云光晕
    drawCircle(
        color = c.SakuraPink.copy(alpha = 0.16f),
        radius = width * 0.42f,
        center = Offset(width * 0.14f, height * 0.12f + drift * 26f)
    )
    drawCircle(
        color = c.TaroPurple.copy(alpha = 0.13f),
        radius = width * 0.36f,
        center = Offset(width * 0.92f, height * 0.28f - drift * 20f)
    )
    drawCircle(
        color = c.MintGreen.copy(alpha = 0.13f),
        radius = width * 0.38f,
        center = Offset(width * 0.18f, height * 0.88f - drift * 18f)
    )
    drawCircle(
        color = c.PeachOrange.copy(alpha = 0.15f),
        radius = width * 0.34f,
        center = Offset(width * 0.88f, height * 0.82f + drift * 22f)
    )

    // 云朵装饰
    drawCloud(width * 0.18f, height * 0.08f + drift * 12f, width * 0.075f, c.White.copy(alpha = 0.72f))
    drawCloud(width * 0.84f, height * 0.16f - drift * 10f, width * 0.06f, c.White.copy(alpha = 0.62f))
    drawCloud(width * 0.72f, height * 0.64f + drift * 8f, width * 0.05f, c.White.copy(alpha = 0.52f))
    drawCloud(width * 0.12f, height * 0.56f - drift * 12f, width * 0.055f, c.White.copy(alpha = 0.55f))

    // 星星与花瓣点缀
    val stars = listOf(
        Triple(0.08f, 0.24f, 9f), Triple(0.32f, 0.06f, 7f),
        Triple(0.62f, 0.12f, 11f), Triple(0.94f, 0.44f, 8f),
        Triple(0.28f, 0.78f, 8f), Triple(0.56f, 0.92f, 10f),
        Triple(0.88f, 0.94f, 7f), Triple(0.05f, 0.94f, 9f)
    )
    for ((idx, star) in stars.withIndex()) {
        val twinkle = 0.55f + 0.45f * sin(drift * 6.283f + idx * 1.1f)
        val color = when (idx % 3) {
            0 -> c.SakuraPink
            1 -> c.TaroPurple
            else -> c.PeachDeep
        }
        drawFourPointStar(
            center = Offset(width * star.first, height * star.second + drift * 6f),
            radius = star.third.dp.toPx() * (0.9f + 0.2f * twinkle),
            color = color.copy(alpha = 0.32f + 0.28f * twinkle)
        )
    }

    // 顶部与底部浅浅的糖霜弧线（模拟云带）
    for (i in 0..8) {
        val angle = i * 0.8f + drift * 0.8f
        val x = width * (0.06f + 0.11f * i)
        val y = height * 0.98f - cos(angle) * 10f
        drawCircle(
            color = c.SakuraSoft.copy(alpha = 0.34f),
            radius = 16f + (i % 3) * 5f,
            center = Offset(x, y)
        )
    }
}

private fun DrawScope.drawCloud(cx: Float, cy: Float, scale: Float, color: Color) {
    drawCircle(color, scale * 0.52f, Offset(cx - scale * 0.48f, cy + scale * 0.12f))
    drawCircle(color, scale * 0.68f, Offset(cx, cy - scale * 0.08f))
    drawCircle(color, scale * 0.48f, Offset(cx + scale * 0.52f, cy + scale * 0.14f))
    drawRoundRect(
        color = color,
        topLeft = Offset(cx - scale * 0.85f, cy + scale * 0.12f),
        size = Size(scale * 1.7f, scale * 0.46f),
        cornerRadius = CornerRadius(scale * 0.23f)
    )
}

/** 四角小星星 Path 绘制，供星云与奖励装饰复用。 */
fun DrawScope.drawFourPointStar(center: Offset, radius: Float, color: Color) {
    val inner = radius * 0.34f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticBezierTo(center.x + inner * 0.35f, center.y - inner * 0.35f, center.x + radius, center.y)
        quadraticBezierTo(center.x + inner * 0.35f, center.y + inner * 0.35f, center.x, center.y + radius)
        quadraticBezierTo(center.x - inner * 0.35f, center.y + inner * 0.35f, center.x - radius, center.y)
        quadraticBezierTo(center.x - inner * 0.35f, center.y - inner * 0.35f, center.x, center.y - radius)
        close()
    }
    drawPath(path, color)
}

/** 五角星轮廓，用于关卡星星与评分。 */
fun DrawScope.drawFivePointStar(center: Offset, radius: Float, color: Color, stroke: Color? = null) {
    val path = Path().apply {
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) radius else radius * 0.46f
            val angle = -Math.PI / 2 + i * Math.PI / 5
            val x = center.x + cos(angle).toFloat() * r
            val y = center.y + sin(angle).toFloat() * r
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    drawPath(path, color)
    if (stroke != null) drawPath(path, stroke, style = Stroke(width = 1.5.dp.toPx()))
}
