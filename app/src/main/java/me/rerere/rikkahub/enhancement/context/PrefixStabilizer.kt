package me.rerere.rikkahub.enhancement.context

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

object PrefixStabilizer : InputMessageTransformer {
    private val dates = ConversationDates()

    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        dates.stabilize(
            messages,
            ctx.conversationId?.toString(),
            ctx.settings.enhancementSetting.enablePrefixStabilization
        )

    internal fun stabilizeText(text: String, conversationId: String?, enabled: Boolean): String =
        dates.stabilizeText(text, conversationId, enabled)

    fun clear(conversationId: String? = null) = dates.clear(conversationId)
}

internal class ConversationDates(
    private val today: () -> LocalDate = { LocalDate.now() },
    private val format: (LocalDate) -> String = {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()).format(it)
    },
) {
    private val dates = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }
    private val placeholder = Regex("""\{\{cur_date\}\}|\{cur_date\}""", RegexOption.IGNORE_CASE)

    fun stabilizeText(text: String, conversationId: String?, enabled: Boolean): String {
        if (!enabled || conversationId == null) return text
        val date = synchronized(dates) { dates.getOrPut(conversationId) { format(today()) } }
        return placeholder.replace(text) { date }
    }

    fun stabilize(messages: List<UIMessage>, conversationId: String?, enabled: Boolean): List<UIMessage> {
        if (!enabled || conversationId == null) return messages
        val date = synchronized(dates) { dates.getOrPut(conversationId) { format(today()) } }
        return messages.map { message ->
            message.copy(parts = message.parts.map { part ->
                if (part is UIMessagePart.Text) part.copy(text = placeholder.replace(part.text) { date }) else part
            })
        }
    }

    fun clear(conversationId: String?) {
        synchronized(dates) {
            if (conversationId == null) dates.clear() else dates.remove(conversationId)
        }
    }
}

fun appendDynamicContextToMessage(message: UIMessage, blockText: String): UIMessage {
    val parts = message.parts.toMutableList()
    val textIndex = parts.indexOfLast { part ->
        if (part !is UIMessagePart.Text) return@indexOfLast false
        val trimmed = part.text.trimStart()
        !trimmed.startsWith("<UploadFile name=\"") && !trimmed.startsWith("<image_file_ocr>")
    }
    if (textIndex >= 0) {
        val part = parts[textIndex] as UIMessagePart.Text
        parts[textIndex] = part.copy(text = part.text + "\n\n$blockText")
    } else {
        parts.add(UIMessagePart.Text(blockText))
    }
    return message.copy(parts = parts)
}

fun appendDynamicContextToLatestRealUser(messages: List<UIMessage>, blockText: String): List<UIMessage> {
    val index = messages.indexOfLast { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }
    if (index < 0) return messages + UIMessage.user(blockText).copy(isSynthetic = true)
    return messages.toMutableList().apply { this[index] = appendDynamicContextToMessage(this[index], blockText) }
}
