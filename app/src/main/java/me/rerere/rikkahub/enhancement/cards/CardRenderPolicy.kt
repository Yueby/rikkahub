package me.rerere.rikkahub.enhancement.cards

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.datastore.DisplaySetting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

// Fragments never reach the network. Keep the entire path and query, including their order.
internal fun publicCardImageUrl(url: String): String? {
    if (!CardDocumentBuilder.isAllowedExternalResourceUrl(url)) return null
    return url.toHttpUrlOrNull()?.toString()?.substringBefore('#')
}

internal fun isAllowedCardImage(url: String, allowedImageUrls: Set<String>): Boolean {
    if (allowedImageUrls.isEmpty()) return false
    return (publicCardImageUrl(url) ?: return false) in allowedImageUrls
}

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
    val allowedImageUrls: Set<String> = emptySet(),
    val allowFakeIp: Boolean = false,
) {
    val hasNetworkAccess: Boolean get() = allowExternalResources || allowedImageUrls.isNotEmpty()

    // Only give a card access to the image URLs it actually embeds. Ordinary links
    // and other cards in this message must not disable its private bridge.
    internal fun forCard(html: String): CardRenderConfig {
        if (allowedImageUrls.isEmpty() && !(allowExternalResources && allowFakeIp)) return this
        val images = if (html.contains("<img", ignoreCase = true)) {
            Jsoup.parseBodyFragment(html).select("img").flatMapTo(mutableSetOf()) { image ->
                val candidates = image.attr("srcset").splitToSequence(',')
                    .map { it.trim().takeWhile { c -> !c.isWhitespace() } }
                (sequenceOf(image.attr("src")) + candidates).mapNotNull(::publicCardImageUrl)
            }
        } else {
            emptySet()
        }
        val permitted = if (allowExternalResources) images else images.intersect(allowedImageUrls)
        return copy(allowedImageUrls = permitted, allowFakeIp = allowFakeIp && permitted.isNotEmpty())
    }
}

fun DisplaySetting.resolveHtmlCards(mode: AssistantHtmlCardMode): CardRenderConfig = CardRenderConfig(
    enabled = enableHtmlCards && mode != AssistantHtmlCardMode.DISABLED,
    autoRenderFencedHtml = when (mode) {
        AssistantHtmlCardMode.FOLLOW_GLOBAL -> autoRenderFencedHtml
        AssistantHtmlCardMode.RENDER_ALL -> true
        AssistantHtmlCardMode.RAW_HTML_ONLY, AssistantHtmlCardMode.DISABLED -> false
    },
    allowExternalResources = allowHtmlCardExternalResources,
    allowFakeIp = enableHtmlCards && allowHtmlCardExternalResources && allowHtmlCardFakeIp,
    maxActiveCards = maxActiveHtmlCards.coerceIn(1, 4),
    enableInteraction = enableHtmlCardInteraction,
    enableCommunityCompat = enableHtmlCardCommunityCompat,
)
