package me.rerere.rikkahub.web

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.web.dto.ConversationNodeUpdateEvent
import me.rerere.rikkahub.web.dto.ConversationPartDeltaEvent
import me.rerere.rikkahub.web.dto.ConversationSnapshotEvent
import me.rerere.rikkahub.web.dto.ErrorEvent
import me.rerere.rikkahub.web.dto.toDto
import me.rerere.rikkahub.web.routes.ConversationDiff
import me.rerere.rikkahub.web.routes.EncodedSseEvent
import me.rerere.rikkahub.web.routes.diffTo
import me.rerere.rikkahub.web.routes.encodeConversationStreamEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.uuid.Uuid
import kotlin.time.Instant as KotlinInstant

class ConversationDiffTest {
    private val fixedCreatedAt = LocalDateTime(2026, 1, 1, 12, 0, 0)
    private val fixedReasoningCreatedAt = KotlinInstant.fromEpochMilliseconds(1_750_000_000_000L)
    private val fixedCreateInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    private fun buildConversation(nodeCount: Int = 50): Conversation {
        val assistantId = Uuid.random()
        val nodes = (0 until nodeCount).map { index ->
            val role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
            val parts = if (index == nodeCount - 1) {
                listOf(
                    UIMessagePart.Reasoning(
                        reasoning = "Thinking",
                        createdAt = fixedReasoningCreatedAt,
                        finishedAt = null,
                    ),
                    UIMessagePart.Text("Hello"),
                )
            } else {
                listOf(UIMessagePart.Text("Message $index content ".repeat(10)))
            }
            MessageNode(
                id = Uuid.random(),
                messages = listOf(
                    UIMessage(
                        id = Uuid.random(),
                        role = role,
                        parts = parts,
                        createdAt = fixedCreatedAt,
                    )
                ),
                selectIndex = 0,
            )
        }
        return Conversation(
            id = Uuid.random(),
            assistantId = assistantId,
            title = "Test conversation",
            messageNodes = nodes,
            createAt = fixedCreateInstant,
            updateAt = fixedCreateInstant,
        )
    }

    @Test
    fun `extracts text part delta while preserving reference identity of unchanged nodes`() {
        val base = buildConversation(nodeCount = 50)
        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()
        val updatedMessage = lastMessage.copy(
            parts = listOf(
                lastMessage.parts[0],
                UIMessagePart.Text("Hello world"),
            )
        )
        val next = base.upsertMessage(lastNode.id, updatedMessage)
            .copy(updateAt = fixedCreateInstant.plusMillis(100))

        // Verify unchanged nodes keep exact reference identity
        for (i in 0 until 49) {
            assertTrue(base.messageNodes[i] === next.messageNodes[i])
        }

        val diff = base.diffTo(next)
        assertTrue(diff is ConversationDiff.PartDelta)
        diff as ConversationDiff.PartDelta
        assertEquals(lastNode.id.toString(), diff.nodeId)
        assertEquals(49, diff.nodeIndex)
        assertEquals(lastMessage.id.toString(), diff.messageId)
        assertEquals(1, diff.partIndex)
        assertEquals("text", diff.partType)
        assertEquals(" world", diff.delta)
    }

    @Test
    fun `extracts reasoning part delta for append-only reasoning updates`() {
        val base = buildConversation(nodeCount = 4)
        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()
        val prevReasoning = lastMessage.parts[0] as UIMessagePart.Reasoning
        val updatedMessage = lastMessage.copy(
            parts = listOf(
                prevReasoning.copy(reasoning = prevReasoning.reasoning + " more deeply"),
                lastMessage.parts[1],
            )
        )
        val next = base.upsertMessage(lastNode.id, updatedMessage)

        val diff = base.diffTo(next)
        assertTrue(diff is ConversationDiff.PartDelta)
        diff as ConversationDiff.PartDelta
        assertEquals(0, diff.partIndex)
        assertEquals("reasoning", diff.partType)
        assertEquals(" more deeply", diff.delta)
    }

    @Test
    fun `falls back to node_update when prefix is edited or reasoning finishes`() {
        val base = buildConversation(nodeCount = 4)
        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()

        // Prefix mutated
        val editedPrefix = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(parts = listOf(lastMessage.parts[0], UIMessagePart.Text("Hi world"))),
        )
        assertTrue(base.diffTo(editedPrefix) is ConversationDiff.NodeUpdate)

        // Reasoning finishedAt set
        val prevReasoning = lastMessage.parts[0] as UIMessagePart.Reasoning
        val finishedReasoning = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(
                parts = listOf(
                    prevReasoning.copy(finishedAt = fixedReasoningCreatedAt),
                    lastMessage.parts[1],
                )
            ),
        )
        assertTrue(base.diffTo(finishedReasoning) is ConversationDiff.NodeUpdate)

        // Part metadata changed
        val metadataChanged = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(
                parts = listOf(
                    lastMessage.parts[0],
                    UIMessagePart.Text("Hello world", metadata = JsonObject(mapOf("k" to JsonPrimitive("v")))),
                )
            ),
        )
        assertTrue(base.diffTo(metadataChanged) is ConversationDiff.NodeUpdate)
    }

    @Test
    fun `falls back to node_update for tool, image, notice, added part, usage, finishedAt, and selectIndex`() {
        val base = buildConversation(nodeCount = 4)
        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()

        // Added part (ToolPart)
        val withTool = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(
                parts = lastMessage.parts + UIMessagePart.Tool(
                    toolCallId = "call-1",
                    toolName = "search",
                    input = "{\"q\":\"a\"}",
                    approvalState = ToolApprovalState.Auto,
                )
            ),
        )
        assertTrue(base.diffTo(withTool) is ConversationDiff.NodeUpdate)

        // Updated ToolPart
        val toolMsg = withTool.messageNodes.last().messages.first()
        val toolPart = toolMsg.parts.last() as UIMessagePart.Tool
        val updatedTool = withTool.upsertMessage(
            lastNode.id,
            toolMsg.copy(parts = toolMsg.parts.dropLast(1) + toolPart.copy(input = "{\"q\":\"ab\"}")),
        )
        assertTrue(withTool.diffTo(updatedTool) is ConversationDiff.NodeUpdate)

        // Updated ImagePart
        val withImage = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(parts = lastMessage.parts + UIMessagePart.Image("file:///a.png")),
        )
        val imageMsg = withImage.messageNodes.last().messages.first()
        val updatedImage = withImage.upsertMessage(
            lastNode.id,
            imageMsg.copy(parts = imageMsg.parts.dropLast(1) + UIMessagePart.Image("file:///a.png?v=2")),
        )
        assertTrue(withImage.diffTo(updatedImage) is ConversationDiff.NodeUpdate)

        // Updated NoticePart
        val withNotice = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(parts = lastMessage.parts + UIMessagePart.Notice("Title", "Body")),
        )
        val noticeMsg = withNotice.messageNodes.last().messages.first()
        val updatedNotice = withNotice.upsertMessage(
            lastNode.id,
            noticeMsg.copy(parts = noticeMsg.parts.dropLast(1) + UIMessagePart.Notice("Title", "Body2")),
        )
        assertTrue(withNotice.diffTo(updatedNotice) is ConversationDiff.NodeUpdate)

        // Usage and finishedAt updated
        val finished = base.upsertMessage(
            lastNode.id,
            lastMessage.copy(
                finishedAt = fixedCreatedAt,
                usage = TokenUsage(promptTokens = 10, completionTokens = 20),
            ),
        )
        assertTrue(base.diffTo(finished) is ConversationDiff.NodeUpdate)

        // selectIndex changed
        val branchMessage = lastMessage.copy(id = Uuid.random(), parts = listOf(UIMessagePart.Text("Branch 2")))
        val withBranch = base.upsertMessage(lastNode.id, branchMessage)
        val switchedBranch = withBranch.copy(
            messageNodes = withBranch.messageNodes.dropLast(1) +
                withBranch.messageNodes.last().copy(selectIndex = 0)
        )
        assertTrue(withBranch.diffTo(switchedBranch) is ConversationDiff.NodeUpdate)
    }

    @Test
    fun `falls back to snapshot for conversation metadata or multi-node changes`() {
        val base = buildConversation(nodeCount = 4)

        // Metadata change
        assertEquals(ConversationDiff.Snapshot, base.diffTo(base.copy(title = "Renamed")))
        assertEquals(ConversationDiff.Snapshot, base.diffTo(base.copy(isPinned = true)))

        // Multi-node change
        val node0 = base.messageNodes[0]
        val node3 = base.messageNodes[3]
        val multiChanged = base
            .upsertMessage(node0.id, node0.messages.first().copy(parts = listOf(UIMessagePart.Text("Changed 0"))))
            .upsertMessage(node3.id, node3.messages.first().copy(parts = listOf(UIMessagePart.Text("Changed 3"))))
        assertEquals(ConversationDiff.Snapshot, base.diffTo(multiChanged))

        // Node deletion
        val deleted = base.copy(messageNodes = base.messageNodes.dropLast(1))
        assertEquals(ConversationDiff.Snapshot, base.diffTo(deleted))
    }

    @Test
    fun `coalesces active part deltas within 50ms window and flushes immediately on completion, error, or non-delta`() =
        runTest {
            val base = buildConversation(nodeCount = 4)
            val lastNode = base.messageNodes.last()
            val lastMessage = lastNode.messages.first()

            fun withText(text: String, offsetMs: Long): Conversation {
                return base.upsertMessage(
                    lastNode.id,
                    lastMessage.copy(parts = listOf(lastMessage.parts[0], UIMessagePart.Text(text))),
                ).copy(updateAt = fixedCreateInstant.plusMillis(offsetMs))
            }

            val convFlow = MutableStateFlow(base)
            val generatingFlow = MutableStateFlow(true)
            val errorFlow = MutableSharedFlow<List<String>>(extraBufferCapacity = 4)
            val emitted = mutableListOf<EncodedSseEvent>()

            val collectJob = launch {
                encodeConversationStreamEvents(
                    conversationFlow = convFlow,
                    isGeneratingFlow = generatingFlow,
                    errorsFlow = errorFlow,
                    sampleWindowMs = 50L,
                    nowMs = { testScheduler.currentTime },
                ).collect { emitted.add(it) }
            }

            // Initial snapshot at t=0
            runCurrent()
            assertEquals(1, emitted.size)
            assertEquals("snapshot", emitted[0].event)

            // Rapid deltas at t=10, t=20, t=30 should coalesce until t=50
            advanceTimeBy(10)
            convFlow.value = withText("Hello A", 10)
            runCurrent()
            advanceTimeBy(10)
            convFlow.value = withText("Hello AB", 20)
            runCurrent()
            advanceTimeBy(10)
            convFlow.value = withText("Hello ABC", 30)
            runCurrent()
            assertEquals(1, emitted.size)

            // At t=50 window expires -> single coalesced part_delta(" ABC")
            advanceTimeBy(20)
            runCurrent()
            assertEquals(2, emitted.size)
            assertEquals("part_delta", emitted[1].event)
            val delta1 = JsonInstant.decodeFromString<ConversationPartDeltaEvent>(emitted[1].data)
            assertEquals(2L, delta1.seq)
            assertEquals(" ABC", delta1.delta)

            // Delta at t=60 buffered, then error at t=65 flushes delta immediately before error
            advanceTimeBy(10)
            convFlow.value = withText("Hello ABCD", 60)
            runCurrent()
            assertEquals(2, emitted.size)

            advanceTimeBy(5)
            errorFlow.tryEmit(listOf("Network hiccup"))
            runCurrent()
            assertEquals(4, emitted.size)
            assertEquals("part_delta", emitted[2].event)
            assertEquals("D", JsonInstant.decodeFromString<ConversationPartDeltaEvent>(emitted[2].data).delta)
            assertEquals("error", emitted[3].event)
            assertEquals("Network hiccup", JsonInstant.decodeFromString<ErrorEvent>(emitted[3].data).message)

            // Delta at t=75 buffered, then non-delta (finishedAt + isGenerating=false) at t=80 flushes immediately
            advanceTimeBy(10)
            convFlow.value = withText("Hello ABCDE", 75)
            runCurrent()
            assertEquals(4, emitted.size)

            advanceTimeBy(5)
            convFlow.value = base.upsertMessage(
                lastNode.id,
                lastMessage.copy(
                    parts = listOf(lastMessage.parts[0], UIMessagePart.Text("Hello ABCDE!")),
                    finishedAt = fixedCreatedAt,
                ),
            ).copy(updateAt = fixedCreateInstant.plusMillis(80))
            generatingFlow.value = false
            runCurrent()

            assertEquals(5, emitted.size)
            assertEquals("node_update", emitted[4].event)
            val nodeUpdate = JsonInstant.decodeFromString<ConversationNodeUpdateEvent>(emitted[4].data)
            assertEquals(false, nodeUpdate.isGenerating)
            assertEquals(
                "Hello ABCDE!",
                (nodeUpdate.node.messages.first().parts[1] as UIMessagePart.Text).text,
            )

            collectJob.cancel()
        }

    @Test
    fun `regression test ensures streaming chunks do not convert unchanged nodes to DTOs`() = runTest {
        val base = buildConversation(nodeCount = 50)
        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()

        var conversationToDtoCalls = 0
        var nodeToDtoCalls = 0

        val conversationStream = flow {
            var current = base
            emit(current)
            val textBuilder = StringBuilder("Hello")
            for (chunk in 1..20) {
                delay(60)
                textBuilder.append(" token$chunk")
                current = current.upsertMessage(
                    lastNode.id,
                    lastMessage.copy(parts = listOf(lastMessage.parts[0], UIMessagePart.Text(textBuilder.toString()))),
                ).copy(updateAt = fixedCreateInstant.plusMillis(chunk * 60L))
                emit(current)
            }
        }

        val events = encodeConversationStreamEvents(
            conversationFlow = conversationStream,
            isGeneratingFlow = flowOf(true),
            errorsFlow = emptyFlow(),
            sampleWindowMs = 50L,
            nowMs = { testScheduler.currentTime },
            conversationToDto = { conv, generating ->
                conversationToDtoCalls += 1
                conv.toDto(generating)
            },
            nodeToDto = { node ->
                nodeToDtoCalls += 1
                node.toDto()
            },
        ).toList()

        assertEquals(21, events.size)
        assertEquals("snapshot", events.first().event)
        assertTrue(events.drop(1).all { it.event == "part_delta" })
        // Only the initial snapshot converts the full ConversationDto; streaming chunks allocate 0 node DTOs.
        assertEquals(1, conversationToDtoCalls)
        assertEquals(0, nodeToDtoCalls)
        assertEquals(1L, JsonInstant.decodeFromString<ConversationSnapshotEvent>(events.first().data).seq)
    }
}
