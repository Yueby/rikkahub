package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.Tool
import me.rerere.ai.core.ToolApprovalRequiredException
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.providers.openai.ResponseApiStreamDecoder
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class AgentLoopTest {
    private val model = Model(modelId = "test-model")
    private val provider = FakeProvider()
    private val hooks = RecordingHooks(model)

    private fun request(
        messages: List<UIMessage> = listOf(UIMessage.user("hi")),
        tools: List<Tool> = emptyList(),
        stream: Boolean = true,
        maxSteps: Int = 256,
        retry: RetryPolicy = RetryPolicy.NONE,
    ) = AgentRequest(
        provider = provider,
        providerSetting = ProviderSetting.OpenAI(),
        messages = messages,
        tools = tools,
        stream = stream,
        maxSteps = maxSteps,
        retry = retry,
    )

    private suspend fun runToEnd(
        request: AgentRequest = request(),
        hooks: AgentHooks = this.hooks,
    ) = runAgent(request, hooks).toList()

    // 模拟会改内容的输出转换：给这一步新增的文本加后缀，之前步骤的文本不能被重复处理，也不能漏掉
    private val suffixHooks = object : AgentHooks by hooks {
        override suspend fun finishStep(message: UIMessage, newPartsFrom: Int) = message.copy(
            parts = message.parts.mapIndexed { index, part ->
                if (index >= newPartsFrom && part is UIMessagePart.Text) part.copy(text = part.text + "!") else part
            }
        )
    }

    @Test
    fun `unfinished calls are not approved executed or resumed even with a complete JSON prefix`() = runTest {
        var runs = 0
        val tools = listOf(tool("search") {
            runs++
            ok()
        }, tool("approval", needsApproval = true))
        provider.stream {
            emit(StreamChunk.ToolCallStart("blank", "search"))
            emit(StreamChunk.ToolCallStart("partial", "approval"))
            emit(StreamChunk.ToolCallDelta("partial", inputDelta = "{}"))
        }
        val events = runToEnd(request(tools = tools))
        assertTrue(events.finished().message.getTools().isEmpty())
        val preview = events.filterIsInstance<AgentEvent.MessageUpdated>().last { it.message.getTools().size == 2 }
        assertTrue(preview.message.getTools().none { it.canResumeExecution })

        provider.stream { text("continued") }
        val resumed = runToEnd(request(messages = listOf(UIMessage.user("go"), preview.message), tools = tools))
        assertTrue(provider.requests.last().messages.last().getTools().isEmpty())
        assertEquals(AgentFinishReason.Completed, resumed.finished().reason)
        assertEquals(0, runs)
    }

    @Test
    fun `responses terminal output prevents local execution without intermediate argument events`() = runTest {
        var runs = 0
        val search = tool("search") {
            runs++
            ok()
        }
        provider.stream {
            val decoder = ResponseApiStreamDecoder()
            val start = """{"type":"response.output_item.added","item":{
                "type":"function_call","id":"fc","call_id":"c","name":"search","arguments":""}}"""
            val end = """{"type":"response.completed","response":{"status":"completed","output":[
                {"type":"function_call","id":"fc","call_id":"c","name":"search","arguments":"{\"q\":\"kotlin\"}"},
                {"type":"function_call_output","id":"out","call_id":"c","output":"server result"}]}}"""
            for (data in listOf(start, end)) {
                decoder.accept(SseEvent(data = data)).chunks.forEach { emit(it) }
            }
        }

        val finished = runToEnd(request(tools = listOf(search), maxSteps = 1)).finished()
        assertEquals(0, runs)
        assertEquals(AgentFinishReason.Completed, finished.reason)
        val result = finished.message.getTools().single()
        assertEquals("c", result.toolCallId)
        assertEquals("""{"q":"kotlin"}""", result.input)
        assertEquals("server result", result.outputText())
    }

    @Test
    fun `reply without tool calls completes after one request`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val events = runToEnd()

        val finished = events.finished()
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("hello"), finished.message.texts())
        assertEquals(MessageRole.ASSISTANT, finished.message.role)
        assertEquals(model.id, finished.message.modelId)
        assertNotNull(finished.message.finishedAt)
        assertEquals(1, provider.requests.size)
        // 第一步还没有内容的助手消息不能发给模型
        assertEquals(listOf(MessageRole.USER), hooks.prepared.single().map { it.role })
        assertEquals(setOf(finished.message.id), events.messageIds())
    }

    @Test
    fun `tool results go back to the model inside the same assistant message`() = runTest {
        val received = mutableListOf<JsonElement>()
        val search = tool("search") { args ->
            received += args
            listOf(UIMessagePart.Text("result"))
        }
        provider.stream {
            toolCall("call-1", "search", """{"q":"kotlin"}""")
            finish()
        }
        provider.stream {
            text("answer")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(search))).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("kotlin", received.single().jsonObject["q"]?.jsonPrimitive?.content)
        assertEquals("result", finished.message.tool("call-1").outputText())
        assertEquals(listOf("answer"), finished.message.texts())
        // 第二步发给模型的是带工具结果的同一条助手消息，工具声明来自 AgentRequest
        val second = provider.requests[1]
        assertEquals(finished.message.id, second.messages.last().id)
        assertTrue(second.messages.last().tool("call-1").isExecuted)
        assertEquals(listOf("search"), second.params.tools.map { it.name })
        // 第二步新生成的 part 从工具调用之后开始
        assertEquals(listOf(0, 1), hooks.newPartsFrom)
    }

    @Test
    fun `a tool needing approval holds back the whole batch`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read", parallelRead = true) {
                executed += "read"
                ok()
            },
        )
        provider.stream {
            toolCall("call-2", "read")
            toolCall("call-3", "read")
            toolCall("call-1", "write")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertEquals(ToolApprovalState.Pending(), finished.message.tool("call-1").approvalState)
        assertEquals(ToolApprovalState.Auto, finished.message.tool("call-2").approvalState)
        assertTrue(finished.message.getTools().all { it.startedAt == null })
        assertTrue(executed.isEmpty())
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `switching from full to ask during parallel reads holds later writes without replaying results`() = runTest {
        var ask = false
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("read", parallelRead = true) {
                executed += "read"
                ask = true
                ok()
            },
            tool("write") {
                executed += "approved"
                ok()
            }.copy(
                needsApproval = { ask },
                approvalRevision = "v1",
                executeAuto = {
                    executed += "automatic"
                    ok()
                },
            ),
        )
        val user = UIMessage.user("run")
        val batch = assistant(
            UIMessagePart.Tool("a", "read", "{}"),
            UIMessagePart.Tool("b", "read", "{}"),
            UIMessagePart.Tool("c", "write", "{}"),
            UIMessagePart.Tool("d", "write", "{}"),
        )
        val waiting = runToEnd(request(listOf(user, batch), tools)).finished()
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("c", "d")), waiting.reason)
        assertEquals(listOf("read", "read"), executed)
        assertTrue(waiting.message.tool("a").isExecuted)
        assertTrue(waiting.message.tool("b").isExecuted)
        for (id in listOf("c", "d")) {
            val pending = waiting.message.tool(id)
            assertTrue(pending.isPending)
            assertEquals("v1", pending.approvalRevision)
            assertNull(pending.startedAt)
        }

        ask = false
        val stillWaiting = runToEnd(request(listOf(user, waiting.message), tools)).finished()
        assertEquals(waiting.reason, stillWaiting.reason)
        ask = true
        val approved = stillWaiting.message.withApproval("c", ToolApprovalState.Approved)
            .withApproval("d", ToolApprovalState.Approved)
        provider.stream {
            text("done")
            finish()
        }
        val resumed = runToEnd(request(listOf(user, approved), tools)).finished()
        assertEquals(AgentFinishReason.Completed, resumed.reason)
        assertEquals(listOf("read", "read", "approved", "approved"), executed)
    }

    @Test
    fun `parallel calls recheck policy when their coroutine starts`() = runTest {
        var ask = false
        val tools = listOf(
            tool("first", parallelRead = true) {
                ask = true
                ok()
            },
            tool("second", parallelRead = true).copy(needsApproval = { ask }, approvalRevision = "v2"),
        )
        val batch = assistant(UIMessagePart.Tool("a", "first", "{}"), UIMessagePart.Tool("b", "second", "{}"))
        val result = runToEnd(request(listOf(UIMessage.user("run"), batch), tools)).finished()
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("b")), result.reason)
        assertTrue(result.message.tool("a").isExecuted)
        assertTrue(result.message.tool("b").isPending)
        assertEquals("v2", result.message.tool("b").approvalRevision)
    }

    @Test
    fun `resuming after approval runs every remaining tool in call order`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read") {
                executed += "read"
                ok()
            },
        )
        val user = UIMessage.user("hi")
        provider.stream {
            toolCall("call-1", "write")
            toolCall("call-2", "read")
            finish()
        }
        val waiting = runToEnd(request(messages = listOf(user), tools = tools)).finished().message

        provider.stream {
            text("done")
            finish()
        }
        val approved = waiting.withApproval("call-1", ToolApprovalState.Approved)
        val finished = runToEnd(request(messages = listOf(user, approved), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("write", "read"), executed)
        assertEquals(waiting.id, finished.message.id)
        assertTrue(provider.requests[1].messages.last().getTools().all { it.isExecuted })
    }

    @Test
    fun `calls approved by the review run without waiting for the user`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(tool("shell", needsApproval = true) {
            error("automatic approvals must use the strict executor")
        }.copy(canReview = { true }, executeAuto = {
            executed += "shell"
            ok()
        }))
        val message = assistant(UIMessagePart.Tool("call-1", "shell", "{}"))
        provider.stream {
            text("done")
            finish()
        }

        val events = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), message), tools = tools),
            ReviewingHooks(hooks, ApprovalReview(approved = true, reason = "safe")),
        )

        assertEquals(AgentFinishReason.Completed, events.finished().reason)
        assertEquals(ToolApprovalState.AutoApproved("safe"), events.finished().message.tool("call-1").approvalState)
        assertEquals(listOf("shell"), executed)
        assertEquals(1, events.count { it is AgentEvent.ReviewingApprovals })
    }

    @Test
    fun `calls the review does not approve still wait for the user`() = runTest {
        var executed = false
        val tools = listOf(tool("shell", needsApproval = true) {
            executed = true
            ok()
        }.copy(canReview = { true }))
        val message = assistant(
            UIMessagePart.Tool("call-1", "shell", "{}"),
            UIMessagePart.Tool("call-2", "shell", "{}"),
        )

        val finished = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), message), tools = tools),
            ReviewingHooks(
                hooks,
                ApprovalReview(approved = true, reason = "safe"),
                ApprovalReview(approved = false, reason = "deletes files"),
            ),
        ).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-2")), finished.reason)
        assertEquals(ToolApprovalState.AutoApproved("safe"), finished.message.tool("call-1").approvalState)
        assertEquals(ToolApprovalState.Pending("deletes files"), finished.message.tool("call-2").approvalState)
        assertFalse(executed)
    }

    @Test
    fun `tools requiring user input are never reviewed`() = runTest {
        val tools = listOf(tool("ask_user", needsApproval = true).copy(requiresUserInput = true, canReview = { true }))
        val message = assistant(UIMessagePart.Tool("call-1", "ask_user", "{}"))
        val reviewing = ReviewingHooks(hooks, ApprovalReview(approved = true, reason = "safe"))

        val finished = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), message), tools = tools),
            reviewing,
        ).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertTrue(reviewing.reviewed.isEmpty())
    }

    @Test
    fun `revocation during review or while earlier tools run returns to manual approval`() = runTest {
        for (duringReview in listOf(true, false)) {
            var enabled = true
            val first = tool("first", parallelRead = true) {
                enabled = false
                ok()
            }
            val second = tool("second", needsApproval = true) {
                error("revoked call must not run")
            }.copy(canReview = { enabled }, approvalRevision = "v1")
            val batch = assistant(UIMessagePart.Tool("a", "first", "{}"), UIMessagePart.Tool("b", "second", "{}"))
            val reviewer = object : AgentHooks by hooks {
                override suspend fun reviewApprovals(
                    message: UIMessage,
                    calls: List<UIMessagePart.Tool>
                ): Map<String, ApprovalReview> {
                    if (duringReview) enabled = false
                    return mapOf("b" to ApprovalReview(true))
                }
            }
            val result = runToEnd(
                request(listOf(UIMessage.user("run"), batch), listOf(first, second)),
                reviewer
            ).finished()
            assertEquals(AgentFinishReason.AwaitingApproval(setOf("b")), result.reason)
            assertEquals(!duringReview, result.message.tool("a").isExecuted)
            assertEquals("v1", result.message.tool("b").approvalRevision)
            assertNull(result.message.tool("b").startedAt)
        }
    }

    @Test
    fun `revocation at tool execution waits for manual approval and resumes after user approval`() = runTest {
        var reviewAllowed = true
        val executed = mutableListOf<String>()
        val reviewed = tool("shell", needsApproval = true) {
            executed += "shell"
            ok()
        }.copy(
            approvalRevision = "v1",
            canReview = { reviewAllowed },
            executeAuto = { error("The reviewed call must use its guarded executor") },
            executeReviewed = { _, isReviewAllowed ->
                reviewAllowed = false
                if (!isReviewAllowed()) throw ToolApprovalRequiredException()
                error("The revoked call must wait for the user")
            },
        )
        val next = tool("next") {
            executed += "next"
            ok()
        }
        val tools = listOf(reviewed, next)
        val batch = assistant(UIMessagePart.Tool("a", "shell", "{}"), UIMessagePart.Tool("b", "next", "{}"))
        val user = UIMessage.user("run")
        val reviewer = ReviewingHooks(hooks, ApprovalReview(approved = true, reason = "safe"))

        val waiting = runToEnd(request(listOf(user, batch), tools), reviewer).finished()

        assertEquals(listOf("a"), reviewer.reviewed)
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("a")), waiting.reason)
        val pending = waiting.message.tool("a")
        assertEquals(ToolApprovalState.Pending(), pending.approvalState)
        assertEquals("v1", pending.approvalRevision)
        assertNull(pending.startedAt)
        assertNull(pending.finishedAt)
        assertTrue(pending.output.isEmpty())
        assertTrue(executed.isEmpty())
        assertTrue(provider.requests.isEmpty())

        provider.stream {
            text("done")
            finish()
        }
        val approved = waiting.message.withApproval("a", ToolApprovalState.Approved)
        val resumed = runToEnd(request(listOf(user, approved), tools), reviewer).finished()

        assertEquals(AgentFinishReason.Completed, resumed.reason)
        assertEquals(listOf("shell", "next"), executed)
        assertEquals(listOf("a"), reviewer.reviewed)
    }

    @Test
    fun `persisted model approvals cannot bypass a policy or revision change`() = runTest {
        val call = UIMessagePart.Tool("a", "action", "{}", approvalState = ToolApprovalState.AutoApproved("safe"))
        val definition = tool("action", needsApproval = true) { error("must not run") }
        for (current in listOf(definition, definition.copy(canReview = { true }, approvalRevision = "new"))) {
            val reviewer = ReviewingHooks(hooks, ApprovalReview(true))
            val result = runToEnd(
                request(listOf(UIMessage.user("run"), assistant(call)), listOf(current)),
                reviewer
            ).finished()
            assertEquals(AgentFinishReason.AwaitingApproval(setOf("a")), result.reason)
            assertTrue(reviewer.reviewed.isEmpty())
            assertTrue(result.message.tool("a").isPending)
        }
    }

    @Test
    fun `duplicate ids cannot share model approval`() = runTest {
        val batch = assistant(UIMessagePart.Tool("a", "action", "{}"), UIMessagePart.Tool("a", "action", "{}"))
        val definition = tool("action", needsApproval = true).copy(canReview = { true })
        val reviewer = ReviewingHooks(hooks, ApprovalReview(true))
        val result = runToEnd(request(listOf(UIMessage.user("run"), batch), listOf(definition)), reviewer).finished()
        assertTrue(result.message.getTools().all { it.isPending })
        assertTrue(reviewer.reviewed.isEmpty())
    }

    @Test
    fun `resuming re-checks approval for tools that have not been decided`() = runTest {
        var executed = false
        val tools = listOf(tool("shell", needsApproval = true) {
            executed = true
            ok()
        })
        val message = assistant(UIMessagePart.Tool("call-1", "shell", "{}"))

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertFalse(executed)
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `approval revision survives persistence and a pending resume but stays local`() = runTest {
        val executed = mutableListOf<String>()
        val user = UIMessage.user("run")
        val definition = tool("ext__sample__run", needsApproval = true) {
            executed += "extension"
            ok()
        }.copy(approvalRevision = "installation-a:digest-a")
        val unchanged = definition.copy(name = "ext__sample__same")
        val unbound = definition.copy(name = "ext__sample__unbound")
        val ordinary = tool("ordinary", needsApproval = true) {
            executed += "ordinary"
            ok()
        }
        provider.stream {
            toolCall("changed", definition.name)
            toolCall("same", unchanged.name)
            toolCall("old", definition.name)
            toolCall("unbound", unbound.name)
            toolCall("plain", ordinary.name)
            finish()
        }
        val waiting = runToEnd(
            request(listOf(user), listOf(definition, unchanged, unbound, ordinary))
        ).finished().message
        val restored = Json.decodeFromString<UIMessage>(Json.encodeToString(waiting))
        val replacement = definition.copy(approvalRevision = "installation-b:digest-b")
        val current = listOf(replacement, unchanged, unbound.copy(approvalRevision = null), ordinary)
        val stillWaiting = runToEnd(request(listOf(user, restored), current)).finished().message
        assertEquals(definition.approvalRevision, stillWaiting.tool("changed").approvalRevision)
        assertNull(stillWaiting.tool("plain").approvalRevision)
        assertTrue(executed.isEmpty())

        provider.stream {
            text("done")
            finish()
        }
        val approved = stillWaiting.copy(parts = stillWaiting.getTools().map {
            val revision = if (it.toolCallId == "old") null else it.approvalRevision
            it.copy(approvalState = ToolApprovalState.Approved, approvalRevision = revision)
        })
        val finished = runToEnd(request(listOf(user, approved), current)).finished().message
        assertToolError(finished.tool("changed").outputText(), "stale_tool_approval")
        assertToolError(finished.tool("old").outputText(), "stale_tool_approval")
        assertToolError(finished.tool("unbound").outputText(), "stale_tool_approval")
        assertEquals(listOf("extension", "ordinary"), executed)
        assertEquals(definition.approvalRevision, finished.tool("changed").approvalRevision)
        assertTrue(provider.requests.all { call -> call.params.tools.all { it.approvalRevision == null } })
        assertTrue(provider.requests.last().messages.last().getTools().all { it.approvalRevision == null })
    }

    @Test
    fun `denied and answered tools get outputs without executing`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("ask_user", needsApproval = true) {
                executed += "ask_user"
                ok()
            },
            tool("delete", needsApproval = true) {
                executed += "delete"
                ok()
            },
        )
        val message = assistant(
            UIMessagePart.Tool("call-1", "ask_user", "{}", approvalState = ToolApprovalState.Answered("blue")),
            UIMessagePart.Tool("call-2", "delete", "{}", approvalState = ToolApprovalState.Denied("too risky")),
        )
        provider.stream {
            text("ok")
            finish()
        }

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("blue", finished.message.tool("call-1").outputText())
        assertTrue(finished.message.tool("call-2").outputText().contains("too risky"))
        assertTrue(executed.isEmpty())
        // 没有真正运行的工具不计时
        assertNull(finished.message.tool("call-1").startedAt)
        assertNull(finished.message.tool("call-2").startedAt)
    }

    @Test
    fun `stopping during tool execution keeps results of tools that already ran`() = runTest {
        val secondStarted = CompletableDeferred<Unit>()
        val tools = listOf(
            tool("first") { listOf(UIMessagePart.Text("first done")) },
            tool("second") {
                secondStarted.complete(Unit)
                awaitCancellation()
            },
        )
        provider.stream {
            toolCall("call-1", "first")
            toolCall("call-2", "second")
            finish()
        }

        val events = mutableListOf<AgentEvent>()
        val job = launch { runAgent(request(tools = tools), hooks).toList(events) }
        secondStarted.await()
        job.cancelAndJoin()

        val last = (events.last() as AgentEvent.MessageUpdated).message
        assertEquals("first done", last.tool("call-1").outputText())
        assertNotNull(last.tool("call-1").startedAt)
        assertNotNull(last.tool("call-1").finishedAt)
        assertFalse(last.tool("call-2").isExecuted)
        // 开始执行时就写入了 startedAt，界面能实时计时
        assertNotNull(last.tool("call-2").startedAt)
        assertNull(last.tool("call-2").finishedAt)
    }

    @Test
    fun `parallel reads refill three slots and preserve call order across serial barriers`() = runTest {
        val trace = mutableListOf<String>()
        val read = tool("read", parallelRead = true) { args ->
            val id = args.jsonObject.getValue("id").jsonPrimitive.content
            trace += "start$id"
            delay(if (id == "1") 100L else 10L)
            trace += "end$id"
            listOf(UIMessagePart.Text(id))
        }
        val write = tool("write") {
            trace += "write"
            delay(10)
            trace += "written"
            ok()
        }
        fun call(id: Int, state: ToolApprovalState = ToolApprovalState.Auto) =
            UIMessagePart.Tool("call-$id", "read", """{"id":$id}""", approvalState = state)
        val message = assistant(
            call(1),
            call(2),
            call(3),
            call(4),
            UIMessagePart.Tool("write", "write", "{}"),
            call(5),
            call(6, ToolApprovalState.Approved),
            call(7),
        )
        provider.stream { finish() }

        val events = runToEnd(request(messages = listOf(message), tools = listOf(read, write)))

        assertEquals(
            listOf(
                "start1", "start2", "start3", "end2", "end3", "start4", "end4", "end1",
                "write", "written", "start5", "end5", "start6", "end6", "start7", "end7",
            ),
            trace,
        )
        val results = provider.requests.single().messages.last().getTools()
        assertEquals(message.getTools().map { it.toolCallId }, results.map { it.toolCallId })
        assertEquals(listOf("1", "2", "3", "4", "ok", "5", "6", "7"), results.map { it.outputText() })
        assertTrue(results.all { it.startedAt != null && it.finishedAt != null })
        assertEquals(AgentFinishReason.Completed, events.finished().reason)
    }

    @Test
    fun `stopping parallel reads keeps later results and cancels unfinished reads`() = runTest {
        var cancelled = false
        val slow = tool("slow", parallelRead = true) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        provider.stream {
            toolCall("first", "slow")
            toolCall("second", "fast")
            finish()
        }
        val tools = listOf(slow, tool("fast", parallelRead = true))
        val completed = CompletableDeferred<UIMessage>()
        val job = launch {
            runAgent(request(tools = tools), hooks).collect { event ->
                if (event is AgentEvent.MessageUpdated && event.message.getTools().any { it.isExecuted }) {
                    completed.complete(event.message)
                }
            }
        }
        val message = completed.await()
        job.cancelAndJoin()

        assertTrue(cancelled)
        assertNotNull(message.tool("first").startedAt)
        assertNull(message.tool("first").finishedAt)
        assertFalse(message.tool("first").isExecuted)
        assertEquals("ok", message.tool("second").outputText())
        assertNotNull(message.tool("second").finishedAt)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `cancellation from a parallel tool propagates and stops its siblings`() = runTest {
        var cancelled = false
        val tools = listOf(
            tool("slow", parallelRead = true) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            tool("stop", parallelRead = true) { throw CancellationException("stop") },
        )
        provider.stream {
            toolCall("first", "slow")
            toolCall("second", "stop")
            finish()
        }

        val error = runCatching { runToEnd(request(tools = tools)) }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertTrue(cancelled)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `tool failures are reported to the model and the run continues`() = runTest {
        val tools = listOf(
            tool("broken", parallelRead = true) { args -> throw IllegalStateException("disk full $args") },
            tool("read", parallelRead = true),
        )
        provider.stream {
            toolCall("call-1", "broken", """{"token":"secret"}""")
            toolCall("call-2", "read")
            finish()
        }
        provider.stream {
            text("sorry")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        val output = finished.message.tool("call-1").outputText()
        assertToolError(output, "tool_execution_failed")
        assertFalse(output.contains("IllegalStateException"))
        assertFalse(output.contains("disk full"))
        assertEquals("ok", finished.message.tool("call-2").outputText())
        assertEquals(AgentFinishReason.Completed, finished.reason)
    }

    @Test
    fun `timed out writes are reported without leaking details or replaying`() = runTest {
        var writes = 0
        val write = tool("write") {
            writes++
            throw SocketTimeoutException("secret")
        }
        provider.stream {
            toolCall("write-once", "write")
            finish()
        }
        provider.stream {
            text("checking")
            finish()
        }
        val result = runToEnd(request(tools = listOf(write), retry = RetryPolicy.NETWORK)).finished()
        assertEquals(1, writes)
        assertToolError(result.message.tool("write-once").outputText(), "tool_timeout")
    }

    @Test
    fun `invalid arguments and unknown tools are reported instead of executed`() = runTest {
        var executed = false
        val tools = listOf(tool("search") {
            executed = true
            ok()
        })
        provider.stream {
            toolCall("call-1", "search", """{"token":"secret"""")
            toolCall("call-2", "missing")
            finish()
        }
        provider.stream {
            text("ok")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertToolError(message.tool("call-1").outputText(), "invalid_arguments")
        assertToolError(message.tool("call-2").outputText(), "tool_not_found")
        assertFalse(executed)
    }

    @Test
    fun `a tool returning nothing still counts as executed and does not run again`() = runTest {
        var runs = 0
        val tools = listOf(tool("silent") {
            runs++
            emptyList()
        })
        provider.stream {
            toolCall("call-1", "silent")
            finish()
        }
        provider.stream {
            toolCall("call-2", "silent")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertEquals(2, runs)
        assertTrue(message.getTools().all { it.isExecuted })
    }

    @Test
    fun `pausing after tools ends the run before the next request and a rerun continues`() = runTest {
        val pausing = object : AgentHooks by hooks {
            val asked = mutableListOf<UIMessage>()

            override suspend fun shouldPause(message: UIMessage): Boolean {
                asked += message
                return true
            }
        }
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val paused = runToEnd(request(tools = listOf(tool("search"))), pausing).finished()

        assertEquals(AgentFinishReason.Paused, paused.reason)
        assertTrue(paused.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
        assertTrue(pausing.asked.single().tool("call-1").isExecuted)

        // 接着这条消息再运行：工具已经执行完，不会还没请求模型就再次暂停
        provider.stream {
            text("done")
            finish()
        }
        val finished = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), paused.message), tools = listOf(tool("search"))),
            pausing,
        ).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("done"), finished.message.texts())
        assertEquals(1, pausing.asked.size)
    }

    @Test
    fun `step limit ends the run after the last request's tools are executed`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(tool("search")), maxSteps = 1)).finished()

        assertEquals(AgentFinishReason.StepLimitReached, finished.reason)
        assertTrue(finished.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `finishStep only has to process the parts produced by the current step`() = runTest {
        provider.stream {
            text("checking")
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), suffixHooks).finished().message

        assertEquals(listOf("checking!", "done!"), message.texts())
        // 下一步发给模型的是处理后的内容
        assertEquals(listOf("checking!"), provider.requests[1].messages.last().texts())
    }

    @Test
    fun `preview output is only emitted and never merged back into the step`() = runTest {
        val previewHooks = object : AgentHooks by hooks {
            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) = message.copy(
                parts = message.parts.map { part ->
                    if (part is UIMessagePart.Text) part.copy(text = part.text.uppercase()) else part
                }
            )
        }
        provider.stream {
            emit(StreamChunk.TextStart("text"))
            emit(StreamChunk.TextDelta("text", "hel"))
            emit(StreamChunk.TextDelta("text", "lo"))
            emit(StreamChunk.TextEnd("text"))
            finish()
        }

        val events = runToEnd(hooks = previewHooks)

        val previews = events.filterIsInstance<AgentEvent.MessageUpdated>().dropLast(1).map { it.message.texts() }
        assertTrue(listOf("HEL") in previews)
        assertTrue(listOf("HELLO") in previews)
        // 这一步结束时拿到的是原始内容，预览时的改动不会混进去
        assertEquals(listOf("hello"), events.finished().message.texts())
    }

    @Test
    fun `usage accumulates across steps while context tokens follow the last request`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            usage(100, 10)
            finish()
        }
        provider.stream {
            text("answer")
            usage(150, 20)
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search")))).finished().message

        assertEquals(250, message.usage?.promptTokens)
        assertEquals(30, message.usage?.completionTokens)
        assertEquals(TokenUsage(promptTokens = 150, completionTokens = 20, totalTokens = 170), message.lastUsage)
        assertEquals(2, message.stepCount)
        assertNotNull(message.generationTimeMs)
    }

    @Test
    fun `stream retry starts the step over and keeps the message id`() = runTest {
        provider.stream {
            text("partial")
            throw IOException("connection reset")
        }
        provider.stream {
            text("full")
            finish()
        }

        val events = runToEnd(request(retry = RetryPolicy.NETWORK))

        val retrying = events.filterIsInstance<AgentEvent.Retrying>().single()
        assertEquals(1, retrying.attempt.retry)
        assertEquals(3, retrying.attempt.maxRetries)
        val finished = events.finished()
        assertEquals(listOf("full"), finished.message.texts())
        assertEquals(setOf(finished.message.id), events.messageIds())
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `failures in the collector are not retried as network errors`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val error = runCatching {
            runAgent(request(retry = RetryPolicy.NETWORK), hooks).collect { event ->
                if (event is AgentEvent.MessageUpdated) throw IOException("ui failed")
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("ui failed", error?.message)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `errors other than network failures are not retried`() = runTest {
        provider.stream { throw IllegalArgumentException("bad request") }

        val error = runCatching { runToEnd(request(retry = RetryPolicy.NETWORK)) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `non-streaming steps merge into the same message`() = runTest {
        provider.result(
            assistant(UIMessagePart.Text("let me search"), UIMessagePart.Tool("call-1", "search", "{}")),
            usage = TokenUsage(promptTokens = 10, completionTokens = 2),
        )
        provider.result(
            UIMessage.assistant("answer"),
            usage = TokenUsage(promptTokens = 20, completionTokens = 3),
        )

        val events = runToEnd(request(tools = listOf(tool("search")), stream = false))

        val finished = events.finished()
        val message = finished.message
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertTrue(message.tool("call-1").isExecuted)
        assertEquals(listOf("let me search", "answer"), message.texts())
        assertEquals(30, message.usage?.promptTokens)
        assertEquals(TokenUsage(promptTokens = 20, completionTokens = 3), message.lastUsage)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `non-streaming text after a step that ended with text is still transformed`() = runTest {
        provider.result(assistant(UIMessagePart.Tool("call-1", "search", "{}"), UIMessagePart.Text("before")))
        provider.result(UIMessage.assistant("after"))

        val message = runToEnd(request(tools = listOf(tool("search")), stream = false), suffixHooks)
            .finished().message

        assertEquals(listOf("before!", "after!"), message.texts())
    }

    @Test
    fun `pending parts start a new turn and go out with the first request`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text("seen")
            finish()
        }

        val events = runToEnd(hooks = noticeHooks)

        val message = events.finished().message
        assertEquals(notice("a"), message.parts.first())
        assertEquals(listOf("seen"), message.texts())
        assertEquals(model.id, message.modelId)
        assertEquals(notice("a"), provider.requests.single().messages.last().parts.single())
        // 追加的 part 不算这一步生成的
        assertEquals(listOf(1), hooks.newPartsFrom)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `pending parts are appended after executed tools`() = runTest {
        val noticeHooks = PendingHooks(hooks, emptyList(), listOf(notice("a")))
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), noticeHooks).finished().message

        assertEquals(
            listOf(UIMessagePart.Tool::class, UIMessagePart.Notice::class, UIMessagePart.Text::class),
            message.parts.map { it::class },
        )
        assertEquals(notice("a"), provider.requests[1].messages.last().parts.last())
    }

    @Test
    fun `a message ending with a notice is answered as a new turn`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("b")))
        provider.stream {
            text("handled")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(notice("a")))),
            noticeHooks,
        ).finished().message

        assertEquals(listOf(notice("a"), notice("b")), message.parts.take(2))
        assertEquals(listOf("handled"), message.texts())
        assertEquals(model.id, message.modelId)
    }

    @Test
    fun `continuing a reply does not ask for pending parts`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text(" more", id = "more")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(UIMessagePart.Text("partial")))),
            noticeHooks,
        ).finished().message

        assertEquals(0, noticeHooks.calls)
        assertTrue(message.parts.none { it is UIMessagePart.Notice })
    }
}

/** 按调用顺序依次返回预设的响应，并记录每次请求 */
private class FakeProvider : Provider<ProviderSetting> {
    data class Request(val messages: List<UIMessage>, val params: TextGenerationParams)

    val requests = mutableListOf<Request>()
    private val streams = ArrayDeque<suspend FlowCollector<StreamChunk>.() -> Unit>()
    private val results = ArrayDeque<TextGenerationResult>()

    fun stream(block: suspend FlowCollector<StreamChunk>.() -> Unit) {
        streams += block
    }

    fun result(message: UIMessage, usage: TokenUsage? = null) {
        results += TextGenerationResult(id = "result", model = "test-model", message = message, usage = usage)
    }

    override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()

    override suspend fun generateText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        requests += Request(messages, params)
        return results.removeFirst()
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> {
        requests += Request(messages, params)
        val block = streams.removeFirst()
        return flow { block() }
    }
}

private class RecordingHooks(private val model: Model) : AgentHooks {
    val prepared = mutableListOf<List<UIMessage>>()
    val newPartsFrom = mutableListOf<Int>()

    override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
        prepared += messages
        return StepRequest(messages, TextGenerationParams(model = model))
    }

    override suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage {
        this.newPartsFrom += newPartsFrom
        return message
    }
}

/** 按送审顺序返回预设的审核结果，并记录送审的调用 */
private class ReviewingHooks(
    delegate: AgentHooks,
    private vararg val reviews: ApprovalReview,
) : AgentHooks by delegate {
    val reviewed = mutableListOf<String>()

    override suspend fun reviewApprovals(
        message: UIMessage,
        calls: List<UIMessagePart.Tool>,
    ): Map<String, ApprovalReview> {
        reviewed += calls.map { it.toolCallId }
        return calls.map { it.toolCallId }.zip(reviews).toMap()
    }
}

/** 依次返回预设的 pending parts，用完后返回空 */
private class PendingHooks(
    delegate: AgentHooks,
    vararg batches: List<UIMessagePart>,
) : AgentHooks by delegate {
    private val batches = ArrayDeque(batches.toList())
    var calls = 0

    override suspend fun pendingParts(): List<UIMessagePart> {
        calls++
        return batches.removeFirstOrNull().orEmpty()
    }
}

private fun notice(name: String) = UIMessagePart.Notice(title = name, text = "<notice>$name</notice>")

private suspend fun FlowCollector<StreamChunk>.text(text: String, id: String = "text") {
    emit(StreamChunk.TextStart(id))
    emit(StreamChunk.TextDelta(id, text))
    emit(StreamChunk.TextEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.toolCall(id: String, name: String, input: String = "{}") {
    emit(StreamChunk.ToolCallStart(id, name))
    emit(StreamChunk.ToolCallDelta(id, inputDelta = input))
    emit(StreamChunk.ToolCallEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.usage(prompt: Int, completion: Int) {
    emit(StreamChunk.Usage(TokenUsage(promptTokens = prompt, completionTokens = completion)))
}

private suspend fun FlowCollector<StreamChunk>.finish() {
    emit(StreamChunk.Finish(finishReason = "stop"))
}

private fun tool(
    name: String,
    needsApproval: Boolean = false,
    parallelRead: Boolean = false,
    execute: suspend (JsonElement) -> List<UIMessagePart> = { ok() },
) = Tool(
    name = name,
    description = name,
    needsApproval = { needsApproval },
    parallelRead = parallelRead,
    execute = execute,
)

private fun assertToolError(output: String, code: String) {
    val result = Json.parseToJsonElement(output).jsonObject
    assertEquals(setOf("error", "code"), result.keys)
    assertEquals(code, result.getValue("code").jsonPrimitive.content)
    val error = result.getValue("error").jsonPrimitive
    assertTrue(error.isString && error.content.isNotBlank() && error.content.length < 160)
    assertFalse(output.contains("secret"))
}

private fun ok() = listOf(UIMessagePart.Text("ok"))

private fun assistant(vararg parts: UIMessagePart) = UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList())

private fun UIMessage.tool(id: String) = getTools().single { it.toolCallId == id }

private fun UIMessage.texts() = parts.filterIsInstance<UIMessagePart.Text>().map { it.text }

private fun UIMessage.withApproval(id: String, state: ToolApprovalState) = copy(
    parts = parts.map { part ->
        if (part is UIMessagePart.Tool && part.toolCallId == id) part.copy(approvalState = state) else part
    }
)

private fun UIMessagePart.Tool.outputText() =
    output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

private fun List<AgentEvent>.finished() = last() as AgentEvent.Finished

private fun List<AgentEvent>.messageIds() =
    filterIsInstance<AgentEvent.MessageUpdated>().map { it.message.id }.toSet()
