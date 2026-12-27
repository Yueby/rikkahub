package me.rerere.rikkahub.enhancement.highlight

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import me.rerere.rikkahub.ui.theme.effectiveBubbleContainerColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleHighlightColorsTest {
    @Test
    fun lightBubbleKeepsReadableTextAndDarkensDialogueOnlyAsNeeded() {
        val background = Color(0xFFB9CBFF)
        val body = Color(0xFF30436E)
        assertEquals(body, readableHighlightColor(body, background))
        val adjusted = readableHighlightColor(Color(0xFF9A5D10), background)
        assertEquals(124f, adjusted.red * 255, 1f)
        assertEquals(75f, adjusted.green * 255, 1f)
        assertEquals(13f, adjusted.blue * 255, 1f)
        assertReadable(adjusted, background)
    }

    @Test
    fun darkBubbleKeepsReadableDialogue() {
        val color = Color(0xFFEFC06E)
        assertEquals(color, readableHighlightColor(color, Color(0xFF445274)))
    }

    @Test
    fun middleGraysChooseAnAchievableDirectionAfterRounding() {
        for (gray in 110..130) {
            val background = Color(gray, gray, gray)
            assertReadable(readableHighlightColor(background, background), background)
        }
        val middle = Color(0xFF757575)
        assertTrue(readableHighlightColor(Color(0xFF101010), middle).red < 0.04f)
        assertTrue(readableHighlightColor(Color(0xFFEFEFEF), middle).red > 0.95f)
    }

    @Test
    fun translucentCustomBubbleUsesThePageBehindIt() {
        val bubble = effectiveBubbleContainerColor(Color(0x80FFFFFF), 0.4f)
        val foreground = Color(0xFF404040)
        assertEquals(foreground, readableHighlightColor(foreground, bubble.compositeOver(Color.White)))
        val darkBackground = bubble.compositeOver(Color.Black)
        val adjusted = readableHighlightColor(foreground, darkBackground)
        assertTrue(adjusted.red > foreground.red)
        assertReadable(adjusted, darkBackground)
    }

    @Test
    fun displayRulesChangeOnlyTheActiveColorAndPreserveSavedConfiguration() {
        val rule = TextHighlightRule(
            id = "custom",
            name = "Custom",
            pairs = listOf(SymbolPair("【", "】")),
            lightColorHex = "bad input",
            darkColorHex = " 445274 ",
            bold = true,
        )
        val disabled = rule.copy(id = "disabled", enabled = false)
        val saved = TextHighlightConfig(enabled = true, rules = listOf(rule, disabled), assistantIds = setOf("a"))
        val background = Color(0xFF445274)
        val display = saved.forBubble(background, dark = true)
        val hex = display.rules.first().darkColorHex
        assertReadable(Color(parseHexColorArgb(hex, 0xFF445274)), background)
        assertEquals(saved.copy(rules = listOf(rule.copy(darkColorHex = hex), disabled)), display)
        assertEquals(" 445274 ", saved.rules.first().darkColorHex)
        assertSame(disabled, display.rules.last())
        assertEquals(
            """<span style="color:$hex;font-weight:bold">【text】</span>""",
            MarkdownTextHighlighter.highlight("【text】", display, dark = true),
        )
        val lightBackground = Color(0xFFB9CBFF)
        val light = saved.forBubble(lightBackground, dark = false)
        val lightHex = light.rules.first().lightColorHex
        assertEquals(readableHighlightColor(Color(0xFF9A5D10), lightBackground), Color(parseHexColorArgb(lightHex, 0L)))
        assertEquals("bad input", saved.rules.first().lightColorHex)
    }

    private fun assertReadable(color: Color, background: Color) {
        val fg = color.compositeOver(background).luminance()
        val bg = background.luminance()
        val contrast = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("Contrast $contrast for $color on $background", contrast >= 4.5f)
    }
}
