package me.rerere.rikkahub.enhancement.cards

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.datastore.DisplaySetting

@Serializable
enum class AssistantHtmlCardMode {
    FOLLOW_GLOBAL,
    RENDER_ALL,
    RAW_HTML_ONLY,
    DISABLED,
}

data class CardRenderConfig(
    val enabled: Boolean,
    val autoRenderFencedHtml: Boolean,
    val allowExternalResources: Boolean,
    val maxActiveCards: Int,
    val enableInteraction: Boolean = false,
    val enableCommunityCompat: Boolean = false,
)

fun DisplaySetting.resolveHtmlCards(mode: AssistantHtmlCardMode): CardRenderConfig = CardRenderConfig(
    enabled = enableHtmlCards && mode != AssistantHtmlCardMode.DISABLED,
    autoRenderFencedHtml = when (mode) {
        AssistantHtmlCardMode.FOLLOW_GLOBAL -> autoRenderFencedHtml
        AssistantHtmlCardMode.RENDER_ALL -> true
        AssistantHtmlCardMode.RAW_HTML_ONLY, AssistantHtmlCardMode.DISABLED -> false
    },
    allowExternalResources = allowHtmlCardExternalResources,
    maxActiveCards = maxActiveHtmlCards.coerceIn(1, 4),
    enableInteraction = enableHtmlCardInteraction,
    enableCommunityCompat = enableHtmlCardCommunityCompat,
)
