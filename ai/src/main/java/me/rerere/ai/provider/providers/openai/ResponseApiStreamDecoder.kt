package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.stream.DecodeResult
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.provider.stream.StreamChunkDecoder
import me.rerere.ai.ui.OpenAIReasoningMetadata
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import me.rerere.ai.util.parseErrorDetail
import me.rerere.common.http.jsonObjectOrNull

internal class ResponseApiStreamDecoder : StreamChunkDecoder {
    private val state = ResponseStreamState()

    override fun accept(event: SseEvent): DecodeResult {
        if (state.finished) return DecodeResult(completed = true)
        if (event.data == "[DONE]") return DecodeResult(state.finish(done = true), completed = true)

        val payload = json.parseToJsonElement(event.data).jsonObject
        val eventType = payload["type"]?.jsonPrimitive?.contentOrNull
        val chunks = parseEvent(payload)
        val completed = eventType == "response.completed" || eventType == "response.incomplete" ||
            event.event == "response.completed" || event.event == "response.incomplete"
        return DecodeResult(chunks, completed)
    }

    override fun onClosed(): List<StreamChunk> = state.finish()

    private fun parseEvent(payload: JsonObject): List<StreamChunk> {
        val chunkType = payload["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
        val itemId = payload["item_id"]?.jsonPrimitive?.contentOrNull
        val outputIndex = payload["output_index"]?.jsonPrimitive?.intOrNull
        val contentIndex = payload["content_index"]?.jsonPrimitive?.intOrNull ?: 0
        val summaryIndex = payload["summary_index"]?.jsonPrimitive?.intOrNull ?: contentIndex
        val textId = itemId?.let { "$it:text:$contentIndex" }
        val summaryReasoningId = itemId?.let { "$it:reasoning:summary:$summaryIndex" }
        val contentReasoningId = itemId?.let { "$it:reasoning:content:$contentIndex" }

        return when (chunkType) {
            "response.output_text.delta" -> state.textDelta(
                textId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.reasoning_summary_text.delta" -> state.reasoningDelta(
                summaryReasoningId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
                state.reasoningMetadata[itemId],
                ReasoningType.SUMMARY_TEXT,
            )
            "response.reasoning_text.delta" -> state.reasoningDelta(
                contentReasoningId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
                state.reasoningMetadata[itemId],
                ReasoningType.REASONING_TEXT,
            )
            "response.content_part.added" -> {
                val part = payload["part"]?.jsonObject ?: return emptyList()
                if (part["type"]?.jsonPrimitive?.contentOrNull == "output_text") {
                    state.startText(textId ?: error("item_id not found"))
                } else {
                    emptyList()
                }
            }
            "response.content_part.done", "response.output_text.done" ->
                state.endText(textId ?: error("item_id not found"))
            "response.reasoning_summary_part.added" -> state.startReasoning(
                summaryReasoningId ?: error("item_id not found"),
                state.reasoningMetadata[itemId],
                ReasoningType.SUMMARY_TEXT,
            )
            "response.reasoning_summary_part.done",
            "response.reasoning_summary_text.done",
            "response.reasoning_text.done" -> emptyList()
            "response.output_item.added" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = item.itemIdOrCallId() ?: error("chunk id not found")
                when (type) {
                    "function_call" -> {
                        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: id
                        state.toolCallIdsByItemId[id] = callId
                        outputIndex?.let { state.toolCallIdsByOutputIndex[it] = callId }
                        state.startTool(
                            id = callId,
                            name = item["name"]?.jsonPrimitive?.contentOrNull ?: "",
                            initialInput = item["arguments"]?.jsonPrimitive?.contentOrNull ?: "",
                        )
                    }
                    "function_call_output" -> state.functionCallOutput(item)
                    "image_generation_call" -> state.startImage(id)
                    "reasoning" -> {
                        state.reasoningMetadata[id] = OpenAIReasoningMetadata(
                            reasoningId = id,
                            encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull,
                        ).toMetadata()
                        emptyList()
                    }
                    else -> if (isOpenAIServerToolCall(type)) {
                        state.startServerTool(item.toOpenAIServerTool())
                    } else {
                        emptyList()
                    }
                }
            }
            "response.output_item.done" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = item.itemIdOrCallId() ?: error("chunk id not found")
                when (type) {
                    "reasoning" -> {
                        val metadata = OpenAIReasoningMetadata(
                            reasoningId = id,
                            encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull,
                        ).toMetadata()
                        state.reasoningMetadata[id] = metadata
                        state.endReasoningItem(id, metadata)
                    }
                    "image_generation_call" -> buildList {
                        addAll(state.startImage(id))
                        item["result"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotEmpty)?.let {
                            add(StreamChunk.ImageSnapshot(id, it))
                        }
                        addAll(state.endImage(id))
                    }
                    "function_call" -> state.finishToolItem(item)
                    "function_call_output" -> state.functionCallOutput(item)
                    else -> if (isOpenAIServerToolCall(type)) {
                        val tool = item.toOpenAIServerTool()
                        state.endServerTool(
                            id = tool.toolCallId,
                            input = tool.input,
                            output = tool.output,
                            status = tool.status.takeUnless { it == ServerToolStatus.IN_PROGRESS }
                                ?: ServerToolStatus.COMPLETED,
                            metadata = tool.metadata,
                        )
                    } else {
                        emptyList()
                    }
                }
            }
            "response.function_call_arguments.delta" -> state.toolDelta(
                resolveToolCallId(payload, itemId, outputIndex),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.function_call_arguments.done" -> {
                val toolCallId = resolveToolCallId(payload, itemId, outputIndex)
                buildList {
                    addAll(state.checkFullInput(toolCallId, payload["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()))
                    // arguments.done 也可能紧接着收到 status=incomplete 的 item，等条目确认后再提交。
                    state.argumentsDone += toolCallId
                }
            }
            "response.image_generation_call.partial_image" -> {
                val requiredItemId = itemId ?: error("item_id not found")
                buildList {
                    addAll(state.startImage(requiredItemId))
                    add(StreamChunk.ImageSnapshot(
                        requiredItemId,
                        payload["partial_image_b64"]?.jsonPrimitive?.contentOrNull ?: "",
                    ))
                }
            }
            "response.completed", "response.incomplete" -> parseTerminalResponse(payload)
            "response.failed" -> failWithResponseError(payload)
            "error" -> failWithError(payload)
            else -> parseServerToolStatusEvent(chunkType, itemId)
        }
    }

    // 部分兼容网关的 arguments 事件不带 item_id，只带 call_id，依次回退到 call_id、output_index
    private fun resolveToolCallId(payload: JsonObject, itemId: String?, outputIndex: Int?): String =
        itemId?.let { state.toolCallIdsByItemId[it] ?: it }
            ?: payload["call_id"]?.jsonPrimitive?.contentOrNull
            ?: outputIndex?.let { state.toolCallIdsByOutputIndex[it] }
            ?: error("item_id not found")

    // function_call 的 item.id 在规范中是可选的，只有 call_id 必填
    private fun JsonObject.itemIdOrCallId(): String? =
        this["id"]?.jsonPrimitive?.contentOrNull ?: this["call_id"]?.jsonPrimitive?.contentOrNull

    private fun parseTerminalResponse(payload: JsonObject): List<StreamChunk> {
        val response = payload["response"]?.jsonObject
        val status = response?.get("status")?.jsonPrimitive?.contentOrNull
            ?: payload["type"]?.jsonPrimitive?.contentOrNull?.removePrefix("response.")
        val incompleteReason = response?.get("incomplete_details")?.jsonObjectOrNull
            ?.get("reason")?.jsonPrimitive?.contentOrNull
        val finishReason = if (status == "incomplete" && incompleteReason != null) {
            "$status:$incompleteReason"
        } else {
            status
        }

        return buildList {
            val output = (response?.get("output") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            // 终帧可能同时补发调用和结果，先按 call_id 记录结果，不依赖数组顺序。
            output.forEach { item ->
                if (item["type"]?.jsonPrimitive?.contentOrNull == "function_call_output") {
                    addAll(state.functionCallOutput(item))
                }
            }
            if (status == "completed") {
                output.forEach { item ->
                    if (item["type"]?.jsonPrimitive?.contentOrNull == "function_call") {
                        addAll(state.finishToolItem(item))
                    }
                }
            }
            parseUsage(response?.get("usage") as? JsonObject)?.let { add(StreamChunk.Usage(it)) }
            addAll(state.finish(
                finishReason = finishReason,
                responseId = response?.get("id")?.jsonPrimitive?.contentOrNull,
                model = response?.get("model")?.jsonPrimitive?.contentOrNull,
            ))
        }
    }

    private fun failWithResponseError(payload: JsonObject): Nothing {
        val response = payload["response"]?.jsonObject
        return failWithError(
            response?.get("error")?.takeUnless { it is JsonNull }
                ?: response
                ?: payload
        )
    }

    private fun failWithError(error: JsonElement): Nothing {
        state.abort()
        throw error.parseErrorDetail()
    }

    private fun parseServerToolStatusEvent(chunkType: String, itemId: String?): List<StreamChunk> {
        val event = chunkType.removePrefix("response.")
        val itemType = event.substringBeforeLast('.', missingDelimiterValue = "")
        val providerStatus = event.substringAfterLast('.', missingDelimiterValue = "")
        if (!isOpenAIServerToolCall(itemType) || itemId == null) return emptyList()

        return when (providerStatus) {
            "completed" -> state.endServerTool(itemId, status = ServerToolStatus.COMPLETED)
            "failed", "cancelled", "incomplete" ->
                state.endServerTool(itemId, status = ServerToolStatus.FAILED)
            else -> state.startServerTool(itemId, itemType.removeSuffix("_call"))
        }
    }

    private fun parseUsage(usage: JsonObject?): TokenUsage? {
        if (usage == null) return null
        return TokenUsage(
            promptTokens = usage["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            completionTokens = usage["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            totalTokens = usage["total_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            cachedTokens = usage["input_tokens_details"]?.jsonObjectOrNull
                ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0,
        )
    }

    private class ResponseStreamState {
        val toolCallIdsByItemId = mutableMapOf<String, String>()
        val toolCallIdsByOutputIndex = mutableMapOf<Int, String>()
        private val toolInputs = mutableMapOf<String, StringBuilder>()
        private val invalidToolIds = mutableSetOf<String>()
        val argumentsDone = mutableSetOf<String>()
        val reasoningMetadata = mutableMapOf<String, JsonObject>()

        // 文本 id（item:text:index）到当前 part id。xAI 在服务端工具前后都往同一个 message item 写正文，
        // 中间插进了其他 part 时要另起一段，part 才能按生成顺序排列
        private val openTexts = linkedMapOf<String, String>()
        private val textSegmentCounts = mutableMapOf<String, Int>()
        private val interruptedTextIds = mutableSetOf<String>()
        private val openReasoningIds = linkedSetOf<String>()
        private val openImageIds = linkedSetOf<String>()
        private val openToolIds = linkedSetOf<String>()
        private val unnamedToolIds = mutableSetOf<String>()
        private val lateToolNames = mutableMapOf<String, String>()
        private val endedToolIds = mutableSetOf<String>()
        private val toolOutputs = mutableMapOf<String, String>()
        private val openServerToolIds = linkedSetOf<String>()
        private val knownServerToolIds = mutableSetOf<String>()
        var finished = false
            private set

        fun abort() {
            finished = true
        }

        fun startText(id: String): List<StreamChunk> = buildList {
            if (interruptedTextIds.remove(id)) addAll(endText(id))
            if (id !in openTexts) {
                val segment = textSegmentCounts.merge(id, 1, Int::plus)!! - 1
                val partId = if (segment == 0) id else "$id#$segment"
                openTexts[id] = partId
                add(StreamChunk.TextStart(partId))
            }
        }
        fun textDelta(id: String, text: String) = startText(id) + StreamChunk.TextDelta(openTexts.getValue(id), text)
        fun endText(id: String): List<StreamChunk> {
            interruptedTextIds.remove(id)
            return listOfNotNull(openTexts.remove(id)?.let(StreamChunk::TextEnd))
        }

        // 正文之后追加了新的 part，正文再有内容就得写到新 part 里
        private fun interruptTexts() {
            interruptedTextIds += openTexts.keys
        }

        fun startReasoning(id: String, metadata: JsonObject?, reasoningType: ReasoningType) =
            if (openReasoningIds.add(id)) {
                interruptTexts()
                listOf(StreamChunk.ReasoningStart(id, metadata, reasoningType))
            } else {
                emptyList()
            }
        fun reasoningDelta(
            id: String,
            text: String,
            metadata: JsonObject?,
            reasoningType: ReasoningType,
        ) = startReasoning(id, metadata, reasoningType) +
            StreamChunk.ReasoningDelta(id, text, metadata, reasoningType)
        fun endReasoning(id: String, metadata: JsonObject?) =
            if (openReasoningIds.remove(id)) listOf(StreamChunk.ReasoningEnd(id, metadata)) else emptyList()

        fun endReasoningItem(itemId: String, metadata: JsonObject?): List<StreamChunk> {
            reasoningMetadata.remove(itemId)
            val ids = openReasoningIds.filter { it.startsWith("$itemId:reasoning:") }
            if (ids.isNotEmpty()) return ids.flatMap { endReasoning(it, metadata) }

            // encrypted_content 可以在 summary 为空时单独出现，仍需物化 metadata-only reasoning part。
            val id = "$itemId:reasoning:metadata:0"
            return startReasoning(id, metadata, ReasoningType.REASONING_TEXT) + endReasoning(id, metadata)
        }

        fun startImage(id: String) = if (openImageIds.add(id)) {
            interruptTexts()
            listOf(StreamChunk.ImageStart(id))
        } else {
            emptyList()
        }
        fun endImage(id: String) = if (openImageIds.remove(id)) listOf(StreamChunk.ImageEnd(id)) else emptyList()
        fun startTool(id: String, name: String, initialInput: String): List<StreamChunk> = buildList {
            if (id in endedToolIds || id in invalidToolIds) return@buildList
            if (openToolIds.add(id)) {
                interruptTexts()
                if (name.isBlank()) unnamedToolIds += id
                add(StreamChunk.ToolCallStart(id, name))
            } else if (name.isNotBlank() && unnamedToolIds.remove(id)) {
                lateToolNames[id] = name
                add(StreamChunk.ToolCallDelta(id, toolNameDelta = name))
            } else if (name.isNotBlank() && id in lateToolNames && lateToolNames[id] != name) {
                invalidateTool(id)
                return@buildList
            }
            addAll(checkFullInput(id, initialInput))
        }

        private fun invalidateTool(id: String) {
            invalidToolIds += id
            openToolIds.remove(id)
            toolInputs.remove(id)
        }

        fun checkFullInput(id: String, input: String): List<StreamChunk> {
            if (input.isEmpty() || id in endedToolIds || id in invalidToolIds) return emptyList()
            val previous = toolInputs[id]?.toString() ?: return toolDelta(id, input)
            // 有的网关在终帧重排 JSON 或插入空格。参数确实不一致时不允许补名后执行。
            if (previous != input && !runCatching {
                    json.parseToJsonElement(previous) == json.parseToJsonElement(input)
                }.getOrDefault(false)
            ) {
                invalidateTool(id)
            }
            return emptyList()
        }

        fun toolDelta(id: String, input: String): List<StreamChunk> = buildList {
            if (id in endedToolIds || id in invalidToolIds) return@buildList
            if (openToolIds.add(id)) {
                interruptTexts()
                unnamedToolIds += id
                add(StreamChunk.ToolCallStart(id))
            }
            if (input.isNotEmpty()) {
                toolInputs.getOrPut(id) { StringBuilder() }.append(input)
                add(StreamChunk.ToolCallDelta(id, inputDelta = input))
            }
        }
        fun finishToolItem(item: JsonObject): List<StreamChunk> = buildList {
            val id = item["call_id"]?.jsonPrimitive?.contentOrNull
                ?: item["id"]?.jsonPrimitive?.contentOrNull?.let { toolCallIdsByItemId[it] ?: it }
                ?: return@buildList
            if (id in endedToolIds) return@buildList
            val status = item["status"]?.jsonPrimitive?.contentOrNull
            if (status != null && status != "completed") {
                invalidateTool(id)
                return@buildList
            }
            // 只恢复已经收到过增量或服务端结果的调用。若网关漏掉 added，名称可能到终帧才出现。
            if (id !in openToolIds && id !in toolOutputs) return@buildList
            val name = item["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val input = item["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
            addAll(startTool(id, name, input))
            // 补名时 item.done 可能没有参数，保留增量供 response.completed 校验，最后由 finish 统一提交。
            if (id !in lateToolNames) addAll(endTool(id))
        }

        // 结果可能早于调用参数到达。ToolCallOutput 会关闭参数输入，必须等调用结束后再发。
        fun functionCallOutput(item: JsonObject): List<StreamChunk> {
            val id = item["call_id"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
            val output = item.functionCallOutputText()
            if (toolOutputs[id] == output || output.isEmpty() && id in toolOutputs) return emptyList()
            toolOutputs[id] = output
            return if (id in endedToolIds) listOf(StreamChunk.ToolCallOutput(id, output)) else emptyList()
        }

        private fun endTool(id: String): List<StreamChunk> = buildList {
            if (id in unnamedToolIds || !openToolIds.remove(id)) return@buildList
            endedToolIds += id
            toolInputs.remove(id)
            add(StreamChunk.ToolCallEnd(id))
            toolOutputs[id]?.let { add(StreamChunk.ToolCallOutput(id, it)) }
        }

        fun startServerTool(tool: me.rerere.ai.ui.UIMessagePart.ServerTool): List<StreamChunk> =
            startServerTool(tool.toolCallId, tool.toolName, tool.input, tool.metadata)

        fun startServerTool(
            id: String,
            toolName: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            metadata: JsonObject? = null,
        ): List<StreamChunk> = if (openServerToolIds.add(id)) {
            if (knownServerToolIds.add(id)) interruptTexts()
            listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
        } else if (input != null || metadata != null) {
            listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
        } else {
            emptyList()
        }

        fun endServerTool(
            id: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            output: kotlinx.serialization.json.JsonElement? = null,
            status: ServerToolStatus,
            metadata: JsonObject? = null,
        ): List<StreamChunk> {
            openServerToolIds.remove(id)
            // 没收到开始事件时 part 在这里新建
            if (knownServerToolIds.add(id)) interruptTexts()
            return listOf(StreamChunk.ServerToolEnd(id, input, output, status, metadata))
        }

        fun finish(
            finishReason: String? = null,
            responseId: String? = null,
            model: String? = null,
            done: Boolean = false,
        ): List<StreamChunk> {
            if (finished) return emptyList()
            finished = true
            return buildList {
                openTexts.keys.toList().forEach { addAll(endText(it)) }
                reasoningMetadata.toMap().forEach { (itemId, metadata) ->
                    addAll(endReasoningItem(itemId, metadata))
                }
                openReasoningIds.toList().forEach { addAll(endReasoning(it, null)) }
                openImageIds.toList().forEach { addAll(endImage(it)) }
                openToolIds.toList().forEach { id ->
                    if (id in toolOutputs || (finishReason == "completed" || done) && id in toolInputs ||
                        finishReason == null && id in argumentsDone && id !in lateToolNames
                    ) addAll(endTool(id))
                }
                openServerToolIds.clear()
                add(StreamChunk.Finish(finishReason, responseId, model))
            }
        }
    }
}
