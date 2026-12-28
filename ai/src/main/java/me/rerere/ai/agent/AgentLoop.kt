package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.sum
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishReasoning
import me.rerere.ai.ui.withoutStreamingTools
import me.rerere.ai.util.HttpException
import me.rerere.ai.util.json
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// 输出为空的工具会被当成没执行过，之后每一步都会再执行一次，所以换成占位文本
private const val EMPTY_TOOL_OUTPUT = "(no output)"
private const val MAX_PARALLEL_READS = 3
internal val DEFAULT_PREVIEW_INTERVAL: Duration = 40.milliseconds

private class StreamChunkHandlingException(override val cause: Throwable) : RuntimeException(cause)

internal class AgentLoop(
    private val request: AgentRequest,
    private val hooks: AgentHooks,
    private val events: FlowCollector<AgentEvent>,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val previewInterval: Duration = DEFAULT_PREVIEW_INTERVAL,
) {
    private val history: List<UIMessage>

    // 本轮的助手消息；新的一轮在第一次请求模型时才创建
    private var message: UIMessage?

    init {
        val messages = request.messages.map { it.withoutStreamingTools() }
        val last = messages.lastOrNull()
        if (last?.role == MessageRole.ASSISTANT) {
            history = messages.dropLast(1)
            message = last
        } else {
            history = messages
            message = null
        }
    }

    suspend fun run() {
        var steps = 0
        while (true) {
            val current = message
            var toolsExecuted = false
            if (current != null && current.getTools().any { !it.isExecuted }) {
                val pending = requestApprovals(current)
                if (pending.isNotEmpty()) return finish(AgentFinishReason.AwaitingApproval(pending))
                executeTools()
                toolsExecuted = true
            } else if (current != null && steps > 0) {
                return finish(AgentFinishReason.Completed)
            }
            if (steps == request.maxSteps) return finish(AgentFinishReason.StepLimitReached)
            // 只在刚执行完工具时问：接着一条已经执行完的消息继续时不问，否则暂停之后再运行又会立刻暂停
            if (toolsExecuted && hooks.shouldPause(checkNotNull(message))) return finish(AgentFinishReason.Paused)
            generateStep()
            steps++
        }
    }

    // 新的工具调用按定义判断是否需要审批，需要的标为 Pending；返回仍在等待审批的调用
    private suspend fun requestApprovals(current: UIMessage): Set<String> {
        val updated = current.copy(
            parts = current.parts.map { part ->
                if (part is UIMessagePart.Tool && !part.isExecuted &&
                    part.approvalState == ToolApprovalState.Auto
                ) {
                    val definition = findTool(part.toolName)
                    if (definition != null && definition.needsApproval(part.inputAsJson())) {
                        part.copy(
                            approvalState = ToolApprovalState.Pending,
                            approvalRevision = definition.approvalRevision,
                        )
                    } else {
                        part
                    }
                } else {
                    part
                }
            }
        )
        if (updated != current) update(updated)
        return updated.getTools().filter { it.isPending }.mapTo(LinkedHashSet()) { it.toolCallId }
    }

    private suspend fun generateStep() {
        appendPendingParts()
        val current = message
        val step = hooks.prepareStep(if (current == null) history else history + current)
        val params = step.params.copy(tools = request.tools.map { tool ->
            if (tool.approvalRevision == null) tool else tool.copy(approvalRevision = null)
        })
        val providerMessages = step.messages.map { message ->
            if (message.getTools().none { it.approvalRevision != null }) {
                message
            } else {
                message.copy(
                    parts = message.parts.map { part ->
                        if (part is UIMessagePart.Tool &&
                            part.approvalRevision != null) {
                            part.copy(approvalRevision = null)
                        } else {
                            part
                        }
                    },
                )
            }
        }
        // 只带着追加内容创建的消息还没有模型 id
        val base = current?.let { it.copy(modelId = it.modelId ?: params.model.id) } ?: UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            modelId = params.model.id,
        )
        val generated = if (request.stream) {
            stream(providerMessages, params, base)
        } else {
            generate(providerMessages, params, base)
        }
        update(hooks.finishStep(generated, newPartsFrom = base.parts.size).copy(finishedAt = now()))
    }

    // 续写普通回复时最后一个 part 不是执行完的工具或通知，这时追加会把续写变成新的一轮
    private suspend fun appendPendingParts() {
        val current = message
        if (current != null && !current.parts.lastOrNull().isModelsTurn()) return
        val parts = hooks.pendingParts()
        if (parts.isEmpty()) return
        val base = current ?: UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        update(base.copy(parts = base.parts + parts))
    }

    private suspend fun stream(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
    ): UIMessage {
        // 多轮工具调用共用同一条助手消息，消息上已有的 usage 和耗时来自之前的步骤。
        // 本步从清空的统计开始（merge 只适合同一次请求内的快照），再与之前的步骤累加。
        val stepStart = base.copy(usage = null, generationTimeMs = null)
        return try {
            withRetry(request.retry, onRetry = { events.emit(AgentEvent.Retrying(it)) }) {
                // 每次重试都从本步开始时的消息重新合并，不会把重试的响应接在已经展示的半截回复后面；
                // 各次尝试共用同一个消息 id，调用方直接覆盖即可。
                val handler = StreamChunkHandler(params.model)
                var hasChunks = false
                var hasUnflushedChanges = false
                var firstVisibleEmitted = false
                var firstChunk: TimeMark? = null
                var lastPreviewMark: TimeMark? = null

                suspend fun flushPreview(mark: TimeMark) {
                    hasUnflushedChanges = false
                    lastPreviewMark = timeSource.markNow()
                    preview(handler.snapshot().withStepStats(base, mark.elapsedNow()), newPartsFrom = base.parts.size)
                }

                try {
                    request.provider.streamText(request.providerSetting, messages, params).collect { chunk ->
                        try {
                            val mark = firstChunk ?: timeSource.markNow().also { firstChunk = it }
                            handler.ingest(stepStart, chunk)
                            hasChunks = true
                            hasUnflushedChanges = true
                            if (chunk === StreamChunk.ResetAttempt) {
                                firstVisibleEmitted = false
                            }
                            val shouldFlush = when {
                                chunk.triggersImmediatePreview() -> true
                                !firstVisibleEmitted && chunk.hasVisibleContent() -> {
                                    firstVisibleEmitted = true
                                    true
                                }
                                else -> {
                                    val anchor = lastPreviewMark ?: mark
                                    anchor.elapsedNow() >= previewInterval
                                }
                            }
                            if (shouldFlush) {
                                flushPreview(mark)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            // 合并失败或下游处理失败都不是网络故障，不能重放模型请求
                            throw StreamChunkHandlingException(e)
                        }
                    }
                } finally {
                    if (hasUnflushedChanges && currentCoroutineContext().isActive) {
                        val mark = firstChunk
                        if (mark != null) {
                            try {
                                flushPreview(mark)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                throw StreamChunkHandlingException(e)
                            }
                        }
                    }
                }
                val finalAttempt = if (hasChunks) handler.snapshot() else stepStart
                finalAttempt.withoutStreamingTools().withStepStats(base, firstChunk?.elapsedNow() ?: Duration.ZERO)
            }
        } catch (e: StreamChunkHandlingException) {
            throw e.cause
        }
    }

    private suspend fun generate(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
    ): UIMessage {
        // 非流式拿不到首 token 时间，只能统计最后一次尝试的整个请求耗时
        var requestMark = TimeSource.Monotonic.markNow()
        val result = withRetry(request.retry, onRetry = { events.emit(AgentEvent.Retrying(it)) }) {
            requestMark = TimeSource.Monotonic.markNow()
            request.provider.generateText(request.providerSetting, messages, params)
        }
        val requestTime = requestMark.elapsedNow()
        // 和流式一样只追加 part，不并进之前步骤的文本或推理里，否则 newPartsFrom 之后就不全是这一步的内容了。
        // 一次请求只有一份 usage；没有返回时保持为空，累加时沿用之前步骤的统计
        val generated = base.copy(
            parts = base.parts + result.message.parts,
            annotations = result.message.annotations.ifEmpty { base.annotations },
            modelId = params.model.id,
            usage = result.usage,
        ).finishReasoning().withStepStats(base, requestTime)
        preview(generated, newPartsFrom = base.parts.size)
        return generated
    }

    private suspend fun executeTools() = coroutineScope {
        val reads = mutableMapOf<Int, Deferred<UIMessagePart.Tool>>()

        // 谁先完成就先保存谁，只有父协程按原位置更新消息并发送事件。
        suspend fun finishOneRead() {
            val (index, result) = select<Pair<Int, UIMessagePart.Tool>> {
                reads.forEach { (index, read) -> read.onAwait { index to it } }
            }
            reads.remove(index)
            updateTool(index, result)
        }

        for ((index, part) in checkNotNull(message).parts.withIndex()) {
            val parallel = part is UIMessagePart.Tool && !part.isExecuted &&
                part.approvalState == ToolApprovalState.Auto && findTool(part.toolName)?.parallelRead == true
            if (!parallel) {
                while (reads.isNotEmpty()) finishOneRead()
            } else if (reads.size == MAX_PARALLEL_READS) {
                finishOneRead()
            }
            if (part !is UIMessagePart.Tool || part.isExecuted) continue

            val runs = part.approvalState == ToolApprovalState.Auto || part.approvalState == ToolApprovalState.Approved
            if (!runs) {
                updateTool(index, part.copy(output = execute(part)))
                continue
            }
            val started = part.copy(startedAt = Clock.System.now(), finishedAt = null)
            updateTool(index, started)
            if (parallel) {
                reads[index] = async { runTool(started) }
            } else {
                updateTool(index, runTool(started))
            }
        }
        while (reads.isNotEmpty()) finishOneRead()
    }

    private suspend fun updateTool(index: Int, tool: UIMessagePart.Tool) {
        val current = checkNotNull(message)
        update(current.copy(parts = current.parts.toMutableList().apply { this[index] = tool }))
    }

    private suspend fun runTool(started: UIMessagePart.Tool) =
        started.copy(output = execute(started), finishedAt = Clock.System.now())

    private suspend fun execute(tool: UIMessagePart.Tool): List<UIMessagePart> =
        when (val state = tool.approvalState) {
            is ToolApprovalState.Denied -> errorOutput(
                "Tool execution denied by user. Reason: ${state.reason.ifBlank { "No reason provided" }}"
            )

            is ToolApprovalState.Answered -> listOf(UIMessagePart.Text(state.answer))
            ToolApprovalState.Auto, ToolApprovalState.Approved -> invokeTool(tool)
            ToolApprovalState.Pending -> error("Tool ${tool.toolCallId} is still waiting for approval")
        }

    private suspend fun invokeTool(tool: UIMessagePart.Tool): List<UIMessagePart> {
        val definition = findTool(tool.toolName)
        if (tool.approvalState == ToolApprovalState.Approved && tool.approvalRevision != definition?.approvalRevision) {
            return errorOutput(
                "Tool changed since approval was requested. Request a new approval before running it.",
                "stale_tool_approval",
            )
        }
        if (definition ==
            null) {
            return errorOutput("Unknown tool. Choose a tool from the available list.", "tool_not_found")
        }
        val args = try {
            json.parseToJsonElement(tool.input.ifBlank { "{}" })
        } catch (_: IllegalArgumentException) {
            return errorOutput("Invalid tool arguments. Provide valid JSON matching the schema.", "invalid_arguments")
        }
        return try {
            definition.execute(args).ifEmpty { listOf(UIMessagePart.Text(EMPTY_TOOL_OUTPUT)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 异常消息可能含完整请求或凭据，仅传递可操作的分类。超时不能证明写入失败。
            when (e) {
                is SocketTimeoutException -> errorOutput(
                    "Timed out. Check the outcome before repeating any action.",
                    "tool_timeout"
                )
                is FileNotFoundException -> errorOutput(
                    "File unavailable. Verify the path and access.",
                    "file_unavailable"
                )
                is SecurityException -> errorOutput("Access denied. Check tool permissions.", "permission_denied")
                is IllegalArgumentException -> errorOutput(
                    "Check the argument types and allowed ranges.",
                    "invalid_arguments"
                )
                is HttpException -> when (e.statusCode) {
                    401, 403 -> errorOutput("Access denied. Check the service authorization.", "permission_denied")
                    429 -> errorOutput("Service rate limit reached. Wait before retrying.", "rate_limited")
                    else -> errorOutput(
                        "Service request failed. Check the outcome before repeating any action.",
                        "service_error"
                    )
                }
                is IOException -> errorOutput("I/O failure. Verify the result before repeating any action.", "io_error")
                else -> errorOutput(
                    "Tool execution failed. Check the inputs and tool availability.",
                    "tool_execution_failed"
                )
            }
        }
    }

    private fun findTool(name: String) = request.tools.find { it.name == name }

    private suspend fun update(updated: UIMessage) {
        message = updated
        events.emit(AgentEvent.MessageUpdated(updated))
    }

    // 生成中途的内容只发给调用方，这一步结束前循环内部一直基于原始内容合并
    private suspend fun preview(generating: UIMessage, newPartsFrom: Int) {
        events.emit(AgentEvent.MessageUpdated(hooks.previewStep(generating, newPartsFrom)))
    }

    private suspend fun finish(reason: AgentFinishReason) {
        events.emit(AgentEvent.Finished(checkNotNull(message), reason))
    }
}

private fun UIMessagePart?.isModelsTurn() =
    (this is UIMessagePart.Tool && isExecuted) || this is UIMessagePart.Notice

private fun errorOutput(error: String, code: String? = null): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject {
        put("error", error)
        if (code != null) put("code", code)
    }.toString()))

// 把本步的 usage 和生成耗时累加到之前步骤的统计上；接收者只带本步的 usage
private fun UIMessage.withStepStats(stepBase: UIMessage, stepTime: Duration): UIMessage = copy(
    usage = stepBase.usage.sum(usage),
    generationTimeMs = (stepBase.generationTimeMs ?: 0L) + stepTime.inWholeMilliseconds,
    // 上下文占用只看最后一次请求，usage 是多步累计值；本步没返回 usage 时沿用之前步骤的
    lastUsage = usage ?: stepBase.lastUsage,
    stepCount = (stepBase.stepCount ?: 0) + 1,
)

private fun StreamChunk.triggersImmediatePreview(): Boolean = when (this) {
    is StreamChunk.ToolCallStart,
    is StreamChunk.ToolCallEnd,
    is StreamChunk.ToolCallOutput,
    is StreamChunk.ServerToolStart,
    is StreamChunk.ServerToolEnd,
    is StreamChunk.ReasoningEnd,
    is StreamChunk.ImageSnapshot,
    is StreamChunk.Annotations,
    is StreamChunk.ResetAttempt,
    is StreamChunk.Finish,
    -> true

    else -> false
}

private fun StreamChunk.hasVisibleContent(): Boolean = when (this) {
    is StreamChunk.TextDelta -> text.isNotEmpty()
    is StreamChunk.ReasoningDelta -> text.isNotEmpty()
    is StreamChunk.ImageDelta -> data.isNotEmpty()
    is StreamChunk.ToolCallDelta ->
        toolNameDelta.isNotEmpty() || inputDelta.isNotEmpty() || (inputChars != null && inputChars > 0)
    else -> false
}

private fun now() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
