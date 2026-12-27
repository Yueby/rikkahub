package me.rerere.rikkahub.enhancement.reliability

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.EnhancementSetting
import me.rerere.rikkahub.enhancement.context.sha256Hex
import kotlin.uuid.Uuid

private val responseMarker = Regex("^\\s*response:", RegexOption.IGNORE_CASE)
private val retrySuffixes = listOf(".", " .")

fun <T : ProviderSetting> wrapWithEnhancements(
    delegate: Provider<T>,
    conversationId: Uuid,
    setting: EnhancementSetting,
    processingStatus: MutableStateFlow<String?>? = null,
    allowReasoningPromotion: Boolean = true,
    diagnosticsEnabled: () -> Boolean = { setting.enablePromptCacheDiagnostics },
): Provider<T> {
    if (!setting.enableSystemPromptInChat && !setting.enablePromptCacheDiagnostics &&
        !setting.enableProxyReplyFix && !setting.enableAntiEmptyResponse
    ) {
        return delegate
    }
    return RelayCompatibilityProvider(
        delegate,
        conversationId,
        setting,
        processingStatus,
        allowReasoningPromotion,
        diagnosticsEnabled,
    )
}

private class RelayCompatibilityProvider<T : ProviderSetting>(
    private val delegate: Provider<T>,
    private val conversationId: Uuid,
    private val setting: EnhancementSetting,
    private val processingStatus: MutableStateFlow<String?>?,
    private val allowReasoningPromotion: Boolean,
    private val diagnosticsEnabled: () -> Boolean,
) : Provider<T> by delegate {
    private val diagnosticsGeneration = PromptDebugCache.generation()
    override suspend fun generateText(
        providerSetting: T,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        val base = prepareMessages(messages)
        var outbound = base
        var status: String? = null
        try {
            for (attempt in 0..retrySuffixes.size) {
                val requestParams = record(params, outbound)
                val result = delegate.generateText(providerSetting, outbound, requestParams)
                val message = result.message
                if (message.hasVisibleReply()) return result
                if (!result.finishReason.allowsReasoningPromotion()) return result
                if (setting.enableProxyReplyFix && allowReasoningPromotion) {
                    val reasoning = message.parts.filterIsInstance<UIMessagePart.Reasoning>()
                        .joinToString("\n") { it.reasoning }
                    if (reasoning.isNotBlank()) {
                        val parts = message.parts.filterNot { it is UIMessagePart.Text } + UIMessagePart.Text(reasoning)
                        return result.copy(message = message.copy(parts = parts))
                    }
                }
                outbound = retryMessages(base, attempt) ?: return result
                status = showRetry(attempt)
            }
            error("Retry loop exhausted")
        } finally {
            if (status != null) processingStatus?.compareAndSet(status, null)
        }
    }

    override suspend fun streamText(
        providerSetting: T,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> {
        val base = prepareMessages(messages)
        if (!setting.enableProxyReplyFix && !setting.enableAntiEmptyResponse) {
            return delegate.streamText(providerSetting, base, record(params, base))
        }
        return flow {
            var outbound = base
            var status: String? = null
            try {
                for (attempt in 0..retrySuffixes.size) {
                    val requestParams = record(params, outbound)
                    var finish: StreamChunk.Finish? = null
                    val text = StringBuilder()
                    val reasoning = StringBuilder()
                    val provisional = mutableListOf<StreamChunk>()
                    var live = false
                    var hasValidContent = false
                    delegate.streamText(providerSetting, outbound, requestParams).collect { chunk ->
                        if (chunk is StreamChunk.Finish) {
                            finish = chunk
                            return@collect
                        }
                        when (chunk) {
                            is StreamChunk.TextDelta -> if (!hasValidContent) {
                                text.append(chunk.text)
                                val prefix = text.toString().trimStart()
                                hasValidContent = !"response:".startsWith(prefix, ignoreCase = true) &&
                                    prefix.hasResponseText()
                            }
                            is StreamChunk.ReasoningDelta -> {
                                if (setting.enableProxyReplyFix && !hasValidContent) reasoning.append(chunk.text)
                            }
                            is StreamChunk.ToolCallEnd, is StreamChunk.ToolCallOutput,
                            is StreamChunk.ServerToolStart, is StreamChunk.ServerToolEnd,
                            is StreamChunk.ImageDelta, is StreamChunk.ImageSnapshot -> hasValidContent = true
                            else -> Unit
                        }
                        if (live) {
                            emit(chunk)
                            return@collect
                        }
                        provisional.add(chunk)
                        val toolProgress = chunk is StreamChunk.ToolCallStart || chunk is StreamChunk.ToolCallDelta
                        if (toolProgress || hasValidContent) {
                            live = true
                            val prefix = text.toString().trimStart()
                            val bareMarker = responseMarker.containsMatchIn(prefix) && !prefix.hasResponseText()
                            for (pending in provisional) {
                                if (!bareMarker || !pending.isTextChunk()) emit(pending)
                            }
                            provisional.clear()
                        }
                    }
                    val empty = !hasValidContent && !text.toString().hasResponseText()
                    val completed = finish?.finishReason.allowsReasoningPromotion()
                    val promote = empty && completed && setting.enableProxyReplyFix && allowReasoningPromotion &&
                        reasoning.isNotBlank()
                    val next = if (empty && completed && !promote) retryMessages(base, attempt) else null
                    if (promote) {
                        for (chunk in provisional) if (!chunk.isTextChunk()) emit(chunk)
                        val id = "proxy_promoted"
                        emit(StreamChunk.TextStart(id))
                        emit(StreamChunk.TextDelta(id, reasoning.toString().trim()))
                        emit(StreamChunk.TextEnd(id))
                    } else if (next == null) {
                        for (chunk in provisional) emit(chunk)
                    }
                    if (next == null) {
                        finish?.let { emit(it) }
                        break
                    }
                    if (live) emit(StreamChunk.ResetAttempt)
                    outbound = next
                    status = showRetry(attempt)
                }
            } finally {
                if (status != null) processingStatus?.compareAndSet(status, null)
            }
        }
    }

    private fun record(params: TextGenerationParams, messages: List<UIMessage>): TextGenerationParams {
        if (setting.enablePromptCacheDiagnostics && diagnosticsEnabled()) {
            val rawToolsSpec = buildString {
                params.tools.forEach { tool ->
                    append("fn:").append(tool.name).append('|')
                        .append(tool.description).append('|')
                        .append(tool.parameters()).append('\n')
                }
                params.model.tools
                    .map { it.toString() }
                    .sorted()
                    .forEach { builtIn ->
                        append("builtin:").append(builtIn).append('\n')
                    }
            }
            val report = PromptDebugCache.record(
                conversationId = conversationId.toString(),
                modelId = params.model.modelId,
                messages = messages,
                expectedGeneration = diagnosticsGeneration,
                enabled = diagnosticsEnabled,
                toolsFingerprint = if (rawToolsSpec.isEmpty()) "" else sha256Hex(rawToolsSpec),
            ) ?: return params
            return params.copy(onToolDeclarations = report)
        }
        return params
    }

    private fun prepareMessages(messages: List<UIMessage>): List<UIMessage> {
        if (!setting.enableSystemPromptInChat || messages.none { it.role == MessageRole.SYSTEM }) return messages
        return buildList {
            var previousConverted = false
            fun addMessage(message: UIMessage, converted: Boolean) {
                val previous = lastOrNull()
                if (previous?.role == message.role && (converted || previousConverted)) {
                    val original = if (converted) previous else message
                    set(lastIndex, original.copy(parts = previous.parts + message.parts))
                } else {
                    add(message)
                }
                previousConverted = converted
            }
            messages.forEach { message ->
                if (message.role == MessageRole.SYSTEM) {
                    val prompt = "<system_instructions>\n${message.toText()}\n</system_instructions>"
                    addMessage(message.copy(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(prompt))), true)
                    addMessage(UIMessage.assistant("Understood.").copy(isSynthetic = true), true)
                } else {
                    addMessage(message, false)
                }
            }
        }
    }

    private fun retryMessages(messages: List<UIMessage>, attempt: Int): List<UIMessage>? {
        if (!setting.enableAntiEmptyResponse) return null
        val suffix = retrySuffixes.getOrNull(attempt) ?: return null
        val index = messages.indexOfLast { it.role == MessageRole.USER }
        if (index < 0) return null
        val user = messages[index]
        val parts = user.parts.toMutableList()
        val textIndex = parts.indexOfLast { it is UIMessagePart.Text }
        val text = parts.getOrNull(textIndex) as? UIMessagePart.Text
        if (text != null) {
            parts[textIndex] = text.copy(text = text.text + suffix)
        } else {
            parts.add(UIMessagePart.Text(suffix))
        }
        return messages.toMutableList().apply { this[index] = user.copy(parts = parts) }
    }

    private fun showRetry(attempt: Int): String =
        "Retrying empty response (${attempt + 1}/${retrySuffixes.size})".also { processingStatus?.value = it }
}

private fun String.hasResponseText(): Boolean = replaceFirst(responseMarker, "").isNotBlank()

private fun String?.allowsReasoningPromotion(): Boolean =
    this == null || lowercase() in setOf("stop", "end_turn", "completed")

private fun StreamChunk.isTextChunk(): Boolean =
    this is StreamChunk.TextStart || this is StreamChunk.TextDelta || this is StreamChunk.TextEnd

private fun UIMessage.hasVisibleReply(): Boolean = parts.any {
    it is UIMessagePart.Tool || it is UIMessagePart.ServerTool || it is UIMessagePart.Image
} || toText().hasResponseText()
