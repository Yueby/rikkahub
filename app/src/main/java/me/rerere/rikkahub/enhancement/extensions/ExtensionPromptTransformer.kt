package me.rerere.rikkahub.enhancement.extensions

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import me.rerere.rikkahub.enhancement.context.AnchorSlot
import me.rerere.rikkahub.enhancement.context.ConversationContextAnchors
import me.rerere.rikkahub.enhancement.context.appendDynamicContextToLatestRealUser

object ExtensionPromptTransformer : InputMessageTransformer {
    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> {
        val conversationId = ctx.conversationId?.toString()
        val stabilize = ctx.settings.enhancementSetting.enablePrefixStabilization
        val store = ctx.anchorStore ?: ConversationContextAnchors.defaultStore
        val ids = ctx.assistant.enabledExtensionIds
        if (ids.isEmpty()) {
            if (stabilize && conversationId != null) {
                store.clearSlot(conversationId, AnchorSlot.EXTENSION_PROMPT)
            }
            return messages
        }
        val repository = ExtensionRepository.forContext(ctx.context)
        val selected = repository.selected(ids, ExtensionCapability.PROMPT)
        val scopeKey = selected.map { it.manifest.id }.sorted().joinToString(",")
        val prompt = selected
            .mapNotNull {
                repository.runtime.runPrompt(
                    it,
                    ctx.assistant.name,
                    messages.size,
                    conversationId = conversationId,
                    assistantId = ctx.assistant.id.toString(),
                )?.takeIf(String::isNotBlank)
            }
            .joinToString("\n\n")
        if (stabilize && conversationId != null) {
            val wrapped = prompt.takeIf(String::isNotBlank)?.let { "<extension_context>\n$it\n</extension_context>" }
            val anchored = store.syncSnapshot(
                conversationId = conversationId,
                messages = messages,
                slot = AnchorSlot.EXTENSION_PROMPT,
                text = wrapped,
                active = prompt.isNotBlank(),
                maxSnapshots = 2,
                scopeKey = scopeKey,
            )
            if (anchored) return messages
        }
        return injectPrompt(messages, prompt, stabilize)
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
