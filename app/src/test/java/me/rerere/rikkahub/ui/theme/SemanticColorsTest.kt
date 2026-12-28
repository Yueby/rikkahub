package me.rerere.rikkahub.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import me.rerere.ui.theme.semanticColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

class SemanticColorsTest {
    @Test
    fun semanticAndDiffTextIsReadableAcrossThemes() {
        val customThemes = listOf(
            "teal" to CustomTheme(primaryColorArgb = 0xFF008672, secondaryColorArgb = 0xFF994477),
            "red" to CustomTheme(primaryColorArgb = 0xFFD93025),
            "blue" to CustomTheme(primaryColorArgb = 0xFF1A73E8),
            "orange" to CustomTheme(primaryColorArgb = 0xFFE67C00),
            "neutral" to CustomTheme(primaryColorArgb = 0xFF6E6E6E),
        )
        for (dark in listOf(false, true)) {
            for (theme in PresetThemes) {
                verifySemanticPalette("${theme.id} dark=$dark", theme.getColorScheme(dark))
            }
            for ((label, custom) in customThemes) {
                val scheme = custom.generateColorScheme(dark)
                verifySemanticPalette("custom-$label dark=$dark", scheme)
                if (dark) {
                    verifySemanticPalette(
                        "AMOLED-$label",
                        scheme.copy(surface = Color.Black, background = Color.Black),
                    )
                }
            }
        }
    }

    @Test
    fun changingOnlyPrimaryHarmonizesSuccessAndWarning() {
        val scheme = findPresetTheme("sakura").standardLight
        val before = scheme.semanticColors()
        val after = scheme.copy(primary = findPresetTheme("ocean").standardLight.primary).semanticColors()
        assertNotEquals(before.success.foreground, after.success.foreground)
        assertNotEquals(before.warning.foreground, after.warning.foreground)
        assertNotEquals(before.info.foreground, after.info.foreground)
        assertNotEquals(before.info, after.info)
        assertEquals(before.error, after.error)
        assertHueInRange("sakura info", before.info.foreground, 235f, 270f)
        assertHueInRange("ocean-primary info", after.info.foreground, 235f, 270f)
    }

    @Test
    fun errorReusesMaterialErrorWhenReadableAndLiftsLowContrastSchemes() {
        for (id in listOf("sakura", "ocean", "spring", "autumn", "claude")) {
            for (dark in listOf(false, true)) {
                val scheme = findPresetTheme(id).getColorScheme(dark)
                assertEquals(
                    "$id dark=$dark should reuse Material error",
                    scheme.error,
                    scheme.semanticColors().error.foreground,
                )
            }
        }

        val blackDark = findPresetTheme("black").standardDark
        val blackDarkError = blackDark.semanticColors().error
        assertNotEquals(blackDark.error, blackDarkError.foreground)
        assertReadable("black dark error", blackDarkError.foreground, blackDark.surfaceBright)
        assertReadable("black dark error container", blackDarkError.foreground, blackDarkError.container)
        val hue = oklabHue(blackDarkError.foreground)
        assertTrue("black dark error should stay red, got hue=$hue", hue <= 45f || hue >= 345f)
    }

    private fun verifySemanticPalette(name: String, scheme: ColorScheme) {
        val colors = scheme.semanticColors()
        val roles = mapOf(
            "success / diff +" to colors.success,
            "error / diff -" to colors.error,
            "warning" to colors.warning,
            "info" to colors.info,
        )
        val surfaces = listOf(
            scheme.surface,
            scheme.surfaceBright,
            scheme.surfaceContainerLowest,
            scheme.surfaceContainerLow,
            scheme.surfaceContainer,
            scheme.surfaceContainerHigh,
            scheme.surfaceContainerHighest,
        )
        for ((role, color) in roles) {
            for (background in surfaces + color.container) {
                assertReadable("$name $role", color.foreground, background)
            }
        }
        for (surface in surfaces) assertReadable("$name muted", colors.muted, surface)
        assertNotEquals(name, colors.success.container, colors.error.container)
        assertEquals(name, roles.size, roles.values.map { it.foreground }.distinct().size)
        assertEquals(name, roles.size, roles.values.map { it.container }.distinct().size)

        assertHueInRange("$name success", colors.success.foreground, 135f, 165f)
        assertHueInRange("$name warning", colors.warning.foreground, 48f, 82f)
        assertHueInRange("$name info", colors.info.foreground, 235f, 270f)
    }

    private fun assertReadable(name: String, foreground: Color, background: Color) {
        assertEquals(1f, foreground.alpha, 0f)
        assertEquals(1f, background.alpha, 0f)
        val fg = foreground.luminance()
        val bg = background.luminance()
        val ratio = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("$name $foreground on $background has contrast $ratio", ratio >= 4.5f)
    }

    private fun assertHueInRange(name: String, color: Color, minHue: Float, maxHue: Float) {
        val (_, a, b) = color.convert(ColorSpaces.Oklab)
        val chroma = hypot(a, b)
        assertTrue("$name should remain chromatic, got chroma=$chroma", chroma >= 0.05f)
        val hue = oklabHue(color)
        assertTrue("$name hue=$hue not in [$minHue, $maxHue]", hue in minHue..maxHue)
    }

    private fun oklabHue(color: Color): Float {
        val (_, a, b) = color.convert(ColorSpaces.Oklab)
        val deg = (atan2(b.toDouble(), a.toDouble()) * (180.0 / PI)).toFloat() % 360f
        return if (deg < 0f) deg + 360f else deg
    }
}
