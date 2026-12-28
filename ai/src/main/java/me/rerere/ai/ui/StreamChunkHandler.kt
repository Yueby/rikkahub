package me.rerere.ai.ui

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.merge
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.util.json
import kotlin.time.Clock

/**
 * 将 Provider 产生的通用流事件合并为一条 [UIMessage]。
 *
 * 文本、推理和图片可能交错到达，因此不能只更新最后一个 part。本类会在收到对应的 `Start`
 * 事件时，记录事件 id 在 [UIMessage.parts] 中的位置；后续 `Delta`、`Snapshot` 和 `End`
 * 事件再通过同一 id 定位并更新该 part。工具调用则直接使用
 * [UIMessagePart.Tool.toolCallId] 定位。
 *
 * [handle] 不会修改传入的消息列表，而是返回包含更新后消息的新列表。如果列表末尾不是助手
 * 消息，第一个事件会自动创建一条空的助手消息。收到 [StreamChunk.Finish] 后，会标记消息完成
 * 并清除内部状态。
 *
 * ## 工作过程
 *
 * 1. 接收一个 [StreamChunk]，检查消息列表非空。
 * 2. 如果列表末尾不是助手消息，创建一条带有当前 [model] id 的空助手消息。
 * 3. 根据事件类型更新助手消息：
 *    - `TextStart/Delta/End`：创建、追加并结束文本 part。
 *    - `ReasoningStart/Delta/End`：创建、追加并标记推理 part 的完成时间。
 *    - `ToolCallStart/Delta/End`：按调用 id 创建工具 part，并逐步拼接工具名和输入参数。
 *    - `ServerToolStart/InputDelta/InputEnd/End`：追踪服务端工具的 JSON 输入、结果和状态。
 *    - `ImageStart/Delta/End`：创建图片 part，并逐步追加 Base64 数据。
 *    - `ImageSnapshot`：用最新的完整 Base64 快照替换同 id 图片的旧数据。
 *    - `Annotations`：追加并去重消息注解。
 *    - `Usage`：将本次用量合并到消息已有的 Token 用量中。
 *    - `Finish`：设置消息完成时间，结束尚未关闭的推理 part，并清空事件索引。
 * 4. 使用 [UIMessage.copy] 生成更新后的助手消息，将其替换到列表末尾并返回新列表。
 *
 * 一段文本流的典型调用顺序如下：
 *
 * ```
 * TextStart(id) -> TextDelta(id, ...) -> TextDelta(id, ...) -> TextEnd(id) -> Finish
 * ```
 *
 * [StreamChunk.Finish] 只代表响应流正常结束，并不保证一定到达。网络错误、协议解析失败或上层取消
 * Flow 时，流可能直接异常结束。此时已经合并的内容仍然保留，但消息的 `finishedAt` 可能为空，尚未
 * 收到 `ReasoningEnd` 的推理 part 也不会由本类自动结束。调用方应在 Flow 的完成或异常处理中执行
 * 必要的 UI 收尾，并丢弃当前 handler；不要将它复用于下一条响应流。
 *
 * 该类保存着一次响应流的合并状态，不是无状态转换器。每条并发响应流都必须使用独立实例，且
 * 事件应按 Provider 产生的顺序交给同一实例处理。
 */
class StreamChunkHandler(private val model: Model? = null) {
    private class ToolCallBuffer(
        val name: StringBuilder,
        val input: StringBuilder,
        var metadata: JsonObject?,
        var streamingInputChars: Int,
        var streamingInputOrder: Long,
    )

    // Map 的值是对应 part 在当前助手消息 parts 列表中的下标。
    private val textPartIndexes = mutableMapOf<String, Int>()
    private val reasoningPartIndexes = mutableMapOf<String, Int>()
    private val imagePartIndexes = mutableMapOf<String, Int>()
    private val toolCallPartIndexes = mutableMapOf<String, Int>()
    private val textBuffers = mutableMapOf<Int, StringBuilder>()
    private val reasoningBuffers = mutableMapOf<Int, StringBuilder>()
    private val imageBuffers = mutableMapOf<Int, StringBuilder>()
    private val toolCallBuffers = mutableMapOf<Int, ToolCallBuffer>()
    private val serverToolInputBuffers = mutableMapOf<String, StringBuilder>()
    private val mutableParts = mutableListOf<UIMessagePart>()
    private var toolInputOrder = 0L
    private var initialMessage: UIMessage? = null
    private var currentMessage: UIMessage? = null

    /**
     * 将一个 [chunk] 合并进消息列表末尾的助手消息，并返回新的消息列表。
     *
     * @throws IllegalArgumentException 当 [messages] 为空时抛出
     */
    fun handle(messages: List<UIMessage>, chunk: StreamChunk): List<UIMessage> {
        require(messages.isNotEmpty()) { "messages must not be empty" }

        val targetMessages = if (messages.last().role != MessageRole.ASSISTANT) {
            messages + UIMessage(modelId = model?.id, role = MessageRole.ASSISTANT, parts = emptyList())
        } else {
            messages
        }
        ingest(targetMessages.last(), chunk)
        return targetMessages.dropLast(1) + snapshot()
    }

    /**
     * 以均摊 O(1) 方式将 [chunk] 追加到内部可变缓冲区，不立即构造不可变 [UIMessage] 快照。
     * 调用方可在需要预览或流结束时调用 [snapshot] 物化当前状态。
     */
    fun ingest(baseMessage: UIMessage, chunk: StreamChunk) {
        if (initialMessage == null) {
            initialMessage = baseMessage
            currentMessage = baseMessage
            mutableParts.clear()
            mutableParts.addAll(baseMessage.parts)
        }
        appendInPlace(chunk)
    }

    /**
     * 将当前内部缓冲区物化为不可变的 [UIMessage] 快照，不修改内部状态。
     */
    fun snapshot(): UIMessage {
        val message = checkNotNull(currentMessage) { "No chunks have been ingested yet" }
        return message.copy(parts = materializeParts())
    }

    private fun materializeParts(): List<UIMessagePart> {
        if (textBuffers.isEmpty() &&
            reasoningBuffers.isEmpty() &&
            imageBuffers.isEmpty() &&
            toolCallBuffers.isEmpty()
        ) {
            return mutableParts.toList()
        }
        val parts = ArrayList<UIMessagePart>(mutableParts)
        for ((index, buffer) in textBuffers) {
            val part = parts[index] as UIMessagePart.Text
            parts[index] = part.copy(text = buffer.toString())
        }
        for ((index, buffer) in reasoningBuffers) {
            val part = parts[index] as UIMessagePart.Reasoning
            parts[index] = part.copy(reasoning = buffer.toString())
        }
        for ((index, buffer) in imageBuffers) {
            val part = parts[index] as UIMessagePart.Image
            parts[index] = part.copy(url = buffer.toString())
        }
        for ((index, buffer) in toolCallBuffers) {
            val part = parts[index] as UIMessagePart.Tool
            parts[index] = part.copy(
                toolName = buffer.name.toString(),
                input = buffer.input.toString(),
                metadata = buffer.metadata,
                streamingInputChars = buffer.streamingInputChars,
                streamingInputOrder = buffer.streamingInputOrder,
            )
        }
        return parts
    }

    private fun appendInPlace(chunk: StreamChunk) {
        val message = checkNotNull(currentMessage)
        when (chunk) {
            StreamChunk.ResetAttempt -> {
                val restored = checkNotNull(initialMessage)
                reset()
                currentMessage = restored
                mutableParts.addAll(restored.parts)
            }

            is StreamChunk.TextStart -> {
                if (chunk.id !in textPartIndexes) {
                    val index = mutableParts.size
                    mutableParts.add(UIMessagePart.Text("", chunk.metadata))
                    textPartIndexes[chunk.id] = index
                    textBuffers[index] = StringBuilder()
                }
            }

            is StreamChunk.TextDelta -> {
                val index = textPartIndexes[chunk.id]
                // 容忍 Provider 未发送 Start：首次收到 Delta 时直接创建对应 part。
                if (index == null || mutableParts.getOrNull(index) !is UIMessagePart.Text) {
                    val newIndex = mutableParts.size
                    mutableParts.add(UIMessagePart.Text("", chunk.metadata))
                    textPartIndexes[chunk.id] = newIndex
                    textBuffers[newIndex] = StringBuilder(chunk.text)
                } else {
                    val buffer = textBuffers.getOrPut(index) {
                        StringBuilder((mutableParts[index] as UIMessagePart.Text).text)
                    }
                    buffer.append(chunk.text)
                    if (chunk.metadata != null) {
                        val text = mutableParts[index] as UIMessagePart.Text
                        mutableParts[index] = text.copy(metadata = chunk.metadata)
                    }
                }
            }

            is StreamChunk.TextEnd -> {
                val index = textPartIndexes.remove(chunk.id)
                if (index != null) {
                    textBuffers.remove(index)?.let { buffer ->
                        val text = mutableParts[index] as UIMessagePart.Text
                        mutableParts[index] = text.copy(text = buffer.toString())
                    }
                }
            }

            is StreamChunk.ReasoningStart -> {
                if (chunk.id !in reasoningPartIndexes) {
                    val index = mutableParts.size
                    mutableParts.add(
                        UIMessagePart.Reasoning(
                            reasoning = "",
                            createdAt = Clock.System.now(),
                            finishedAt = null,
                            metadata = chunk.metadata,
                            reasoningType = chunk.reasoningType,
                        )
                    )
                    reasoningPartIndexes[chunk.id] = index
                    reasoningBuffers[index] = StringBuilder()
                }
            }

            is StreamChunk.ReasoningDelta -> {
                val index = reasoningPartIndexes[chunk.id]
                if (index == null || mutableParts.getOrNull(index) !is UIMessagePart.Reasoning) {
                    val newIndex = mutableParts.size
                    mutableParts.add(
                        UIMessagePart.Reasoning(
                            reasoning = "",
                            createdAt = Clock.System.now(),
                            finishedAt = null,
                            metadata = chunk.metadata,
                            reasoningType = chunk.reasoningType,
                        )
                    )
                    reasoningPartIndexes[chunk.id] = newIndex
                    reasoningBuffers[newIndex] = StringBuilder(chunk.text)
                } else {
                    val buffer = reasoningBuffers.getOrPut(index) {
                        StringBuilder((mutableParts[index] as UIMessagePart.Reasoning).reasoning)
                    }
                    buffer.append(chunk.text)
                    val reasoning = mutableParts[index] as UIMessagePart.Reasoning
                    if (chunk.metadata != null || reasoning.reasoningType != chunk.reasoningType) {
                        mutableParts[index] = reasoning.copy(
                            metadata = chunk.metadata ?: reasoning.metadata,
                            reasoningType = chunk.reasoningType,
                        )
                    }
                }
            }

            is StreamChunk.ReasoningEnd -> {
                val index = reasoningPartIndexes.remove(chunk.id)
                if (index != null && mutableParts.getOrNull(index) is UIMessagePart.Reasoning) {
                    val reasoning = mutableParts[index] as UIMessagePart.Reasoning
                    val text = reasoningBuffers.remove(index)?.toString() ?: reasoning.reasoning
                    mutableParts[index] = reasoning.copy(
                        reasoning = text,
                        finishedAt = Clock.System.now(),
                        metadata = chunk.metadata ?: reasoning.metadata,
                    )
                }
            }

            is StreamChunk.ToolCallStart -> {
                if (mutableParts.none { it is UIMessagePart.Tool && it.toolCallId == chunk.id }) {
                    val index = mutableParts.size
                    val order = ++toolInputOrder
                    mutableParts.add(
                        UIMessagePart.Tool(
                            toolCallId = chunk.id,
                            toolName = chunk.toolName,
                            input = "",
                            metadata = chunk.metadata,
                            streamingInputChars = 0,
                            streamingInputOrder = order,
                        )
                    )
                    toolCallPartIndexes[chunk.id] = index
                    toolCallBuffers[index] = ToolCallBuffer(
                        name = StringBuilder(chunk.toolName),
                        input = StringBuilder(),
                        metadata = chunk.metadata,
                        streamingInputChars = 0,
                        streamingInputOrder = order,
                    )
                }
            }

            is StreamChunk.ToolCallDelta -> {
                // 工具调用可以并行生成，通过 toolCallId 而不是 part 位置识别目标。
                var index = toolCallPartIndexes[chunk.id]
                var buffer = index?.let { toolCallBuffers[it] }
                if (buffer == null) {
                    val existingIndex = mutableParts.indexOfFirst {
                        it is UIMessagePart.Tool && it.toolCallId == chunk.id && it.streamingInputChars != null
                    }
                    if (existingIndex >= 0) {
                        val tool = mutableParts[existingIndex] as UIMessagePart.Tool
                        val newBuffer = ToolCallBuffer(
                            name = StringBuilder(tool.toolName),
                            input = StringBuilder(tool.input),
                            metadata = tool.metadata,
                            streamingInputChars = tool.streamingInputChars ?: 0,
                            streamingInputOrder = tool.streamingInputOrder,
                        )
                        toolCallPartIndexes[chunk.id] = existingIndex
                        toolCallBuffers[existingIndex] = newBuffer
                        index = existingIndex
                        buffer = newBuffer
                    }
                }
                if (buffer != null) {
                    // 结构化参数可能只上报字符数；仅补签名的事件不能抢占正在生成的调用。
                    val hasInput = chunk.inputDelta.isNotEmpty() ||
                        (chunk.inputChars != null && chunk.inputChars > buffer.streamingInputChars)
                    if (chunk.toolNameDelta.isNotEmpty()) buffer.name.append(chunk.toolNameDelta)
                    if (chunk.inputDelta.isNotEmpty()) buffer.input.append(chunk.inputDelta)
                    if (chunk.metadata != null) buffer.metadata = chunk.metadata
                    buffer.streamingInputChars = chunk.inputChars
                        ?: buffer.input.length.coerceAtLeast(buffer.streamingInputChars)
                    if (hasInput) buffer.streamingInputOrder = ++toolInputOrder
                }
            }

            is StreamChunk.ToolCallEnd -> {
                val index = toolCallPartIndexes[chunk.id]
                val buffer = index?.let { toolCallBuffers[it] }
                if (index != null && buffer != null) {
                    if (buffer.name.isNotBlank()) {
                        toolCallPartIndexes.remove(chunk.id)
                        toolCallBuffers.remove(index)
                        val tool = mutableParts[index] as UIMessagePart.Tool
                        mutableParts[index] = tool.copy(
                            toolName = buffer.name.toString(),
                            input = buffer.input.toString(),
                            metadata = buffer.metadata,
                            streamingInputChars = null,
                            streamingInputOrder = 0L,
                        )
                    }
                } else {
                    for (i in mutableParts.indices) {
                        val part = mutableParts[i]
                        if (part is UIMessagePart.Tool && part.toolCallId == chunk.id &&
                            part.streamingInputChars != null && part.toolName.isNotBlank()
                        ) {
                            mutableParts[i] = part.copy(streamingInputChars = null, streamingInputOrder = 0L)
                        }
                    }
                }
            }

            is StreamChunk.ToolCallOutput -> {
                val bufferedIndex = toolCallPartIndexes.remove(chunk.id)
                val buffer = bufferedIndex?.let { toolCallBuffers.remove(it) }
                if (bufferedIndex != null && buffer != null) {
                    val tool = mutableParts[bufferedIndex] as UIMessagePart.Tool
                    mutableParts[bufferedIndex] = tool.copy(
                        toolName = buffer.name.toString(),
                        input = buffer.input.toString(),
                        metadata = buffer.metadata,
                        output = listOf(UIMessagePart.Text(chunk.output)),
                        streamingInputChars = null,
                        streamingInputOrder = 0L,
                    )
                } else {
                    for (i in mutableParts.indices) {
                        val part = mutableParts[i]
                        if (part is UIMessagePart.Tool && part.toolCallId == chunk.id) {
                            mutableParts[i] = part.copy(
                                output = listOf(UIMessagePart.Text(chunk.output)),
                                streamingInputChars = null,
                                streamingInputOrder = 0L,
                            )
                        }
                    }
                }
            }

            is StreamChunk.ServerToolStart -> {
                val index = mutableParts.indexOfFirst {
                    it is UIMessagePart.ServerTool && it.toolCallId == chunk.id
                }
                if (index < 0) {
                    mutableParts.add(
                        UIMessagePart.ServerTool(
                            toolCallId = chunk.id,
                            toolName = chunk.toolName,
                            input = chunk.input,
                            status = ServerToolStatus.IN_PROGRESS,
                            metadata = chunk.metadata,
                        )
                    )
                } else {
                    val tool = mutableParts[index] as UIMessagePart.ServerTool
                    mutableParts[index] = tool.copy(
                        toolName = chunk.toolName.ifBlank { tool.toolName },
                        input = chunk.input ?: tool.input,
                        metadata = mergeMetadata(tool.metadata, chunk.metadata),
                    )
                }
            }

            is StreamChunk.ServerToolInputDelta -> {
                val buffer = serverToolInputBuffers.getOrPut(chunk.id) { StringBuilder() }
                buffer.append(chunk.inputDelta)
                if (chunk.metadata != null) {
                    updateServerToolInPlace(chunk.id) { tool ->
                        tool.copy(metadata = mergeMetadata(tool.metadata, chunk.metadata))
                    }
                }
            }

            is StreamChunk.ServerToolInputEnd -> {
                val input = serverToolInputBuffers.remove(chunk.id)?.toString()?.takeIf { it.isNotBlank() }
                    ?.let(::parseServerToolJson)
                if (input != null) {
                    updateServerToolInPlace(chunk.id) { it.copy(input = input) }
                }
            }

            is StreamChunk.ServerToolEnd -> {
                val bufferedInput = serverToolInputBuffers.remove(chunk.id)?.toString()?.takeIf { it.isNotBlank() }
                    ?.let(::parseServerToolJson)
                val index = mutableParts.indexOfFirst {
                    it is UIMessagePart.ServerTool && it.toolCallId == chunk.id
                }
                if (index < 0) {
                    mutableParts.add(
                        UIMessagePart.ServerTool(
                            toolCallId = chunk.id,
                            toolName = "",
                            input = chunk.input ?: bufferedInput,
                            output = chunk.output,
                            status = chunk.status,
                            metadata = chunk.metadata,
                        )
                    )
                } else {
                    updateServerToolInPlace(chunk.id) { tool ->
                        tool.copy(
                            input = chunk.input ?: bufferedInput ?: tool.input,
                            output = chunk.output ?: tool.output,
                            status = chunk.status,
                            metadata = mergeMetadata(tool.metadata, chunk.metadata),
                        )
                    }
                }
            }

            is StreamChunk.ImageStart -> {
                if (chunk.id !in imagePartIndexes) {
                    val index = mutableParts.size
                    val prefix = "data:${chunk.mimeType};base64,"
                    mutableParts.add(
                        UIMessagePart.Image(
                            url = prefix,
                            metadata = chunk.metadata,
                        )
                    )
                    imagePartIndexes[chunk.id] = index
                    imageBuffers[index] = StringBuilder(prefix)
                }
            }

            is StreamChunk.ImageDelta -> {
                val index = imagePartIndexes[chunk.id]
                if (index == null || mutableParts.getOrNull(index) !is UIMessagePart.Image) {
                    val newIndex = mutableParts.size
                    mutableParts.add(UIMessagePart.Image("", chunk.metadata))
                    imagePartIndexes[chunk.id] = newIndex
                    imageBuffers[newIndex] = StringBuilder(chunk.data)
                } else {
                    val buffer = imageBuffers.getOrPut(index) {
                        StringBuilder((mutableParts[index] as UIMessagePart.Image).url)
                    }
                    buffer.append(chunk.data)
                    if (chunk.metadata != null) {
                        val image = mutableParts[index] as UIMessagePart.Image
                        mutableParts[index] = image.copy(metadata = chunk.metadata)
                    }
                }
            }

            is StreamChunk.ImageSnapshot -> {
                val index = imagePartIndexes[chunk.id]
                if (index == null || mutableParts.getOrNull(index) !is UIMessagePart.Image) {
                    val newIndex = mutableParts.size
                    mutableParts.add(
                        UIMessagePart.Image(
                            url = "data:image/png;base64,${chunk.data}",
                            metadata = chunk.metadata,
                        )
                    )
                    imagePartIndexes[chunk.id] = newIndex
                } else {
                    val image = mutableParts[index] as UIMessagePart.Image
                    val currentUrl = imageBuffers.remove(index)?.toString() ?: image.url
                    // Snapshot 是一张完整的可渲染图片，只替换 data URL 的数据部分；
                    // 与 ImageDelta 不同，它不会把数据追加到上一帧之后。
                    val dataUrlPrefix = currentUrl.substringBefore(",").takeIf { it.startsWith("data:") }
                        ?: "data:image/png;base64"
                    mutableParts[index] = image.copy(
                        url = "$dataUrlPrefix,${chunk.data}",
                        metadata = chunk.metadata ?: image.metadata,
                    )
                }
            }

            is StreamChunk.ImageEnd -> {
                val index = imagePartIndexes.remove(chunk.id)
                if (index != null) {
                    imageBuffers.remove(index)?.let { buffer ->
                        val image = mutableParts[index] as UIMessagePart.Image
                        mutableParts[index] = image.copy(url = buffer.toString())
                    }
                }
            }

            is StreamChunk.Annotations -> {
                currentMessage = message.copy(annotations = (message.annotations + chunk.annotations).distinct())
            }

            is StreamChunk.Usage -> {
                currentMessage = message.copy(usage = message.usage.merge(chunk.usage))
            }

            is StreamChunk.Finish -> {
                val finished = message.copy(parts = materializeParts()).withoutStreamingTools().copy(
                    finishedAt = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
                ).finishReasoning()
                reset()
                currentMessage = finished
                mutableParts.addAll(finished.parts)
            }
        }
    }

    private fun reset() {
        initialMessage = null
        currentMessage = null
        mutableParts.clear()
        textPartIndexes.clear()
        reasoningPartIndexes.clear()
        imagePartIndexes.clear()
        toolCallPartIndexes.clear()
        textBuffers.clear()
        reasoningBuffers.clear()
        imageBuffers.clear()
        toolCallBuffers.clear()
        serverToolInputBuffers.clear()
        toolInputOrder = 0L
    }

    private fun updateServerToolInPlace(
        id: String,
        transform: (UIMessagePart.ServerTool) -> UIMessagePart.ServerTool,
    ) {
        for (i in mutableParts.indices) {
            val part = mutableParts[i]
            if (part is UIMessagePart.ServerTool && part.toolCallId == id) {
                mutableParts[i] = transform(part)
            }
        }
    }
}

private fun parseServerToolJson(value: String) = runCatching {
    json.parseToJsonElement(value)
}.getOrElse { JsonPrimitive(value) }

private fun mergeMetadata(old: JsonObject?, new: JsonObject?): JsonObject? = when {
    old == null -> new
    new == null -> old
    else -> JsonObject(old + new)
}

fun List<UIMessage>.handleTextGenerationResult(
    result: TextGenerationResult,
    model: Model? = null,
): List<UIMessage> {
    require(isNotEmpty()) { "messages must not be empty" }
    val incoming = result.message.copy(
        modelId = model?.id,
        usage = result.usage,
        finishedAt = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()),
    ).finishReasoning()
    return if (last().role != incoming.role) {
        this + incoming
    } else {
        dropLast(1) + last().appendMessage(incoming).copy(
            modelId = model?.id ?: last().modelId,
            usage = last().usage.merge(result.usage ?: TokenUsage()),
            finishedAt = incoming.finishedAt,
        ).finishReasoning()
    }
}

private fun UIMessage.appendMessage(delta: UIMessage): UIMessage {
    var newParts = delta.parts.fold(parts) { acc, deltaPart ->
        when (deltaPart) {
            is UIMessagePart.Text -> {
                if (deltaPart.text.isEmpty()) {
                    acc
                } else {
                    val lastPart = acc.lastOrNull()
                    if (lastPart is UIMessagePart.Text) {
                        acc.dropLast(1) + lastPart.copy(text = lastPart.text + deltaPart.text)
                    } else {
                        acc + deltaPart
                    }
                }
            }

            // 非流式解析已经产出完整可渲染的 URL(data URI 或 http)，
            // 这里每张图片都是独立的完整图片，不能拼接 URL 或补 data 前缀。
            is UIMessagePart.Image -> acc + deltaPart

            is UIMessagePart.Reasoning -> {
                // 非流式结果里每个推理块都是完整的，签名等 metadata 只对自己那一块有效，
                // 拼到相邻的块上回传时会校验失败。
                if (deltaPart.reasoning.isEmpty() && deltaPart.metadata == null) acc else acc + deltaPart
            }

            is UIMessagePart.Tool -> {
                if (deltaPart.toolCallId.isBlank()) {
                    val lastTool = acc.lastOrNull { it is UIMessagePart.Tool } as? UIMessagePart.Tool
                    if (lastTool != null) {
                        acc.map { part -> if (part === lastTool) part.merge(deltaPart) else part }
                    } else {
                        acc + deltaPart.copy()
                    }
                } else {
                    val existingPart = acc.find {
                        it is UIMessagePart.Tool && it.toolCallId == deltaPart.toolCallId
                    } as? UIMessagePart.Tool
                    if (existingPart == null) {
                        acc + deltaPart.copy()
                    } else {
                        acc.map { part ->
                            if (part is UIMessagePart.Tool && part.toolCallId == deltaPart.toolCallId) {
                                part.merge(deltaPart)
                            } else {
                                part
                            }
                        }
                    }
                }
            }

            is UIMessagePart.ServerTool -> {
                val existingPart = acc.find {
                    it is UIMessagePart.ServerTool && it.toolCallId == deltaPart.toolCallId
                } as? UIMessagePart.ServerTool
                if (existingPart == null) {
                    acc + deltaPart
                } else {
                    acc.map { part ->
                        if (part is UIMessagePart.ServerTool && part.toolCallId == deltaPart.toolCallId) {
                            part.copy(
                                toolName = deltaPart.toolName.ifBlank { part.toolName },
                                input = deltaPart.input ?: part.input,
                                output = deltaPart.output ?: part.output,
                                status = deltaPart.status,
                                metadata = mergeMetadata(part.metadata, deltaPart.metadata),
                            )
                        } else {
                            part
                        }
                    }
                }
            }

            else -> acc
        }
    }

    if (parts.filterIsInstance<UIMessagePart.Reasoning>().isNotEmpty() &&
        delta.parts.filterIsInstance<UIMessagePart.Reasoning>().isEmpty()
    ) {
        newParts = newParts.map { part ->
            if (part is UIMessagePart.Reasoning && part.finishedAt == null) {
                part.copy(finishedAt = Clock.System.now())
            } else {
                part
            }
        }
    }

    return copy(
        parts = newParts,
        annotations = delta.annotations.ifEmpty { annotations },
    )
}
