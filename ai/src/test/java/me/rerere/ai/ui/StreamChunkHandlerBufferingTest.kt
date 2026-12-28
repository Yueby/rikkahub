package me.rerere.ai.ui

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.time.Clock

class StreamChunkHandlerBufferingTest {
    private val model = Model(modelId = "test-model")

    @Test
    fun `buffered ingest and snapshot matches per-chunk handle across all delta types`() {
        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)
        val chunks = listOf(
            StreamChunk.ReasoningStart("r1"),
            StreamChunk.ReasoningDelta("r1", "step 1, "),
            StreamChunk.ReasoningDelta("r1", "step 2"),
            StreamChunk.ReasoningEnd("r1", metadata = buildJsonObject { put("sig", "abc") }),
            StreamChunk.TextStart("t1"),
            StreamChunk.TextDelta("t1", "Hello "),
            StreamChunk.TextStart("t2"),
            StreamChunk.TextDelta("t2", "interleaved"),
            StreamChunk.TextDelta("t1", "world!"),
            StreamChunk.TextEnd("t2"),
            StreamChunk.TextEnd("t1"),
            StreamChunk.ToolCallStart("call-1", "sea"),
            StreamChunk.ToolCallDelta("call-1", toolNameDelta = "rch", inputDelta = "{\"q\":"),
            StreamChunk.ToolCallDelta("call-1", inputDelta = "\"kotlin\"}"),
            StreamChunk.ToolCallEnd("call-1"),
            StreamChunk.ImageStart("img-1", "image/png"),
            StreamChunk.ImageDelta("img-1", "AAAA"),
            StreamChunk.ImageDelta("img-1", "BBBB"),
            StreamChunk.ImageEnd("img-1"),
            StreamChunk.Usage(TokenUsage(promptTokens = 12, completionTokens = 34)),
            StreamChunk.Finish("stop"),
        )

        val handleHandler = StreamChunkHandler(model)
        var handleMessages = listOf(base)
        for (chunk in chunks) {
            handleMessages = handleHandler.handle(handleMessages, chunk)
        }
        val expected = handleMessages.single()

        val ingestHandler = StreamChunkHandler(model)
        for (chunk in chunks) {
            ingestHandler.ingest(base, chunk)
        }
        val actual = ingestHandler.snapshot()

        assertEquals(expected.parts.size, actual.parts.size)
        expected.parts.zip(actual.parts).forEach { (exp, act) ->
            when {
                exp is UIMessagePart.Reasoning && act is UIMessagePart.Reasoning -> {
                    assertEquals(exp.reasoning, act.reasoning)
                    assertEquals(exp.metadata, act.metadata)
                    assertEquals(exp.reasoningType, act.reasoningType)
                    assertEquals(exp.finishedAt != null, act.finishedAt != null)
                }

                else -> assertEquals(exp, act)
            }
        }
        assertEquals(expected.usage, actual.usage)
        assertEquals(expected.annotations, actual.annotations)
        assertEquals(expected.modelId, actual.modelId)
        assertEquals(expected.finishedAt != null, actual.finishedAt != null)
    }

    @Test
    fun `resetAttempt clears all StringBuilder buffers without duplicating text`() {
        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)
        val handler = StreamChunkHandler(model)

        handler.ingest(base, StreamChunk.ReasoningStart("r1"))
        handler.ingest(base, StreamChunk.ReasoningDelta("r1", "stale-reasoning"))
        handler.ingest(base, StreamChunk.TextStart("t1"))
        handler.ingest(base, StreamChunk.TextDelta("t1", "stale-text"))
        handler.ingest(base, StreamChunk.ToolCallStart("c1", "old_tool"))
        handler.ingest(base, StreamChunk.ToolCallDelta("c1", inputDelta = "{\"old\":1}"))
        handler.ingest(base, StreamChunk.ImageStart("i1", "image/png"))
        handler.ingest(base, StreamChunk.ImageDelta("i1", "STALE"))

        handler.ingest(base, StreamChunk.ResetAttempt)
        assertTrue(handler.snapshot().parts.isEmpty())

        handler.ingest(base, StreamChunk.ReasoningStart("r1"))
        handler.ingest(base, StreamChunk.ReasoningDelta("r1", "fresh-reasoning"))
        handler.ingest(base, StreamChunk.ReasoningEnd("r1"))
        handler.ingest(base, StreamChunk.TextStart("t1"))
        handler.ingest(base, StreamChunk.TextDelta("t1", "fresh-text"))
        handler.ingest(base, StreamChunk.TextEnd("t1"))
        handler.ingest(base, StreamChunk.ToolCallStart("c1", "new_tool"))
        handler.ingest(base, StreamChunk.ToolCallDelta("c1", inputDelta = "{\"new\":2}"))
        handler.ingest(base, StreamChunk.ToolCallEnd("c1"))
        handler.ingest(base, StreamChunk.ImageStart("i1", "image/png"))
        handler.ingest(base, StreamChunk.ImageDelta("i1", "FRESH"))
        handler.ingest(base, StreamChunk.ImageEnd("i1"))
        handler.ingest(base, StreamChunk.Finish("stop"))

        val finalMessage = handler.snapshot()
        assertEquals(4, finalMessage.parts.size)
        assertEquals("fresh-reasoning", (finalMessage.parts[0] as UIMessagePart.Reasoning).reasoning)
        assertEquals("fresh-text", (finalMessage.parts[1] as UIMessagePart.Text).text)
        val tool = finalMessage.parts[2] as UIMessagePart.Tool
        assertEquals("new_tool", tool.toolName)
        assertEquals("{\"new\":2}", tool.input)
        assertEquals("data:image/png;base64,FRESH", (finalMessage.parts[3] as UIMessagePart.Image).url)
    }

    @Test
    fun `finish clears internal buffers so handler does not leak prior stream state`() {
        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)
        val handler = StreamChunkHandler(model)

        handler.ingest(base, StreamChunk.TextStart("t1"))
        handler.ingest(base, StreamChunk.TextDelta("t1", "first-stream"))
        handler.ingest(base, StreamChunk.Finish("stop"))
        assertEquals("first-stream", handler.snapshot().toText())

        // Reset via Finish means a fresh base starts cleanly without carrying old buffers
        val secondBase = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)
        handler.ingest(secondBase, StreamChunk.TextStart("t1"))
        handler.ingest(secondBase, StreamChunk.TextDelta("t1", "second-stream"))
        handler.ingest(secondBase, StreamChunk.Finish("stop"))
        assertEquals("second-stream", handler.snapshot().toText())
    }

    @Test
    fun `benchmark 2000 text and reasoning chunks reduces time and allocations by at least 80 percent`() {
        val reasoningChunks = List(1_000) { i ->
            StreamChunk.ReasoningDelta("r1", "reasoning-token-${i.toString().padStart(4, '0')} ")
        }
        val textChunks = List(1_000) { i ->
            StreamChunk.TextDelta("t1", "response-token-${i.toString().padStart(4, '0')} ")
        }
        val allChunks = buildList {
            add(StreamChunk.ReasoningStart("r1"))
            addAll(reasoningChunks)
            add(StreamChunk.ReasoningEnd("r1"))
            add(StreamChunk.TextStart("t1"))
            addAll(textChunks)
            add(StreamChunk.TextEnd("t1"))
            add(StreamChunk.Finish("stop"))
        }

        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = model.id)

        // Warmup JIT
        repeat(2) {
            runLegacyImmutableConcatBaseline(base, allChunks)
            runBufferedIngestWithSnapshots(base, allChunks, snapshotEvery = 40)
        }

        val (baselineMsg, baselineNanos, baselineBytes) = measureWithAllocations {
            runLegacyImmutableConcatBaseline(base, allChunks)
        }
        val (bufferedMsg, bufferedNanos, bufferedBytes) = measureWithAllocations {
            runBufferedIngestWithSnapshots(base, allChunks, snapshotEvery = 40)
        }

        // Verify identical output
        assertEquals(
            (baselineMsg.parts[0] as UIMessagePart.Reasoning).reasoning,
            (bufferedMsg.parts[0] as UIMessagePart.Reasoning).reasoning,
        )
        assertEquals(
            (baselineMsg.parts[1] as UIMessagePart.Text).text,
            (bufferedMsg.parts[1] as UIMessagePart.Text).text,
        )

        val timeReduction = 1.0 - (bufferedNanos.toDouble() / baselineNanos.toDouble())
        val allocReduction = if (baselineBytes > 0 && bufferedBytes >= 0) {
            1.0 - (bufferedBytes.toDouble() / baselineBytes.toDouble())
        } else {
            null
        }

        println(
            "StreamChunkHandler 2000-chunk benchmark: " +
                "baseline=${baselineNanos / 1_000_000.0}ms (${baselineBytes / 1024}KB), " +
                "buffered=${bufferedNanos / 1_000_000.0}ms (${bufferedBytes / 1024}KB), " +
                "timeReduction=${"%.1f".format(timeReduction * 100)}%, " +
                "allocReduction=${allocReduction?.let { "%.1f%%".format(it * 100) } ?: "n/a"}"
        )

        assertTrue(
            "Expected >= 80% time reduction, got ${"%.1f".format(timeReduction * 100)}% " +
                "(baseline=${baselineNanos}ns, buffered=${bufferedNanos}ns)",
            timeReduction >= 0.80,
        )
        if (allocReduction != null) {
            assertTrue(
                "Expected >= 80% allocation reduction, got ${"%.1f".format(allocReduction * 100)}% " +
                    "(baseline=${baselineBytes}B, buffered=${bufferedBytes}B)",
                allocReduction >= 0.80,
            )
        }
    }

    private fun runBufferedIngestWithSnapshots(
        base: UIMessage,
        chunks: List<StreamChunk>,
        snapshotEvery: Int,
    ): UIMessage {
        val handler = StreamChunkHandler(model)
        var lastSnapshot = base
        chunks.forEachIndexed { index, chunk ->
            handler.ingest(base, chunk)
            if (index % snapshotEvery == 0 || chunk is StreamChunk.Finish || chunk is StreamChunk.ReasoningEnd) {
                lastSnapshot = handler.snapshot()
            }
        }
        return lastSnapshot
    }

    /**
     * 复现优化前的逐块不可变字符串拼接与 parts 复制基线，用于可复现的性能对比。
     */
    private fun runLegacyImmutableConcatBaseline(
        base: UIMessage,
        chunks: List<StreamChunk>,
    ): UIMessage {
        var message = base
        val textIndexes = mutableMapOf<String, Int>()
        val reasoningIndexes = mutableMapOf<String, Int>()
        for (chunk in chunks) {
            message = when (chunk) {
                is StreamChunk.ReasoningStart -> {
                    reasoningIndexes[chunk.id] = message.parts.size
                    message.copy(
                        parts = message.parts + UIMessagePart.Reasoning(
                            reasoning = "",
                            createdAt = Clock.System.now(),
                            finishedAt = null,
                        )
                    )
                }

                is StreamChunk.ReasoningDelta -> {
                    val idx = reasoningIndexes.getValue(chunk.id)
                    message.copy(
                        parts = message.parts.toMutableList().apply {
                            val r = get(idx) as UIMessagePart.Reasoning
                            set(idx, r.copy(reasoning = r.reasoning + chunk.text))
                        }
                    )
                }

                is StreamChunk.ReasoningEnd -> {
                    val idx = reasoningIndexes.remove(chunk.id)!!
                    message.copy(
                        parts = message.parts.toMutableList().apply {
                            val r = get(idx) as UIMessagePart.Reasoning
                            set(idx, r.copy(finishedAt = Clock.System.now()))
                        }
                    )
                }

                is StreamChunk.TextStart -> {
                    textIndexes[chunk.id] = message.parts.size
                    message.copy(parts = message.parts + UIMessagePart.Text(""))
                }

                is StreamChunk.TextDelta -> {
                    val idx = textIndexes.getValue(chunk.id)
                    message.copy(
                        parts = message.parts.toMutableList().apply {
                            val t = get(idx) as UIMessagePart.Text
                            set(idx, t.copy(text = t.text + chunk.text))
                        }
                    )
                }

                is StreamChunk.TextEnd -> {
                    textIndexes.remove(chunk.id)
                    message
                }

                is StreamChunk.Finish -> message.finishReasoning()
                else -> message
            }
        }
        return message
    }

    private fun <T> measureWithAllocations(block: () -> T): Triple<T, Long, Long> {
        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val supported = threadBean?.isThreadAllocatedMemorySupported == true &&
            threadBean.isThreadAllocatedMemoryEnabled
        val allocBefore = if (supported) threadBean.currentThreadAllocatedBytes else -1L
        val start = System.nanoTime()
        val result = block()
        val elapsed = System.nanoTime() - start
        val allocAfter = if (supported) threadBean.currentThreadAllocatedBytes else -1L
        val allocated = if (supported && allocBefore >= 0 && allocAfter >= allocBefore) {
            allocAfter - allocBefore
        } else {
            -1L
        }
        return Triple(result, elapsed, allocated)
    }
}
