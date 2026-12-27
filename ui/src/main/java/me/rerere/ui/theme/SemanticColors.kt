package me.rerere.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class SemanticColor(val foreground: Color, val container: Color)

data class SemanticColors(
    val success: SemanticColor,
    val warning: SemanticColor,
    val error: SemanticColor,
    val info: SemanticColor,
    val muted: Color,
)

val MaterialTheme.semanticColors: SemanticColors
    @Composable get() {
        val scheme = colorScheme
        return remember(scheme) { scheme.semanticColors() }
    }

fun ColorScheme.semanticColors(): SemanticColors {
    val dark = surface.luminance() < onSurface.luminance()
    // 在 Oklab 中向主题主色偏移，限制偏移量以保留绿色和琥珀色的语义。
    val (_, a, b) = primary.convert(ColorSpaces.Oklab)
    val weight = 0.025f / maxOf(0.1f, hypot(a, b))
    fun harmonized(hue: Double): Color {
        val radians = Math.toRadians(hue)
        return Color(
            if (dark) 0.82f else 0.47f,
            0.12f * cos(radians).toFloat() + a * weight,
            0.12f * sin(radians).toFloat() + b * weight,
            colorSpace = ColorSpaces.Oklab,
        ).convert(ColorSpaces.Srgb)
    }

    // 同一前景色还用于无底色的计数和状态文字，按对比度最低的表面校正。
    val surfaces = listOf(surface, surfaceContainerHighest, surfaceBright).map { it.luminance() }
    val limitingSurface = if (dark) surfaces.max() else surfaces.min()
    fun readable(accent: Color, background: Color): Color {
        val luminance = background.luminance()
        val limit = if (dark) maxOf(limitingSurface, luminance) else minOf(limitingSurface, luminance)
        for (step in 0 until 10) {
            val candidate = if (step == 0) accent else lerp(accent, onSurface, step / 10f)
            val value = candidate.luminance()
            if ((maxOf(value, limit) + 0.05f) / (minOf(value, limit) + 0.05f) >= 4.5f) return candidate
        }
        return onSurface
    }

    fun role(accent: Color): SemanticColor {
        val container = lerp(surfaceContainerLow, accent, 0.16f)
        return SemanticColor(readable(accent, container), container)
    }

    return SemanticColors(
        success = role(harmonized(145.0)),
        warning = role(harmonized(75.0)),
        error = role(error),
        info = role(primary),
        muted = readable(onSurfaceVariant, surface),
    )
}
