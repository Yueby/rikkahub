package me.rerere.rikkahub.data.ai.transformers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

const val QUOTED_TEXT_METADATA_KEY = "quoted_text"
private const val MAX_QUOTED_TEXT_LENGTH = 2_000

internal fun String.normalizedQuote(): String? =
    trim().take(MAX_QUOTED_TEXT_LENGTH).trimEnd { it.isWhitespace() || it.isHighSurrogate() }
        .takeIf { it.isNotEmpty() }

fun UIMessagePart.Text.quotedText(): String? =
    (metadata?.get(QUOTED_TEXT_METADATA_KEY) as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.normalizedQuote()

fun List<UIMessagePart>.withQuotedText(quotedText: String?): List<UIMessagePart> {
    val quote = quotedText?.normalizedQuote()
    val quoteIndex = indexOfFirst { it is UIMessagePart.Text && it.quotedText() != null }
        .takeIf { it >= 0 } ?: indexOfFirst { it is UIMessagePart.Text }
    if (quoteIndex < 0) {
        return if (quote == null || isEmpty()) {
            this
        } else {
            listOf(UIMessagePart.Text("", JsonObject(mapOf(QUOTED_TEXT_METADATA_KEY to JsonPrimitive(quote))))) + this
        }
    }
    return mapIndexed { index, part ->
        if (part !is UIMessagePart.Text) return@mapIndexed part
        val metadata = part.metadata.orEmpty()
        when {
            index == quoteIndex && quote != null ->
                part.copy(metadata = JsonObject(metadata + (QUOTED_TEXT_METADATA_KEY to JsonPrimitive(quote))))
            QUOTED_TEXT_METADATA_KEY in metadata ->
                part.copy(
                    metadata = (metadata - QUOTED_TEXT_METADATA_KEY).takeIf { it.isNotEmpty() }?.let(::JsonObject)
                )
            else -> part
        }
    }
}

object QuoteContextTransformer : InputMessageTransformer {
    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        applyQuoteContext(messages)
}

internal fun applyQuoteContext(messages: List<UIMessage>): List<UIMessage> = messages.map { message ->
    if (message.role != MessageRole.USER) return@map message
    message.copy(parts = message.parts.map partLoop@{ part ->
        if (part !is UIMessagePart.Text) return@partLoop part
        val quote = part.quotedText() ?: return@partLoop part
        val escaped = quote.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        part.copy(
            text = "<quoted_message>\n$escaped\n</quoted_message>\n\n${part.text}",
            metadata = (part.metadata.orEmpty() - QUOTED_TEXT_METADATA_KEY)
                .takeIf { it.isNotEmpty() }?.let(::JsonObject),
        )
    })
}
