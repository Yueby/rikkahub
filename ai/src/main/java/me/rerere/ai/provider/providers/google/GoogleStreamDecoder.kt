package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.stream.DecodeResult
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.provider.stream.StreamChunkDecoder
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.ServerToolMetadata
import me.rerere.ai.ui.ServerToolProtocol
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import me.rerere.common.http.jsonPrimitiveOrNull
import kotlin.time.Clock

internal class GoogleStreamDecoder(
    private val responseId: String,
    private val model: String,
) : StreamChunkDecoder {
    private val streamState = GoogleStreamState()
    private var finishReason: String? = null
    private var finished = false
    private var toolSequence = 0
    private var partSequence = 0

    override fun accept(event: SseEvent): DecodeResult {
        if (finished) return DecodeResult(completed = true)
        if (event.data == "[DONE]") return DecodeResult(finish(), completed = true)

        val jsonData = json.parseToJsonElement(event.data).jsonObject
        val blockedReason = jsonData["promptFeedback"]?.jsonObject
            ?.get("blockReason")?.jsonPrimitiveOrNull?.contentOrNull
        if (blockedReason != null) error("Prompt feedback: $blockedReason")

        val chunks = buildList {
            parseUsage(jsonData["usageMetadata"] as? JsonObject)?.let { add(StreamChunk.Usage(it)) }
            val candidate = jsonData["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@buildList
            candidate["finishReason"]?.jsonPrimitive?.contentOrNull?.let { finishReason = it }
            val content = candidate["content"]?.jsonObject ?: return@buildList
            val message = parseMessage(content, candidate["groundingMetadata"] as? JsonObject)
            addAll(streamState.append(message, responseId))
        }
        return DecodeResult(chunks)
    }

    override fun onClosed(): List<StreamChunk> = finish()

    private fun finish(): List<StreamChunk> {
        if (finished) return emptyList()
        finished = true
        return streamState.finish(finishReason, responseId, model)
    }

    private fun parseMessage(content: JsonObject, groundingMetadata: JsonObject?): UIMessage = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = content["parts"]?.jsonArray?.mapNotNull { part ->
            parsePart(part.jsonObject, partSequence++)
        }.orEmpty(),
        annotations = parseAnnotations(groundingMetadata),
    )

    private fun parsePart(part: JsonObject, index: Int): UIMessagePart? {
        val thoughtMetadata = part.toGoogleThoughtMetadata().withGooglePartPosition(responseId, index)
        return when {
            part.containsKey("text") -> {
                val text = part["text"]?.jsonPrimitive?.contentOrNull ?: ""
                if (part["thought"]?.jsonPrimitive?.booleanOrNull == true) {
                    UIMessagePart.Reasoning(text, Clock.System.now(), null, thoughtMetadata)
                } else {
                    UIMessagePart.Text(text, thoughtMetadata)
                }
            }

            part.containsKey("functionCall") -> {
                val functionCall = part["functionCall"]!!.jsonObject
                val toolCallId = functionCall["id"]?.jsonPrimitive?.contentOrNull
                    ?: "$responseId:tool-${++toolSequence}"
                UIMessagePart.Tool(
                    toolCallId = toolCallId,
                    toolName = functionCall["name"]?.jsonPrimitive?.contentOrNull ?: "",
                    input = functionCall["args"]?.let(json::encodeToString) ?: "",
                    output = emptyList(),
                    metadata = thoughtMetadata,
                )
            }

            part.containsKey("toolCall") -> {
                val toolCall = part["toolCall"]!!.jsonObject
                UIMessagePart.ServerTool(
                    toolCallId = toolCall["id"]?.jsonPrimitive?.contentOrNull
                        ?: "$responseId:server-tool-${++toolSequence}",
                    toolName = toolCall["toolType"]?.jsonPrimitive?.contentOrNull ?: "",
                    input = toolCall["args"],
                    status = ServerToolStatus.IN_PROGRESS,
                    metadata = ServerToolMetadata(
                        protocol = ServerToolProtocol.GOOGLE_GENERATE_CONTENT,
                        call = part,
                        callIndex = index,
                    ).toMetadata().withGooglePartPosition(responseId, index),
                )
            }

            part.containsKey("toolResponse") -> {
                val toolResponse = part["toolResponse"]!!.jsonObject
                UIMessagePart.ServerTool(
                    toolCallId = toolResponse["id"]?.jsonPrimitive?.contentOrNull
                        ?: "$responseId:server-tool-${++toolSequence}",
                    toolName = toolResponse["toolType"]?.jsonPrimitive?.contentOrNull ?: "",
                    output = toolResponse["response"],
                    status = ServerToolStatus.COMPLETED,
                    metadata = ServerToolMetadata(
                        protocol = ServerToolProtocol.GOOGLE_GENERATE_CONTENT,
                        result = part,
                        resultIndex = index,
                    ).toMetadata().withGooglePartPosition(responseId, index),
                )
            }

            part.containsKey("inlineData") -> {
                val inlineData = part["inlineData"]!!.jsonObject
                val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                require(mimeType.startsWith("image/")) { "Only image mime type is supported" }
                if (part["thought"]?.jsonPrimitive?.booleanOrNull == true) {
                    UIMessagePart.Reasoning("[Draft Image]\n", Clock.System.now(), null, thoughtMetadata)
                } else {
                    UIMessagePart.Image(
                        url = "data:$mimeType;base64,${inlineData["data"]?.jsonPrimitive?.contentOrNull ?: ""}",
                        metadata = thoughtMetadata,
                    )
                }
            }

            // Gemini 可能单独下发只含 thoughtSignature 的 part，按空文本处理，由 GoogleStreamState 挂到相邻 part 上
            part.containsKey("thoughtSignature") -> UIMessagePart.Text("", thoughtMetadata)

            // 未知 part 不中断整个流，直接跳过
            else -> null
        }
    }

    private fun parseAnnotations(metadata: JsonObject?): List<UIMessageAnnotation> =
        metadata?.get("groundingChunks")?.jsonArray.orEmpty().mapNotNull { chunk ->
            val web = chunk.jsonObject["web"]?.jsonObject ?: return@mapNotNull null
            val url = web["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = web["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            UIMessageAnnotation.UrlCitation(title, url)
        }

    private fun parseUsage(usage: JsonObject?): TokenUsage? {
        if (usage == null) return null
        val promptTokens = usage["promptTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val thoughtTokens = usage["thoughtsTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val cachedTokens = usage["cachedContentTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val candidateTokens = usage["candidatesTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val totalTokens = usage["totalTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        return TokenUsage(
            promptTokens = promptTokens,
            completionTokens = candidateTokens + thoughtTokens,
            totalTokens = totalTokens,
            cachedTokens = cachedTokens,
        )
    }

    private class GoogleStreamState {
        private var sequence = 0
        private var textId: String? = null
        private var textMetadata: JsonObject? = null
        private var reasoningId: String? = null
        private var reasoningMetadata: JsonObject? = null
        private var imageId: String? = null
        private var imageMetadata: JsonObject? = null
        private val openToolMetadata = linkedMapOf<String, JsonObject?>()

        fun append(message: UIMessage, responseId: String): List<StreamChunk> = buildList {
            val imageCount = message.parts.count { it is UIMessagePart.Image }
            var emittedImages = 0
            message.parts.forEach { part ->
                when (part) {
                    is UIMessagePart.Text -> when {
                        part.text.isNotEmpty() -> {
                            addAll(closeReasoning())
                            addAll(closeImage())
                            addAll(closeTools())
                            if (part.metadata.hasGoogleThoughtSignature || textMetadata.hasGoogleThoughtSignature) {
                                addAll(closeText())
                            }
                            val id = textId ?: nextId(responseId, "text").also {
                                textId = it
                                textMetadata = part.metadata
                                add(StreamChunk.TextStart(it, part.metadata))
                            }
                            add(StreamChunk.TextDelta(id, part.text))
                        }

                        part.metadata.hasGoogleThoughtSignature ->
                            addAll(appendStandaloneMetadata(checkNotNull(part.metadata), responseId))

                        else -> Unit
                    }
                    is UIMessagePart.Reasoning -> if (part.reasoning.isNotEmpty() ||
                        part.metadata.hasGoogleThoughtSignature) {
                        addAll(closeText())
                        addAll(closeImage())
                        addAll(closeTools())
                        if (part.metadata.hasGoogleThoughtSignature || reasoningMetadata.hasGoogleThoughtSignature) {
                            addAll(closeReasoning())
                        }
                        val id = reasoningId ?: nextId(responseId, "reasoning").also {
                            reasoningId = it
                            reasoningMetadata = part.metadata
                            add(StreamChunk.ReasoningStart(it, part.metadata))
                        }
                        add(StreamChunk.ReasoningDelta(id, part.reasoning))
                    }
                    is UIMessagePart.Tool -> {
                        addAll(closeText())
                        addAll(closeReasoning())
                        addAll(closeImage())
                        val id = part.toolCallId.ifBlank { nextId(responseId, "tool") }
                        if (id !in openToolMetadata) {
                            openToolMetadata[id] = part.metadata
                            add(StreamChunk.ToolCallStart(id, part.toolName, part.metadata))
                            if (part.input.isNotEmpty()) {
                                add(StreamChunk.ToolCallDelta(id, inputDelta = part.input))
                            }
                        } else {
                            val previous = openToolMetadata[id]
                            val incoming = part.metadata?.filterKeys {
                                it != GOOGLE_RESPONSE_ID && it != GOOGLE_PART_INDEX
                            }
                            val merged = if (!incoming.isNullOrEmpty()) {
                                val updated = JsonObject(previous.orEmpty() + incoming)
                                updated.takeIf { it != previous }?.also { openToolMetadata[id] = it }
                            } else {
                                null
                            }
                            if (part.input.isNotEmpty() || merged != null) {
                                add(StreamChunk.ToolCallDelta(id, inputDelta = part.input, metadata = merged))
                            }
                        }
                    }
                    is UIMessagePart.ServerTool -> {
                        addAll(closeText())
                        addAll(closeReasoning())
                        addAll(closeImage())
                        addAll(
                            closeTools()
                        )
                        if (part.status == ServerToolStatus.IN_PROGRESS) {
                            add(
                                StreamChunk.ServerToolStart(
                                    id = part.toolCallId,
                                    toolName = part.toolName,
                                    input = part.input,
                                    metadata = part.metadata,
                                )
                            )
                        } else {
                            add(
                                StreamChunk.ServerToolEnd(
                                    id = part.toolCallId,
                                    input = part.input,
                                    output = part.output,
                                    status = part.status,
                                    metadata = part.metadata,
                                )
                            )
                        }
                    }
                    is UIMessagePart.Image -> {
                        addAll(closeText())
                        addAll(closeReasoning())
                        addAll(closeTools())
                        if (imageCount > 1 && emittedImages > 0) addAll(closeImage())
                        val id = imageId ?: nextId(responseId, "image").also {
                            imageId = it
                            imageMetadata = part.metadata
                            add(StreamChunk.ImageStart(
                                id = it,
                                mimeType = part.url.substringAfter("data:").substringBefore(";base64,"),
                                metadata = part.metadata,
                            ))
                        }
                        val signedMetadata = part.metadata?.get("thoughtSignature")?.let { signature ->
                            JsonObject(imageMetadata.orEmpty() + ("thoughtSignature" to signature))
                        }
                        add(StreamChunk.ImageDelta(id, part.url.substringAfter(";base64,", part.url), signedMetadata))
                        emittedImages++
                    }
                    else -> Unit
                }
            }
            if (message.annotations.isNotEmpty()) add(StreamChunk.Annotations(message.annotations))
        }

        fun finish(reason: String?, responseId: String, model: String): List<StreamChunk> = buildList {
            addAll(closeText())
            addAll(closeReasoning())
            addAll(closeImage())
            addAll(closeTools())
            add(StreamChunk.Finish(reason, responseId, model))
        }

        /**
         * 处理不带文本的签名 part（`{"thoughtSignature": ...}` 或 `{"text": "", "thoughtSignature": ...}`）：
         * 优先挂到当前还没有签名的文本/思考块上；否则单独开一个空文本块保存签名，保证回放时能原样带回。
         */
        private fun appendStandaloneMetadata(metadata: JsonObject, responseId: String): List<StreamChunk> = buildList {
            val currentText = textId
            val currentReasoning = reasoningId
            when {
                currentText != null && !textMetadata.hasGoogleThoughtSignature -> {
                    textMetadata = JsonObject(metadata + textMetadata.orEmpty())
                    add(StreamChunk.TextDelta(currentText, "", textMetadata))
                }

                currentReasoning != null && !reasoningMetadata.hasGoogleThoughtSignature -> {
                    reasoningMetadata = JsonObject(metadata + reasoningMetadata.orEmpty())
                    add(StreamChunk.ReasoningDelta(currentReasoning, "", reasoningMetadata))
                }

                else -> {
                    addAll(closeText())
                    addAll(closeReasoning())
                    addAll(closeImage())
                    addAll(closeTools())
                    val id = nextId(responseId, "text")
                    textId = id
                    textMetadata = metadata
                    add(StreamChunk.TextStart(id, metadata))
                }
            }
        }

        private fun closeText() = textId?.let {
            textId = null
            textMetadata = null
            listOf(StreamChunk.TextEnd(it))
        }.orEmpty()
        private fun closeReasoning() = reasoningId?.let {
            reasoningId = null
            reasoningMetadata = null
            listOf(StreamChunk.ReasoningEnd(it))
        }.orEmpty()
        private fun closeImage() = imageId?.let {
            imageId = null
            imageMetadata = null
            listOf(StreamChunk.ImageEnd(it))
        }.orEmpty()
        private fun closeTools() = openToolMetadata.keys.toList().map { StreamChunk.ToolCallEnd(it) }.also {
            openToolMetadata.clear()
        }
        private fun nextId(responseId: String, kind: String): String =
            "$responseId:$kind-${++sequence}"
    }

    private fun JsonObject.toGoogleThoughtMetadata() =
        this["thoughtSignature"]?.jsonPrimitive?.contentOrNull?.let {
            GoogleThoughtMetadata(thoughtSignature = it).toMetadata()
        }
}
