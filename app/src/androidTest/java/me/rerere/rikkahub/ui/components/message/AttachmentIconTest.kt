package me.rerere.rikkahub.ui.components.message

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttachmentIconTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun docxWithLightTint() = assertDocLetters(Color.White, Color.Black)

    @Test
    fun docxWithDarkTint() = assertDocLetters(Color.Black, Color.White)

    @Test
    fun actualAttachmentSizeKeepsLetterContrast() {
        compose.setContent {
            Icon(
                painter = painterResource(R.drawable.docx),
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(20.dp).background(Color.White).testTag("docx"),
            )
        }
        val pixels = compose.onNodeWithTag("docx").captureToImage().toPixelMap()
        // Only sample inside the banner. At low density the glyph edges are antialiased.
        for ((left, right) in listOf(256 to 410, 425 to 600, 610 to 770)) {
            val peak = (pixels.width * left / 1024 until pixels.width * right / 1024).maxOf { x ->
                pixels[x, pixels.height * 630 / 1024].luminance()
            }
            assertTrue("Missing letter near x=$left", peak > 0.1f)
        }
    }

    private fun assertDocLetters(foreground: Color, background: Color) {
        compose.setContent {
            CompositionLocalProvider(
                LocalContentColor provides foreground,
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Icon(
                    painter = painterResource(R.drawable.docx),
                    contentDescription = null,
                    // Enlarge the 20.dp icon to sample inside strokes even at low densities.
                    modifier = Modifier.size(128.dp).background(background).testTag("docx"),
                )
            }
        }

        val pixels = compose.onNodeWithTag("docx").captureToImage().toPixelMap()
        // Across the middle of the letters in the drawable's 1024-unit viewport.
        fun sample(x: Int) = pixels[x * pixels.width / 1024, 630 * pixels.height / 1024]
        assertEquals("D stroke", background, sample(284))
        assertEquals("D counter", foreground, sample(330))
        assertEquals("O stroke", background, sample(454))
        assertEquals("O counter", foreground, sample(514))
        assertEquals("C stroke", background, sample(646))
        assertEquals("C opening", foreground, sample(710))
    }
}
