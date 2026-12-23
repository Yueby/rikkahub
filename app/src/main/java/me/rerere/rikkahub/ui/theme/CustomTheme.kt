package me.rerere.rikkahub.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dynamiccolor.ColorSpec
import dynamiccolor.ColorSpecs
import dynamiccolor.DynamicScheme
import dynamiccolor.Variant
import hct.Hct
import kotlinx.serialization.Serializable
import me.rerere.material3.toColorScheme
import palettes.TonalPalette
import kotlin.uuid.Uuid

@Serializable
data class CustomTheme(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val primaryColorArgb: Long = 0xFF6750A4,
    val secondaryColorArgb: Long? = null,
    val tertiaryColorArgb: Long? = null,
    val userBubbleColorArgb: Long? = null,
    val assistantBubbleColorArgb: Long? = null,
) {
    fun chatBubbleColors(): ChatBubbleColors {
        val user = userBubbleColorArgb?.let { Color(it.toInt()) }
        val assistant = assistantBubbleColorArgb?.let { Color(it.toInt()) }
        return ChatBubbleColors(
            userContainer = user,
            userContent = user?.let(::readableBubbleContentColor),
            assistantContainer = assistant,
            assistantContent = assistant?.let(::readableBubbleContentColor),
        )
    }

    fun generateColorScheme(dark: Boolean): ColorScheme {
        val sourceHct = Hct.fromInt(primaryColorArgb.toInt())
        val specVersion = ColorSpec.SpecVersion.SPEC_2025
        val platform = DynamicScheme.DEFAULT_PLATFORM
        val contrastLevel = 0.0
        val colorSpec = ColorSpecs.get(specVersion)

        val primaryPalette = colorSpec.getPrimaryPalette(
            Variant.TONAL_SPOT,
            sourceHct,
            dark,
            platform,
            contrastLevel,
        )
        val secondaryPalette = if (secondaryColorArgb != null) {
            TonalPalette.fromInt(secondaryColorArgb.toInt())
        } else {
            colorSpec.getSecondaryPalette(
                Variant.TONAL_SPOT,
                sourceHct,
                dark,
                platform,
                contrastLevel,
            )
        }
        val tertiaryPalette = if (tertiaryColorArgb != null) {
            TonalPalette.fromInt(tertiaryColorArgb.toInt())
        } else {
            colorSpec.getTertiaryPalette(
                Variant.TONAL_SPOT,
                sourceHct,
                dark,
                platform,
                contrastLevel,
            )
        }

        val scheme = DynamicScheme(
            sourceHct,
            Variant.TONAL_SPOT,
            dark,
            contrastLevel,
            platform,
            specVersion,
            primaryPalette,
            secondaryPalette,
            tertiaryPalette,
            colorSpec.getNeutralPalette(
                Variant.TONAL_SPOT,
                sourceHct,
                dark,
                platform,
                contrastLevel,
            ),
            colorSpec.getNeutralVariantPalette(
                Variant.TONAL_SPOT,
                sourceHct,
                dark,
                platform,
                contrastLevel,
            ),
            colorSpec.getErrorPalette(
                Variant.TONAL_SPOT,
                sourceHct,
                dark,
                platform,
                contrastLevel,
            ),
        )
        return scheme.toColorScheme()
    }
}

data class ChatBubbleColors(
    val userContainer: Color? = null,
    val userContent: Color? = null,
    val assistantContainer: Color? = null,
    val assistantContent: Color? = null,
)

internal fun effectiveBubbleContainerColor(container: Color, opacity: Float): Color =
    container.copy(alpha = (container.alpha * opacity).coerceIn(0f, 1f))

internal fun readableBubbleContentColor(
    container: Color,
    background: Color? = null,
    opacity: Float = 1f,
): Color {
    val effective = if (background != null) {
        effectiveBubbleContainerColor(container, opacity).compositeOver(background)
    } else {
        container
    }
    val luminance = effective.luminance()
    val darkText = Color(0xFF1C1B1F)
    return when {
        (luminance + 0.05f) / (darkText.luminance() + 0.05f) >= 4.5f -> darkText
        1.05f / (luminance + 0.05f) >= 4.5f -> Color.White
        else -> Color.Black
    }
}
