package me.rerere.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class SemanticColorsTest {
    @Test
    fun lightDarkAndAmoledSchemesMeetContrastAcrossAllSurfaces() {
        val schemes = mapOf(
            "default-light" to lightColorScheme(),
            "default-dark" to darkColorScheme(),
            "amoled-dark" to darkColorScheme(surface = Color.Black, background = Color.Black),
            "neutral-light" to lightColorScheme(primary = Color(0xFF606060)),
            "neutral-dark" to darkColorScheme(primary = Color(0xFFEBEBEB)),
        )
        for ((name, scheme) in schemes) {
            verifyScheme(name, scheme)
        }
    }

    @Test
    fun semanticHuesStayRecognizableAcrossPrimaryHueSweep() {
        for (hue in 0 until 360 step 30) {
            val radians = hue * (PI / 180.0)
            val primary = Color(
                0.55f,
                (0.11f * cos(radians)).toFloat(),
                (0.11f * sin(radians)).toFloat(),
                colorSpace = ColorSpaces.Oklab,
            ).convert(ColorSpaces.Srgb)
            verifyScheme("light-hue-$hue", lightColorScheme(primary = primary))
            verifyScheme("dark-hue-$hue", darkColorScheme(primary = primary))
        }
    }

    @Test
    fun infoIsHarmonizedBlueRatherThanThemePrimary() {
        val pinkLight = lightColorScheme(primary = Color(0xFF8E4955))
        val greenLight = lightColorScheme(primary = Color(0xFF4C662B))
        val pinkSemantics = pinkLight.semanticColors()
        val greenSemantics = greenLight.semanticColors()

        assertNotEquals(pinkLight.primary, pinkSemantics.info.foreground)
        assertNotEquals(greenLight.primary, greenSemantics.info.foreground)
        assertNotEquals(pinkSemantics.info.foreground, greenSemantics.info.foreground)
        assertHueInRange("pink-theme info", pinkSemantics.info.foreground, 235f, 270f)
        assertHueInRange("green-theme info", greenSemantics.info.foreground, 235f, 270f)
    }

    @Test
    fun errorReusesMaterialErrorAndRecoversLowContrastError() {
        val light = lightColorScheme()
        val dark = darkColorScheme()
        assertEquals(light.error, light.semanticColors().error.foreground)
        assertEquals(dark.error, dark.semanticColors().error.foreground)

        val lowContrastDark = darkColorScheme(
            error = Color(0xFFEF4444),
            surfaceBright = Color(0xFF444444),
        )
        val recovered = lowContrastDark.semanticColors().error
        assertNotEquals(lowContrastDark.error, recovered.foreground)
        assertReadable("recovered error on surfaceBright", recovered.foreground, lowContrastDark.surfaceBright)
        assertReadable("recovered error on container", recovered.foreground, recovered.container)
        val hue = oklabHue(recovered.foreground)
        assertTrue("recovered error should stay red, got hue=$hue", hue <= 45f || hue >= 345f)
    }

    @Test
    fun neutralPrimaryKeepsCanonicalHuesAndPrimaryChangePreservesError() {
        val grayA = lightColorScheme(primary = Color(0xFF606060)).semanticColors()
        val grayB = lightColorScheme(primary = Color(0xFF909090)).semanticColors()
        assertEquals(grayA, grayB)

        val base = lightColorScheme(primary = Color(0xFF8E4955))
        val shifted = base.copy(primary = Color(0xFF116682))
        val before = base.semanticColors()
        val after = shifted.semanticColors()
        assertNotEquals(before.success.foreground, after.success.foreground)
        assertNotEquals(before.warning.foreground, after.warning.foreground)
        assertNotEquals(before.info.foreground, after.info.foreground)
        assertEquals(before.error, after.error)
    }

    @Test
    fun changingOnlyTheBrightestSurfaceKeepsStatusTextReadable() {
        val original = darkColorScheme()
        val brighter = original.copy(surfaceBright = Color(0xFF555555))
        assertNotEquals(original.semanticColors(), brighter.semanticColors())
        verifyScheme("brighter surface", brighter)
    }

    private fun verifyScheme(name: String, scheme: ColorScheme) {
        val colors = scheme.semanticColors()
        val roles = mapOf(
            "success" to colors.success,
            "warning" to colors.warning,
            "error" to colors.error,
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
        for (surface in surfaces) {
            assertReadable("$name muted", colors.muted, surface)
        }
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
