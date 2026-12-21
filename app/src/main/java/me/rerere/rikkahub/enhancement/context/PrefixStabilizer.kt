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

fun appendDynamicContextToLatestRealUser(messages: List<UIMessage>, blockText: String): List<UIMessage> {
    val index = messages.indexOfLast { it.role == MessageRole.USER && !it.isSynthetic }
    if (index < 0) return messages + UIMessage.user(blockText).copy(isSynthetic = true)
    val user = messages[index]
    val parts = user.parts.toMutableList()
    val textIndex = parts.indexOfLast { it is UIMessagePart.Text }
    if (textIndex >= 0) {
        val part = parts[textIndex] as UIMessagePart.Text
        parts[textIndex] = part.copy(text = part.text + "\n\n$blockText")
    } else {
        parts.add(UIMessagePart.Text(blockText))
    }
    return messages.toMutableList().apply { this[index] = user.copy(parts = parts) }
}
