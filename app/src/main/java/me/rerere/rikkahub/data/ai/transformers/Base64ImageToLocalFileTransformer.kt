package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import org.koin.java.KoinJavaComponent.getKoin
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object Base64ImageToLocalFileTransformer : OutputMessageTransformer {
    override suspend fun onGenerationFinish(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        val filesManager = getKoin().get<FilesManager>()
        return messages.map { message ->
            message.localizeBase64Images(filesManager::saveGeneratedImage)
        }
    }
}

internal suspend fun Conversation.localizeBase64Images(
    saveImage: suspend (ByteArray) -> String?,
): Conversation {
    val nodes = messageNodes.map { node ->
        val messages = node.messages.map { it.localizeBase64Images(saveImage) }
        if (messages == node.messages) node else node.copy(messages = messages)
    }
    return if (nodes == messageNodes) this else copy(messageNodes = nodes)
}

internal suspend fun UIMessage.localizeBase64Images(
    saveImage: suspend (ByteArray) -> String?,
): UIMessage {
    val localized = parts.localizeBase64Images(saveImage)
    return if (localized == parts) this else copy(parts = localized)
}

@OptIn(ExperimentalEncodingApi::class)
private suspend fun List<UIMessagePart>.localizeBase64Images(
    saveImage: suspend (ByteArray) -> String?,
): List<UIMessagePart> = mapNotNull { part ->
    when (part) {
        is UIMessagePart.Image -> {
            if (!part.url.startsWith("data:", ignoreCase = true)) return@mapNotNull part
            val header = part.url.substringBefore(',')
            if (!header.startsWith("data:image/", ignoreCase = true) ||
                !header.endsWith(";base64", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            val payload = part.url.substringAfter(',', missingDelimiterValue = "")
            if (payload.isEmpty()) return@mapNotNull null
            val bytes = try {
                Base64.decode(payload)
            } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            }
            saveImage(bytes)?.let { part.copy(url = it) }
        }

        is UIMessagePart.Tool -> {
            val output = part.output.localizeBase64Images(saveImage)
            if (output == part.output) {
                part
            } else {
                part.copy(
                    // Keep a completed tool call executed when its only output was an invalid image.
                    output = output.ifEmpty { listOf(UIMessagePart.Text("(no output)")) },
                )
            }
        }

        else -> part
    }
}
