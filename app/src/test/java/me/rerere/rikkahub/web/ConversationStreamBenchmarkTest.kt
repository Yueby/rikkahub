package me.rerere.rikkahub.web

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.web.dto.ConversationNodeUpdateEvent
import me.rerere.rikkahub.web.dto.toDto
import me.rerere.rikkahub.web.routes.diffTo
import me.rerere.rikkahub.web.routes.encodeConversationStreamEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.uuid.Uuid

class ConversationStreamBenchmarkTest {
    private val fixedCreatedAt = LocalDateTime(2026, 1, 1, 12, 0, 0)
    private val fixedCreateInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun `benchmark 200 streaming chunks on 50-node conversation reduces SSE bytes by at least 80 percent`() = runTest {
        val assistantId = Uuid.random()
        val nodes = (0 until 50).map { index ->
            val role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
            val text = if (index == 49) "" else "Historical message #$index " + "content ".repeat(20)
            MessageNode(
                id = Uuid.random(),
                messages = listOf(
                    UIMessage(
                        id = Uuid.random(),
                        role = role,
                        parts = listOf(UIMessagePart.Text(text)),
                        createdAt = fixedCreatedAt,
                    )
                ),
                selectIndex = 0,
            )
        }
        val base = Conversation(
            id = Uuid.random(),
            assistantId = assistantId,
            title = "Long benchmark conversation",
            messageNodes = nodes,
            createAt = fixedCreateInstant,
            updateAt = fixedCreateInstant,
        )

        val lastNode = base.messageNodes.last()
        val lastMessage = lastNode.messages.first()
        val chunkCount = 200
        val chunks = buildList(chunkCount + 1) {
            add(base)
            var current = base
            val builder = StringBuilder()
            for (i in 1..chunkCount) {
                builder.append("Streaming response token #$i. ")
                current = current.upsertMessage(
                    lastNode.id,
                    lastMessage.copy(parts = listOf(UIMessagePart.Text(builder.toString()))),
                ).copy(updateAt = fixedCreateInstant.plusMillis(i * 60L))
                add(current)
            }
        }

        // Baseline: full Conversation.toDto + ConversationNodeUpdateEvent per chunk
        var baselineBytes = 0L
        var baselineNodeDtoAllocations = 0
        val baselineStartNs = System.nanoTime()
        for (i in 1..chunkCount) {
            val dto = chunks[i].toDto(isGenerating = true)
            baselineNodeDtoAllocations += dto.messages.size
            val json = JsonInstant.encodeToString(
                ConversationNodeUpdateEvent(
                    seq = i.toLong() + 1L,
                    conversationId = dto.id,
                    nodeId = dto.messages.last().id,
                    nodeIndex = dto.messages.lastIndex,
                    node = dto.messages.last(),
                    updateAt = dto.updateAt,
                    isGenerating = true,
                    serverTime = i * 60L,
                )
            )
            baselineBytes += json.toByteArray().size
        }
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0

        // Optimized: domain diff + part_delta (with 0ms sample window so all 200 chunks are compared 1:1)
        var optimizedConversationDtoCalls = 0
        var optimizedNodeDtoCalls = 0
        val diffStartNs = System.nanoTime()
        for (i in 1..chunkCount) {
            chunks[i - 1].diffTo(chunks[i])
        }
        val diffElapsedMs = (System.nanoTime() - diffStartNs) / 1_000_000.0

        val streamEvents = encodeConversationStreamEvents(
            conversationFlow = flow {
                for ((index, state) in chunks.withIndex()) {
                    if (index > 0) delay(60)
                    emit(state)
                }
            },
            isGeneratingFlow = flowOf(true),
            errorsFlow = emptyFlow(),
            sampleWindowMs = 50L,
            nowMs = { testScheduler.currentTime },
            conversationToDto = { conv, generating ->
                optimizedConversationDtoCalls += 1
                conv.toDto(generating)
            },
            nodeToDto = { node ->
                optimizedNodeDtoCalls += 1
                node.toDto()
            },
        ).toList()

        val deltaEvents = streamEvents.drop(1)
        assertEquals(chunkCount, deltaEvents.size)
        assertTrue(deltaEvents.all { it.event == "part_delta" })

        val optimizedBytes = deltaEvents.sumOf { it.data.toByteArray().size.toLong() }
        val reductionRatio = 1.0 - (optimizedBytes.toDouble() / baselineBytes.toDouble())

        println(
            "SSE Benchmark (50 nodes, $chunkCount chunks): " +
                "baselineBytes=$baselineBytes, optimizedBytes=$optimizedBytes, " +
                "reduction=${"%.2f".format(reductionRatio * 100)}%, " +
                "baselineTimeMs=${"%.2f".format(baselineElapsedMs)}, " +
                "domainDiffTimeMs=${"%.2f".format(diffElapsedMs)}, " +
                "baselineNodeDtos=$baselineNodeDtoAllocations, " +
                "optimizedNodeDtos=$optimizedNodeDtoCalls"
        )

        assertTrue(
            "Expected >= 80% byte reduction, got ${"%.2f".format(reductionRatio * 100)}% " +
                "(baseline=$baselineBytes, optimized=$optimizedBytes)",
            reductionRatio >= 0.80,
        )
        assertEquals(1, optimizedConversationDtoCalls)
        assertEquals(0, optimizedNodeDtoCalls)
    }
}
