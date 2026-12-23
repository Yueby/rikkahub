package me.rerere.rikkahub.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomThemeTest {
    @Test
    fun `old themes keep the default bubble colors`() {
        val theme = Json.decodeFromString<CustomTheme>("""{"id":"old","name":"Old"}""")
        assertEquals(ChatBubbleColors(), theme.chatBubbleColors())
    }

    @Test
    fun `dark and light bubble colors get contrasting text`() {
        val theme = CustomTheme(userBubbleColorArgb = 0xFF101010, assistantBubbleColorArgb = 0xFFFFF0DD)
        assertEquals(
            ChatBubbleColors(
                userContainer = Color(0xFF101010),
                userContent = Color.White,
                assistantContainer = Color(0xFFFFF0DD),
                assistantContent = Color(0xFF1C1B1F),
            ),
            theme.chatBubbleColors(),
        )
        assertEquals(theme, Json.decodeFromString<CustomTheme>(Json.encodeToString(theme)))
    }

    @Test
    fun `mid tones use black when neither preferred option reaches minimum contrast`() {
        assertEquals(Color.Black, readableBubbleContentColor(Color(0xFF808080)))
    }

    @Test
    fun `low opacity dark bubble over light background picks dark text for contrast`() {
        assertEquals(
            Color(0xFF1C1B1F),
            readableBubbleContentColor(
                container = Color(0xFF101010),
                background = Color.White,
                opacity = 0.10f,
            ),
        )
        assertEquals(
            Color.White,
            readableBubbleContentColor(
                container = Color(0xFFFFF0DD),
                background = Color(0xFF101010),
                opacity = 0.10f,
            ),
        )
    }

    @Test
    fun `imported translucent bubble combines its alpha with the display opacity`() {
        val theme = Json.decodeFromString<CustomTheme>("""{"userBubbleColorArgb":2164260863}""")
        val container = checkNotNull(theme.chatBubbleColors().userContainer)
        val drawn = effectiveBubbleContainerColor(container, 0.2f)

        assertEquals(Color(0x1AFFFFFF), drawn)
        val textColor = readableBubbleContentColor(container, Color.Black, 0.2f)
        assertEquals(Color.White, textColor)
        assertEquals(readableBubbleContentColor(drawn.compositeOver(Color.Black)), textColor)
    }
}
