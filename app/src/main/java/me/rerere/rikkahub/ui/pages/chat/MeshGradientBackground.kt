package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gemini 风格动态渐变背景。
 *
 * 原理:
 *  1. 底层由主题主色容器渐变到页面表面色。
 *  2. 上面叠几个 radialGradient 光斑(中心有色 → 边缘透明),天生就是柔的。
 *  3. 每个光斑用一个独立周期的无限动画,沿正弦/余弦轨迹缓慢漂移。
 *
 * 不依赖 Modifier.blur,全 API 级别可用,性能也更好。
 */
@Composable
fun MeshGradientBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val transition = rememberInfiniteTransition(label = "aurora")

    // 每个光斑一个相位(0..2π),不同时长 → 错落漂移,避免整齐划一
    // 增加 loops 参数，按需放大目标值和总动画时长
    @Composable
    fun phase(durationMillis: Int, loops: Int, label: String) = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI * loops).toFloat(),
        animationSpec = infiniteRepeatable(tween(durationMillis * loops, easing = LinearEasing)),
        label = label,
    )
    // 针对各自身上的乘数，传入消除小数所需的最小公倍数圈数
    val p1 by phase(5_500, loops = 20, "p1") // 1.15 对应 20 圈 (总长 110秒)
    val p2 by phase(7_000, loops = 1,  "p2") // 1.0  对应 1 圈
    val p3 by phase(8_500, loops = 10, "p3") // 0.9  对应 10 圈 (总长 85秒)
    val p4 by phase(6_200, loops = 10, "p4") // 1.1  对应 10 圈 (总长 62秒)

    val dark = LocalDarkMode.current
    val scheme = MaterialTheme.colorScheme
    val baseGradient = remember(scheme, dark) {
        Brush.verticalGradient(
            0f to lerp(scheme.surface, scheme.primaryContainer, if (dark) 0.56f else 0.88f),
            0.45f to lerp(scheme.surface, scheme.primaryContainer, 0.18f),
            0.65f to scheme.surface,
        )
    }
    // 横屏时光斑半径可能超过屏高，确保底部仍为主题表面色（含 AMOLED）。
    val fade = remember(scheme) {
        Brush.verticalGradient(0.45f to scheme.surface.copy(alpha = 0f), 0.76f to scheme.surface)
    }
    val tint = if (dark) 0.18f else 0.25f
    val primary = lerp(scheme.primaryContainer, scheme.primary, tint)
    val secondary = lerp(scheme.secondaryContainer, scheme.secondary, tint)
    val tertiary = lerp(scheme.tertiaryContainer, scheme.tertiary, tint)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(baseGradient),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // 光斑半径取屏幕较长边的比例,够大才柔
            val r = maxOf(w, h)

            // 光斑全部聚在顶部,向下渐隐,保留下半屏留白
            // 顶部主色横向缓慢漂移
            drawBlob(
                center = Offset(
                    w * 0.48f + sin(p1) * w * 0.38f,
                    h * 0.08f + cos(p1 * 1.15f) * h * 0.18f,
                ),
                radius = r * 0.36f,
                color = primary,
                centerAlpha = if (dark) 0.56f else 0.72f,
            )
            // 左上辅助色
            drawBlob(
                center = Offset(
                    w * 0.18f + sin(p2 + PI.toFloat() * 0.55f) * w * 0.30f,
                    h * 0.24f + cos(p2) * h * 0.20f,
                ),
                radius = r * 0.28f,
                color = secondary,
                centerAlpha = if (dark) 0.44f else 0.56f,
            )
            // 右上主色容器
            drawBlob(
                center = Offset(
                    w * 0.82f + sin(p3 + PI.toFloat() * 0.9f) * w * -0.34f,
                    h * 0.12f + cos(p3 * 0.9f) * h * 0.18f,
                ),
                radius = r * 0.30f,
                color = scheme.primaryContainer,
                centerAlpha = if (dark) 0.48f else 0.62f,
            )
            // 第三色点缀
            drawBlob(
                center = Offset(
                    w * 0.58f + sin(p4 + PI.toFloat() * 1.25f) * w * 0.28f,
                    h * 0.34f + cos(p4 * 1.1f) * h * 0.16f,
                ),
                radius = r * 0.26f,
                color = tertiary,
                centerAlpha = if (dark) 0.32f else 0.42f,
            )
            if (w > h) drawRect(fade)
        }

        content()
    }
}

/** 画一个柔光斑:中心有色,向外渐隐到透明。 */
private fun DrawScope.drawBlob(
    center: Offset,
    radius: Float,
    color: Color,
    centerAlpha: Float = 0.75f,
) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = centerAlpha), color.copy(alpha = 0f)),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}
