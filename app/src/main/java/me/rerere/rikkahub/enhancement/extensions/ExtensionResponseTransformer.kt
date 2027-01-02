package me.rerere.rikkahub.enhancement.extensions

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext

object ExtensionResponseTransformer : OutputMessageTransformer {
    override suspend fun onGenerationFinish(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        finish(
            ctx.assistant.enabledExtensionIds,
            ctx.assistant.name,
            messages,
            ctx.conversationMessageCount ?: messages.size,
            conversationId = ctx.conversationId?.toString(),
            assistantId = ctx.assistant.id.toString(),
            budget = ctx.backgroundHttpBudget ?: BackgroundHttpBudget(),
        ) {
            ExtensionRepository.forContext(ctx.context)
        }

    internal suspend fun finish(
        ids: Set<String>,
        assistantName: String,
        messages: List<UIMessage>,
        messageCount: Int = messages.size,
        conversationId: String? = null,
        assistantId: String? = null,
        budget: BackgroundHttpBudget = BackgroundHttpBudget(),
        runtime: (ExtensionRepository) -> ExtensionJsRuntime = { it.runtime },
        repository: () -> ExtensionRepository,
    ): List<UIMessage> {
        if (ids.isEmpty()) return messages
        val text = messages.lastOrNull { it.role == MessageRole.ASSISTANT }?.toText()
        if (text.isNullOrBlank()) return messages
        val repo = repository()
        for (extension in repo.selected(ids, ExtensionCapability.AFTER_RESPONSE)) {
            runtime(
                repo
            ).runAfterResponse(extension, text, assistantName, messageCount, conversationId, assistantId, budget)
        }
        return messages
    }
}
