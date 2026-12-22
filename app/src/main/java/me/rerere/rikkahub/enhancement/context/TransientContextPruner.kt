package me.rerere.rikkahub.enhancement.context

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.MISSING_OCR_MODEL
import me.rerere.rikkahub.data.ai.transformers.TransformerContext

object TransientContextPruner : InputMessageTransformer {
    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        prune(messages, ctx.settings.enhancementSetting.enableTransientContextPruning, ctx.model)

    internal fun prune(messages: List<UIMessage>, enabled: Boolean, model: Model): List<UIMessage> {
        val cutoff = cutoff(messages, enabled, model) ?: return messages
        return messages.mapIndexed { index, message ->
            if (index >= cutoff) message else fold(message)
        }
    }

    internal fun foldAttachments(messages: List<UIMessage>, enabled: Boolean, model: Model): List<UIMessage> {
        val cutoff = cutoff(messages, enabled, model) ?: return messages
        return messages.mapIndexed { index, message ->
            if (index >= cutoff) message else foldAttachmentParts(message)
        }
    }

    private fun cutoff(messages: List<UIMessage>, enabled: Boolean, model: Model): Int? {
        if (!enabled || ModelAbility.TOOL !in model.abilities) return null
        return messages.indices.reversed().asSequence()
            .filter {
                val message = messages[it]
                message.role == MessageRole.USER && !message.isSynthetic && !message.isContextCheckpoint
            }
            .drop(1).firstOrNull()
    }

    private fun foldAttachmentParts(message: UIMessage): UIMessage {
        val suffix = suffix(message)
        val parts = message.parts.map { part ->
            when (part) {
                is UIMessagePart.Document -> UIMessagePart.Text("[已折叠历史上传文档: ${part.fileName}$suffix")
                is UIMessagePart.Image -> UIMessagePart.Text("[已折叠历史媒体附件$suffix")
                else -> part
            }
        }
        return if (parts == message.parts) message else message.copy(parts = parts)
    }

    private fun suffix(message: UIMessage): String =
        " | messageId=${message.id} | 如需原文请调用 $READ_HISTORY_MESSAGE_TOOL_NAME；图片可用 mediaOffset 分页]"

    private fun fold(original: UIMessage): UIMessage {
        val message = foldAttachmentParts(original)
        val suffix = suffix(message)
        val media = UIMessagePart.Text("[已折叠历史媒体附件$suffix")
        val parts = message.parts.map { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    val text = part.text.trimStart()
                    when {
                        text.startsWith("<UploadFile name=\"") && part.text.length > 4_000 -> {
                            val name = text.substringAfter("<UploadFile name=\"").substringBefore('"')
                            UIMessagePart.Text("[已折叠历史上传文档: $name (${part.text.length} 字)$suffix")
                        }
                        text.startsWith("<image_file_ocr>") || text == MISSING_OCR_MODEL -> media
                        else -> part
                    }
                }
                is UIMessagePart.Tool -> foldTool(part, suffix)
                else -> part
            }
        }
        return if (parts == message.parts) message else message.copy(parts = parts)
    }

    private fun foldTool(part: UIMessagePart.Tool, suffix: String): UIMessagePart.Tool {
        val chars = part.output.filterIsInstance<UIMessagePart.Text>().sumOf { it.text.length.toLong() }
        if (chars <= 1_500 && part.output.none { it is UIMessagePart.Image }) return part
        val input = part.inputAsJson() as? JsonObject
        val hint = listOf("query", "keywords", "url").firstNotNullOfOrNull { key ->
            (input?.get(key) as? JsonPrimitive)?.contentOrNull?.take(120)?.takeIf { it.isNotBlank() }
        }?.let { "，$it" }.orEmpty()
        val text = "[已折叠历史工具结果(${part.toolName}, 原长 $chars 字$hint)$suffix"
        return part.copy(output = listOf(UIMessagePart.Text(text)) + part.output.filterNot {
            it is UIMessagePart.Text || it is UIMessagePart.Image
        })
    }
}
