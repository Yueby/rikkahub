package me.rerere.rikkahub.enhancement.extensions

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import me.rerere.rikkahub.enhancement.context.appendDynamicContextToLatestRealUser

object ExtensionPromptTransformer : InputMessageTransformer {
    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> {
        val ids = ctx.assistant.enabledExtensionIds
        if (ids.isEmpty()) return messages
        val repository = ExtensionRepository.forContext(ctx.context)
        val prompt = repository.selected(ids, ExtensionCapability.PROMPT)
            .mapNotNull {
                repository.runtime.runPrompt(
                    it,
                    ctx.assistant.name,
                    messages.size
                )?.takeIf(String::isNotBlank)
            }
            .joinToString("\n\n")
        return injectPrompt(messages, prompt, ctx.settings.enhancementSetting.enablePrefixStabilization)
    }

    internal fun injectPrompt(messages: List<UIMessage>, prompt: String, stabilize: Boolean): List<UIMessage> {
        if (prompt.isEmpty()) return messages
        if (stabilize) {
            return appendDynamicContextToLatestRealUser(messages, "<extension_context>\n$prompt\n</extension_context>")
        }
        val systemIndex = messages.indexOfFirst { it.role == MessageRole.SYSTEM }
        if (systemIndex < 0) return listOf(UIMessage.system(prompt).copy(isSynthetic = true)) + messages
        return messages.toMutableList().apply {
            val system = this[systemIndex]
            val parts = system.parts.toMutableList()
            val textIndex = parts.indexOfLast { it is UIMessagePart.Text }
            if (textIndex >= 0) {
                val part = parts[textIndex] as UIMessagePart.Text
                parts[textIndex] = part.copy(text = part.text + "\n\n$prompt")
            } else {
                parts.add(UIMessagePart.Text(prompt))
            }
            this[systemIndex] = system.copy(parts = parts)
        }
    }
}
