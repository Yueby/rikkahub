package me.rerere.rikkahub.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import me.rerere.ui.theme.semanticColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticColorsTest {
    @Test
    fun semanticAndDiffTextIsReadableAcrossThemes() {
        val custom = CustomTheme(primaryColorArgb = 0xFF008672, secondaryColorArgb = 0xFF994477)
        for (dark in listOf(false, true)) {
            for (theme in PresetThemes) {
                verifyContrast("${theme.id} dark=$dark", theme.getColorScheme(dark))
            }
            val scheme = custom.generateColorScheme(dark)
            verifyContrast("custom dark=$dark", scheme)
            if (dark) verifyContrast("AMOLED", scheme.copy(surface = Color.Black))
        }
    }

    @Test
    fun changingOnlyPrimaryHarmonizesSuccessAndWarning() {
        val scheme = findPresetTheme("sakura").standardLight
        val before = scheme.semanticColors()
        val after = scheme.copy(primary = findPresetTheme("ocean").standardLight.primary).semanticColors()
        assertNotEquals(before.success.foreground, after.success.foreground)
        assertNotEquals(before.warning.foreground, after.warning.foreground)
        assertNotEquals(before.info, after.info)
        assertEquals(before.error, after.error)
    }

    private fun verifyContrast(name: String, scheme: ColorScheme) {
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
    }

    private fun assertReadable(name: String, foreground: Color, background: Color) {
        assertEquals(1f, foreground.alpha, 0f)
        assertEquals(1f, background.alpha, 0f)
        val fg = foreground.luminance()
        val bg = background.luminance()
        val ratio = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("$name $foreground on $background has contrast $ratio", ratio >= 4.5f)
    }
}
