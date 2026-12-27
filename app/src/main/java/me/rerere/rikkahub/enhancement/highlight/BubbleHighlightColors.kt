package me.rerere.rikkahub.enhancement.highlight

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb

internal fun readableHighlightColor(foreground: Color, background: Color): Color {
    val visible = foreground.compositeOver(background)
    val base = background.luminance() + 0.05f
    fun readable(color: Color): Boolean {
        val value = color.luminance() + 0.05f
        return maxOf(value, base) / minOf(value, base) >= 4.5f
    }
    if (readable(visible)) return foreground

    // 中灰背景可能同时允许两种方向，选 sRGB 插值幅度更小的一侧。
    var best = visible
    var bestAmount = 1f
    for (target in listOf(Color.Black, Color.White)) {
        if (!readable(target)) continue
        var low = 0f
        var high = 1f
        var result = target
        repeat(12) {
            val amount = (low + high) / 2f
            // 用实际量化后的颜色判断，避免输出十六进制时跌破对比度阈值。
            val candidate = Color(
                red = visible.red + (target.red - visible.red) * amount,
                green = visible.green + (target.green - visible.green) * amount,
                blue = visible.blue + (target.blue - visible.blue) * amount,
            )
            if (readable(candidate)) {
                high = amount
                result = candidate
            } else {
                low = amount
            }
        }
        if (high <= bestAmount) {
            best = result
            bestAmount = high
        }
    }
    return best
}

internal fun TextHighlightConfig.forBubble(background: Color, dark: Boolean): TextHighlightConfig {
    if (!enabled) return this
    val displayRules = rules.map { rule ->
        if (!rule.enabled) return@map rule
        val color = Color(parseHexColorArgb(rule.activeColorHex(dark), 0xFF000000))
        val adjusted = readableHighlightColor(color, background)
        if (adjusted == color) return@map rule
        val hex = "#%06X".format(adjusted.toArgb() and 0xFFFFFF)
        if (dark) rule.copy(darkColorHex = hex) else rule.copy(lightColorHex = hex)
    }
    return copy(rules = displayRules)
}
