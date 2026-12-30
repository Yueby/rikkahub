package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ToolApprovalRequiredException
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
    private val onCancelledPreview: ((UIMessage, Int) -> Unit)? = null,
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
                if (executeTools()) {
                    return finish(AgentFinishReason.AwaitingApproval(requestApprovals(checkNotNull(message))))
                }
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

    // 新的工具调用按定义判断是否需要审批，先交给 hooks 审核，没有放行的标为 Pending；返回仍在等待审批的调用
    private suspend fun requestApprovals(current: UIMessage): Set<String> {
        val calls = current.getTools().filterNot { it.isExecuted }
        val counts = calls.groupingBy { it.toolCallId }.eachCount()
        val reviewable = mutableListOf<UIMessagePart.Tool>()
        val parts = current.parts.map { part ->
            if (part !is UIMessagePart.Tool || part.isExecuted) return@map part
            val pending = pendingApproval(part) ?: return@map part
            // 审核结果按 id 返回，不能把一个调用的授权套给另一个调用。
            if (part.approvalState == ToolApprovalState.Auto && part.toolCallId.isNotBlank() &&
                counts[part.toolCallId] == 1 && canReview(pending)
            ) {
                reviewable += pending
            }
            pending
        }
        if (reviewable.isNotEmpty()) {
            events.emit(AgentEvent.ReviewingApprovals)
            val reviews = hooks.reviewApprovals(current, reviewable)
            update(current.copy(parts = parts.map { part ->
                if (part !is UIMessagePart.Tool || part !in reviewable) return@map part
                val review = reviews[part.toolCallId] ?: return@map part
                if (!canReview(part)) return@map part
                part.copy(approvalState = if (review.approved) {
                    ToolApprovalState.AutoApproved(review.reason)
                } else {
                    ToolApprovalState.Pending(review.reason)
                })
            }))
        } else if (parts != current.parts) {
            update(current.copy(parts = parts))
        }
        return checkNotNull(message).getTools().filter { it.isPending }.mapTo(LinkedHashSet()) { it.toolCallId }
    }

    private fun canReview(part: UIMessagePart.Tool): Boolean {
        val definition = findTool(part.toolName) ?: return false
        if (definition.requiresUserInput || part.approvalRevision != definition.approvalRevision) return false
        val args = try {
            json.parseToJsonElement(part.input.ifBlank { "{}" })
        } catch (_: IllegalArgumentException) {
            return false
        }
        return definition.canReview(args)
    }

    private fun pendingApproval(part: UIMessagePart.Tool): UIMessagePart.Tool? {
        if (part.approvalState is ToolApprovalState.AutoApproved) {
            if (canReview(part)) return null
            return part.awaitingManualApproval()
        }
        if (part.approvalState != ToolApprovalState.Auto) return null
        val definition = findTool(part.toolName) ?: return null
        if (!definition.needsApproval(part.inputAsJson())) return null
        return part.copy(
            approvalState = ToolApprovalState.Pending(),
            approvalRevision = definition.approvalRevision,
            startedAt = null,
            finishedAt = null,
        )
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
        val retry = request.retry.copy(retryOn = { it !is StreamChunkHandlingException && request.retry.retryOn(it) })
        return try {
            withRetry(retry, onRetry = { events.emit(AgentEvent.Retrying(it)) }) {
                // 每次重试都从本步开始时的消息重新合并，不会把重试的响应接在已经展示的半截回复后面；
                // 各次尝试共用同一个消息 id，调用方直接覆盖即可。
                val handler = StreamChunkHandler(params.model)
                var dirty = false
                var firstVisibleEmitted = false
                var firstChunk: TimeMark? = null
                var lastPreviewMark: TimeMark? = null
                var immediate: CompletableDeferred<Unit>? = null
                var emitting = false

                fun snapshot() = handler.snapshot().withStepStats(base, checkNotNull(firstChunk).elapsedNow())

                // 普通增量直接合并，每个窗口只唤醒一次收集方。结构事件等预览发出再继续，
                // 以免下一块（例如 ResetAttempt）覆盖必须立即展示的状态。
                val changes = Channel<Unit>(Channel.CONFLATED)
                fun ingest(chunk: StreamChunk) = synchronized(handler) {
                    val mark = firstChunk ?: timeSource.markNow().also { firstChunk = it }
                    handler.ingest(stepStart, chunk)
                    if (chunk === StreamChunk.ResetAttempt) firstVisibleEmitted = false
                    val firstVisible = !firstVisibleEmitted && chunk.hasVisibleContent()
                    if (firstVisible) firstVisibleEmitted = true
                    if (firstVisible || chunk.triggersImmediatePreview() ||
                        (lastPreviewMark ?: mark).elapsedNow() >= previewInterval
                    ) {
                        immediate = CompletableDeferred()
                    }
                    val ack = immediate
                    val wake = !dirty || ack != null
                    dirty = true
                    if (wake) changes.trySend(Unit)
                    ack
                }

                try {
                    coroutineScope {
                        launch {
                            try {
                                request.provider.streamText(
                                    request.providerSetting,
                                    messages,
                                    params
                                ).collect { chunk ->
                                    handleChunk { ingest(chunk) }?.await()
                                }
                                changes.close()
                            } catch (e: Throwable) {
                                // 先让收集方刷新尾部，再将上游错误交给重试策略。
                                changes.close(e)
                            }
                        }

                        // 只有原收集协程可以 emit。没有积压时不设定时器，停顿时按原窗口截止时间刷新。
                        var remaining: Duration? = null
                        while (true) {
                            val wait = remaining
                            val signal = if (wait == null) {
                                changes.receiveCatching()
                            } else {
                                withTimeoutOrNull(wait) { changes.receiveCatching() }
                            }
                            currentCoroutineContext().ensureActive()
                            val next = synchronized(handler) {
                                if (!dirty) return@synchronized null
                                val anchor = lastPreviewMark ?: checkNotNull(firstChunk)
                                val left = previewInterval - anchor.elapsedNow()
                                if (signal?.isSuccess == true && immediate == null && left.isPositive()) {
                                    remaining = left
                                    return@synchronized null
                                }
                                remaining = null
                                dirty = false
                                emitting = true
                                lastPreviewMark = timeSource.markNow()
                                val ack = immediate
                                immediate = null
                                handleChunk { snapshot() } to ack
                            }
                            if (next != null) {
                                val (message, ack) = next
                                handleChunk { preview(message, newPartsFrom = base.parts.size) }
                                emitting = false
                                ack?.complete(Unit)
                            }
                            if (signal?.isClosed == true) {
                                signal.exceptionOrNull()?.let { throw it }
                                break
                            }
                        }
                    }
                } finally {
                    // coroutineScope 已等待生产者退出，取消时无需再加锁，也不能再向 Flow 发事件。
                    if (!currentCoroutineContext().isActive && (dirty || emitting)) {
                        onCancelledPreview?.invoke(snapshot(), base.parts.size)
                    }
                }
                val finalAttempt = if (firstChunk != null) handler.snapshot() else stepStart
                finalAttempt.withoutStreamingTools().withStepStats(base, firstChunk?.elapsedNow() ?: Duration.ZERO)
            }
        } catch (e: StreamChunkHandlingException) {
            throw e.cause
        }
    }

    // 合并失败或下游处理失败都不是网络故障，不能重放模型请求。
    private inline fun <T> handleChunk(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw StreamChunkHandlingException(e)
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

    private suspend fun executeTools(): Boolean = coroutineScope {
        val reads = mutableMapOf<Int, Deferred<UIMessagePart.Tool>>()
        var awaitingApproval = false

        // 谁先完成就先保存谁，只有父协程按原位置更新消息并发送事件。
        suspend fun finishOneRead() {
            val (index, result) = select<Pair<Int, UIMessagePart.Tool>> {
                reads.forEach { (index, read) -> read.onAwait { index to it } }
            }
            reads.remove(index)
            if (result.isPending) awaitingApproval = true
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
            if (awaitingApproval) break
            if (part !is UIMessagePart.Tool || part.isExecuted) continue

            val runs = part.approvalState == ToolApprovalState.Auto || part.approvalState == ToolApprovalState.Approved ||
                part.approvalState is ToolApprovalState.AutoApproved
            if (!runs) {
                updateTool(index, part.copy(output = execute(part)))
                continue
            }
            val started = part.copy(startedAt = Clock.System.now(), finishedAt = null)
            updateTool(index, started)
            if (parallel) {
                reads[index] = async { runTool(started) }
            } else {
                val result = runTool(started)
                updateTool(index, result)
                if (result.isPending) {
                    awaitingApproval = true
                    break
                }
            }
        }
        while (reads.isNotEmpty()) finishOneRead()
        awaitingApproval
    }

    private suspend fun updateTool(index: Int, tool: UIMessagePart.Tool) {
        val current = checkNotNull(message)
        update(current.copy(parts = current.parts.toMutableList().apply { this[index] = tool }))
    }

    private suspend fun runTool(started: UIMessagePart.Tool): UIMessagePart.Tool {
        // 批次检查后可能等待前一个工具、事件收集器或并发读取的调度，执行前再读一次当前权限。
        pendingApproval(started)?.let { return it }
        return try {
            started.copy(output = execute(started), finishedAt = Clock.System.now())
        } catch (_: ToolApprovalRequiredException) {
            started.awaitingManualApproval()
        }
    }

    private fun UIMessagePart.Tool.awaitingManualApproval() =
        copy(approvalState = ToolApprovalState.Pending(), startedAt = null, finishedAt = null)

    private suspend fun execute(tool: UIMessagePart.Tool): List<UIMessagePart> =
        when (val state = tool.approvalState) {
            is ToolApprovalState.Denied -> errorOutput(
                "Tool execution denied by user. Reason: ${state.reason.ifBlank { "No reason provided" }}"
            )

            is ToolApprovalState.Answered -> listOf(UIMessagePart.Text(state.answer))
            ToolApprovalState.Auto, ToolApprovalState.Approved, is ToolApprovalState.AutoApproved -> invokeTool(tool)
            is ToolApprovalState.Pending -> error("Tool ${tool.toolCallId} is still waiting for approval")
        }

    private suspend fun invokeTool(tool: UIMessagePart.Tool): List<UIMessagePart> {
        val definition = findTool(tool.toolName)
        if ((tool.approvalState == ToolApprovalState.Approved || tool.approvalState is ToolApprovalState.AutoApproved) &&
            tool.approvalRevision != definition?.approvalRevision
        ) {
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
            val reviewed = definition.executeReviewed
            val output = when {
                tool.approvalState is ToolApprovalState.AutoApproved && reviewed != null ->
                    reviewed(args) { definition.canReview(args) }
                tool.approvalState == ToolApprovalState.Approved -> definition.execute(args)
                else -> (definition.executeAuto ?: definition.execute)(args)
            }
            output.ifEmpty { listOf(UIMessagePart.Text(EMPTY_TOOL_OUTPUT)) }
        } catch (e: ToolApprovalRequiredException) {
            throw e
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
