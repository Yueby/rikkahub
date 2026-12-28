package me.rerere.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Immutable
data class SemanticColor(
    val foreground: Color,
    val container: Color,
)

@Immutable
data class SemanticColors(
    val success: SemanticColor,
    val warning: SemanticColor,
    val error: SemanticColor,
    val info: SemanticColor,
    val muted: Color,
)

@Immutable
private class CachedSemanticColors(val scheme: ColorScheme) {
    val colors = scheme.semanticColors()
}

private val LocalCachedSemanticColors = compositionLocalOf<CachedSemanticColors?> { null }

/**
 * 在主题根节点计算并共享当前 [ColorScheme] 的动态语义色，避免子组件在重组时重复计算。
 * 若子树单独覆写了 [MaterialTheme.colorScheme]，[MaterialTheme.semanticColors] 会按实际色值自动回退重算。
 */
@Composable
fun ProvideSemanticColors(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val cached = remember(scheme) { CachedSemanticColors(scheme) }
    CompositionLocalProvider(LocalCachedSemanticColors provides cached, content = content)
}

val MaterialTheme.semanticColors: SemanticColors
    @Composable get() {
        val scheme = colorScheme
        val cached = LocalCachedSemanticColors.current
        if (cached != null && cached.scheme === scheme) return cached.colors
        return remember(scheme) { scheme.semanticColors() }
    }

private const val MIN_CONTRAST = 4.5f
private const val TARGET_CONTRAST = 4.55f
private const val MIN_CHROMATIC_OKLAB = 0.01f
private const val FULL_HARMONIZE_CHROMA = 0.09f
private const val HARMONIZE_FACTOR = 0.25f
private const val CONTAINER_SURFACE_MIX = 0.18f

fun ColorScheme.semanticColors(): SemanticColors {
    val dark = surface.luminance() < onSurface.luminance()

    // 同一前景色还用于无底色的计数、图标和状态文字，按对比度最低的表面校正。
    val surfaceLuminances = floatArrayOf(
        surface.luminance(),
        surfaceBright.luminance(),
        surfaceContainerLowest.luminance(),
        surfaceContainerLow.luminance(),
        surfaceContainer.luminance(),
        surfaceContainerHigh.luminance(),
        surfaceContainerHighest.luminance(),
    )
    var limitingSurface = surfaceLuminances[0]
    for (i in 1 until surfaceLuminances.size) {
        val lum = surfaceLuminances[i]
        limitingSurface = if (dark) maxOf(limitingSurface, lum) else minOf(limitingSurface, lum)
    }

    // 在 Oklch 中向主题主色做有限角度协调：保留色度与语义辨识度，中性黑白主题不偏移。
    val (_, primaryA, primaryB) = primary.convert(ColorSpaces.Oklab)
    val primaryChroma = hypot(primaryA, primaryB)
    val primaryHue = oklabHueDegrees(primaryA, primaryB)

    fun harmonizeHue(baseHue: Float, maxShift: Float): Float {
        if (primaryChroma < MIN_CHROMATIC_OKLAB) return baseHue
        val chromaScale = (primaryChroma / FULL_HARMONIZE_CHROMA).coerceIn(0f, 1f)
        val diff = shortestHueDeltaDegrees(baseHue, primaryHue)
        val shift = (diff * HARMONIZE_FACTOR).coerceIn(-maxShift, maxShift) * chromaScale
        return normalizeHueDegrees(baseHue + shift)
    }

    fun readable(accent: Color, background: Color): Color {
        val limit = if (dark) {
            maxOf(limitingSurface, background.luminance())
        } else {
            minOf(limitingSurface, background.luminance())
        }
        if (contrastRatio(accent.luminance(), limit) >= MIN_CONTRAST) return accent

        val (l, a, b) = accent.convert(ColorSpaces.Oklab)
        val chroma = hypot(a, b)
        if (chroma >= MIN_CHROMATIC_OKLAB) {
            val hue = oklabHueDegrees(a, b)
            var lo = if (dark) l else 0.08f
            var hi = if (dark) 0.99f else l
            var bestTarget: Color? = null
            var bestMin: Color? = null
            repeat(16) {
                val mid = (lo + hi) * 0.5f
                val candidate = oklchToSrgb(mid, chroma, hue)
                val ratio = contrastRatio(candidate.luminance(), limit)
                if (ratio >= MIN_CONTRAST) {
                    bestMin = candidate
                }
                if (ratio >= TARGET_CONTRAST) {
                    bestTarget = candidate
                    if (dark) hi = mid else lo = mid
                } else {
                    if (dark) lo = mid else hi = mid
                }
            }
            (bestTarget ?: bestMin)?.let { return it }
        }

        for (step in 1..15) {
            val candidate = lerp(accent, onSurface, step / 15f)
            if (contrastRatio(candidate.luminance(), limit) >= MIN_CONTRAST) return candidate
        }
        return onSurface
    }

    fun tonalContainer(hue: Float, containerChroma: Float): Color {
        val containerLightness = if (dark) 0.31f else 0.915f
        val raw = oklchToSrgb(containerLightness, containerChroma, hue)
        return lerp(raw, surfaceContainerLow, CONTAINER_SURFACE_MIX)
    }

    fun harmonizedRole(
        baseHue: Float,
        maxShift: Float,
        fgLightness: Float,
        fgChroma: Float,
        containerChroma: Float,
    ): SemanticColor {
        val hue = harmonizeHue(baseHue, maxShift)
        val container = tonalContainer(hue, containerChroma)
        val accent = oklchToSrgb(fgLightness, fgChroma, hue)
        return SemanticColor(readable(accent, container), container)
    }

    fun errorRole(): SemanticColor {
        val (_, errorA, errorB) = error.convert(ColorSpaces.Oklab)
        val chroma = hypot(errorA, errorB)
        val container = if (chroma >= MIN_CHROMATIC_OKLAB) {
            tonalContainer(
                hue = oklabHueDegrees(errorA, errorB),
                containerChroma = if (dark) 0.064f else 0.048f,
            )
        } else {
            lerp(surfaceContainerLow, error, 0.16f)
        }
        return SemanticColor(readable(error, container), container)
    }

    return SemanticColors(
        success = harmonizedRole(
            baseHue = 150f,
            maxShift = 8f,
            fgLightness = if (dark) 0.80f else 0.51f,
            fgChroma = if (dark) 0.145f else 0.140f,
            containerChroma = if (dark) 0.060f else 0.052f,
        ),
        warning = harmonizedRole(
            baseHue = if (dark) 68f else 60f,
            maxShift = 7f,
            fgLightness = if (dark) 0.82f else 0.52f,
            fgChroma = if (dark) 0.135f else 0.140f,
            containerChroma = if (dark) 0.060f else 0.055f,
        ),
        error = errorRole(),
        info = harmonizedRole(
            baseHue = 252f,
            maxShift = 10f,
            fgLightness = if (dark) 0.80f else 0.50f,
            fgChroma = if (dark) 0.115f else 0.145f,
            containerChroma = if (dark) 0.060f else 0.048f,
        ),
        muted = readable(onSurfaceVariant, surface),
    )
}

private fun contrastRatio(l1: Float, l2: Float): Float =
    (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)

private fun oklabHueDegrees(a: Float, b: Float): Float =
    normalizeHueDegrees((atan2(b.toDouble(), a.toDouble()) * (180.0 / PI)).toFloat())

private fun normalizeHueDegrees(degrees: Float): Float {
    val mod = degrees % 360f
    return if (mod < 0f) mod + 360f else mod
}

private fun shortestHueDeltaDegrees(from: Float, to: Float): Float {
    var delta = (to - from) % 360f
    if (delta > 180f) delta -= 360f
    if (delta < -180f) delta += 360f
    return delta
}

private fun isInSrgbGamut(l: Float, a: Float, b: Float): Boolean {
    val lPrime = l + 0.39633778f * a + 0.21580376f * b
    val mPrime = l - 0.10556135f * a - 0.06385417f * b
    val sPrime = l - 0.08948418f * a - 1.2914855f * b
    val lmsL = lPrime * lPrime * lPrime
    val lmsM = mPrime * mPrime * mPrime
    val lmsS = sPrime * sPrime * sPrime
    val r = +4.0767417f * lmsL - 3.3077116f * lmsM + 0.23096993f * lmsS
    val g = -1.268438f * lmsL + 2.6097574f * lmsM - 0.3413194f * lmsS
    val bl = -0.0041960863f * lmsL - 0.7034186f * lmsM + 1.7076147f * lmsS
    return r in 0f..1f && g in 0f..1f && bl in 0f..1f
}

private fun oklchToSrgb(lightness: Float, chroma: Float, hueDegrees: Float): Color {
    val l = lightness.coerceIn(0f, 1f)
    val radians = hueDegrees * (PI / 180.0)
    val cosH = cos(radians).toFloat()
    val sinH = sin(radians).toFloat()
    val resolvedChroma = if (isInSrgbGamut(l, chroma * cosH, chroma * sinH)) {
        chroma
    } else {
        var lo = 0f
        var hi = chroma
        repeat(14) {
            val mid = (lo + hi) * 0.5f
            if (isInSrgbGamut(l, mid * cosH, mid * sinH)) {
                lo = mid
            } else {
                hi = mid
            }
        }
        lo
    }
    val a = (resolvedChroma * cosH).coerceIn(-0.5f, 0.5f)
    val b = (resolvedChroma * sinH).coerceIn(-0.5f, 0.5f)
    return Color(l, a, b, alpha = 1f, colorSpace = ColorSpaces.Oklab).convert(ColorSpaces.Srgb)
}
