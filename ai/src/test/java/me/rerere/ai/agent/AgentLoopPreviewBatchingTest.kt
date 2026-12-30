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
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class AgentLoopPreviewBatchingTest {
    private val model = Model(modelId = "test-model")

    @Test
    fun `500 rapid text deltas match unbatched merge and call previewStep strictly fewer times than chunks`() = runTest {
        val deltas = List(500) { "tok-$it " }
        val provider = StreamFakeProvider {
            emit(StreamChunk.TextStart("t1"))
            for (delta in deltas) {
                emit(StreamChunk.TextDelta("t1", delta))
            }
            emit(StreamChunk.TextEnd("t1"))
            emit(StreamChunk.Finish("stop"))
        }
        val hooks = CountingPreviewHooks(model)
        val request = AgentRequest(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
        )

        val events = runAgent(request, hooks).toList()
        val finished = events.last() as AgentEvent.Finished

        // Compare against unbatched per-chunk merge
        val unbatchedHandler = StreamChunkHandler(model)
        var unbatched = listOf(UIMessage.user("hi"))
        unbatched = unbatchedHandler.handle(unbatched, StreamChunk.TextStart("t1"))
        for (delta in deltas) {
            unbatched = unbatchedHandler.handle(unbatched, StreamChunk.TextDelta("t1", delta))
        }
        unbatched = unbatchedHandler.handle(unbatched, StreamChunk.TextEnd("t1"))
        unbatched = unbatchedHandler.handle(unbatched, StreamChunk.Finish("stop"))

        assertEquals(unbatched.last().toText(), finished.message.toText())
        assertTrue(
            "Expected previewStep calls (${hooks.previewCount}) to be strictly less than chunk count (${deltas.size})",
            hooks.previewCount < deltas.size,
        )
        assertTrue("Expected at least 2 previews (first visible + finish)", hooks.previewCount >= 2)
    }

    @Test
    fun `pure deltas are throttled to 40ms window while first visible and structural chunks flush immediately`() =
        runTest {
            val timeSource = TestTimeSource()
            val hooks = CountingPreviewHooks(model)
            val snapshots = mutableListOf<UIMessage>()
            val provider = StreamFakeProvider {
                // Non-visible start does not flush
                emit(StreamChunk.TextStart("t1"))
                assertEquals(0, hooks.previewCount)

                // First visible delta flushes immediately
                emit(StreamChunk.TextDelta("t1", "A"))
                assertEquals(1, hooks.previewCount)

                // Pure deltas within 39ms are buffered
                repeat(19) {
                    timeSource += 2.milliseconds
                    emit(StreamChunk.TextDelta("t1", "b"))
                }
                assertEquals(1, hooks.previewCount)

                // Crossing 40ms flushes once
                timeSource += 2.milliseconds
                emit(StreamChunk.TextDelta("t1", "C"))
                assertEquals(2, hooks.previewCount)

                // Structural chunks flush immediately even at +0ms
                emit(StreamChunk.ToolCallStart("call-1", "search"))
                assertEquals(3, hooks.previewCount)

                emit(StreamChunk.ToolCallDelta("call-1", inputDelta = "{\"q\":\"hi\"}"))
                assertEquals(3, hooks.previewCount)

                emit(StreamChunk.ToolCallEnd("call-1"))
                assertEquals(4, hooks.previewCount)

                emit(StreamChunk.ToolCallOutput("call-1", "ok"))
                assertEquals(5, hooks.previewCount)

                emit(StreamChunk.ServerToolStart("srv-1", "web_search"))
                assertEquals(6, hooks.previewCount)

                emit(StreamChunk.ServerToolEnd("srv-1", status = ServerToolStatus.COMPLETED))
                assertEquals(7, hooks.previewCount)

                emit(StreamChunk.ReasoningStart("r1"))
                emit(StreamChunk.ReasoningDelta("r1", "thinking"))
                assertEquals(7, hooks.previewCount)

                emit(StreamChunk.ReasoningEnd("r1"))
                assertEquals(8, hooks.previewCount)

                emit(StreamChunk.ImageStart("img-1"))
                emit(StreamChunk.ImageSnapshot("img-1", "AAAA"))
                assertEquals(9, hooks.previewCount)

                emit(
                    StreamChunk.Annotations(
                        listOf(UIMessageAnnotation.UrlCitation("Example", "https://example.com"))
                    )
                )
                assertEquals(10, hooks.previewCount)

                emit(StreamChunk.Finish("stop"))
                assertEquals(11, hooks.previewCount)
            }

            val request = AgentRequest(
                provider = provider,
                providerSetting = ProviderSetting.OpenAI(),
                messages = listOf(UIMessage.user("hi")),
            )
            val events = flow {
                AgentLoop(request, hooks, this, timeSource = timeSource, previewInterval = 40.milliseconds).run()
            }.toList()

            events.filterIsInstance<AgentEvent.MessageUpdated>().forEach { snapshots += it.message }
            val finished = events.last() as AgentEvent.Finished
            val textPart = finished.message.parts.filterIsInstance<UIMessagePart.Text>().single()
            assertEquals("A" + "b".repeat(19) + "C", textPart.text)
            assertEquals(11, hooks.previewCount)
        }

    @Test
    fun `stalled provider flushes at the original deadline without another chunk or idle repeats`() = runTest {
        val hooks = CountingPreviewHooks(model)
        val previews = mutableListOf<String>()
        val provider = StreamFakeProvider {
            emit(StreamChunk.TextDelta("t1", "A"))
            delay(5)
            emit(StreamChunk.TextDelta("t1", "B"))
            delay(34)
            assertEquals(listOf("A"), previews)
            delay(2)
            assertEquals(listOf("A", "AB"), previews)
            delay(1_000)
            assertEquals(listOf("A", "AB"), previews)
        }
        val request = AgentRequest(provider, ProviderSetting.OpenAI(), listOf(UIMessage.user("hi")))
        flow {
            AgentLoop(request, hooks, this, timeSource = testScheduler.timeSource).run()
        }.collect { if (it is AgentEvent.MessageUpdated) previews += it.message.toText() }
        assertEquals(2, hooks.previewCount)
    }

    @Test
    fun `cancelling the collecting job hands off the dirty tail without emitting or retrying`() = runTest {
        val received = CompletableDeferred<Unit>()
        val hooks = CountingPreviewHooks(model)
        val events = mutableListOf<AgentEvent>()
        val cancelled = mutableListOf<UIMessage>()
        var attempts = 0
        val provider = StreamFakeProvider {
            attempts++
            emit(StreamChunk.TextDelta("t1", "A"))
            delay(5)
            emit(StreamChunk.TextDelta("t1", "B"))
            received.complete(Unit)
            awaitCancellation()
        }
        val request = AgentRequest(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
            retry = RetryPolicy.NETWORK,
        )
        val job = launch {
            runAgent(request, hooks) { message, newPartsFrom ->
                assertEquals(0, newPartsFrom)
                cancelled += message
            }.toList(events)
        }
        received.await()
        job.cancelAndJoin()
        val first = (events.single() as AgentEvent.MessageUpdated).message
        assertEquals("A", first.toText())
        assertEquals("AB", cancelled.single().toText())
        assertEquals(first.id, cancelled.single().id)
        assertEquals(1, attempts)
    }

    @Test
    fun `failure in a timed preview stops the provider without retrying`() = runTest {
        var attempts = 0
        val provider = StreamFakeProvider {
            attempts++
            emit(StreamChunk.TextDelta("t1", "A"))
            emit(StreamChunk.TextDelta("t1", "B"))
            awaitCancellation()
        }
        val request = AgentRequest(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
            retry = RetryPolicy(maxRetries = 1, retryOn = { true }),
        )
        val error = runCatching {
            runAgent(request, CountingPreviewHooks(model)).collect {
                if (it is AgentEvent.MessageUpdated && it.message.toText() == "AB") throw IOException("ui failed")
            }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("ui failed", error?.message)
        assertEquals(1, attempts)
    }

    @Test
    fun `resetAttempt flushes reset state and flushes first visible chunk of retried attempt`() = runTest {
        val timeSource = TestTimeSource()
        val hooks = CountingPreviewHooks(model)
        val provider = StreamFakeProvider {
            emit(StreamChunk.TextStart("t1"))
            emit(StreamChunk.TextDelta("t1", "old-1"))
            emit(StreamChunk.TextDelta("t1", "old-2")) // buffered
            emit(StreamChunk.ResetAttempt) // structural -> flushes empty reset
            emit(StreamChunk.TextStart("t1"))
            emit(StreamChunk.TextDelta("t1", "new-1")) // first visible after reset -> flushes immediately
            emit(StreamChunk.TextDelta("t1", "new-2")) // buffered
            emit(StreamChunk.Finish("stop")) // structural -> flushes final
        }

        val request = AgentRequest(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
        )
        val events = flow {
            AgentLoop(request, hooks, this, timeSource = timeSource, previewInterval = 40.milliseconds).run()
        }.toList()

        val previews = events.filterIsInstance<AgentEvent.MessageUpdated>().dropLast(1).map { it.message.toText() }
        assertEquals(listOf("old-1", "", "new-1", "new-1new-2"), previews)
        assertEquals("new-1new-2", (events.last() as AgentEvent.Finished).message.toText())
    }

    @Test
    fun `mid-window stream completion without Finish and upstream cancellation flush dirty tail deltas`() = runTest {
        val timeSource = TestTimeSource()

        // Case 1: stream ends without Finish while deltas are buffered
        val hooks1 = CountingPreviewHooks(model)
        val provider1 = StreamFakeProvider {
            emit(StreamChunk.TextStart("t1"))
            emit(StreamChunk.TextDelta("t1", "part1-"))
            emit(StreamChunk.TextDelta("t1", "part2-"))
            emit(StreamChunk.TextDelta("t1", "part3"))
        }
        val req1 = AgentRequest(
            provider = provider1,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
        )
        val events1 = flow {
            AgentLoop(req1, hooks1, this, timeSource = timeSource, previewInterval = 40.milliseconds).run()
        }.toList()
        val previews1 = events1.filterIsInstance<AgentEvent.MessageUpdated>().dropLast(1).map { it.message.toText() }
        assertEquals(listOf("part1-", "part1-part2-part3"), previews1)
        assertEquals("part1-part2-part3", (events1.last() as AgentEvent.Finished).message.toText())

        // Case 2: upstream cancellation mid-window still flushes buffered tail deltas
        val hooks2 = CountingPreviewHooks(model)
        val provider2 = StreamFakeProvider {
            emit(StreamChunk.TextStart("t1"))
            emit(StreamChunk.TextDelta("t1", "alpha-"))
            emit(StreamChunk.TextDelta("t1", "beta-"))
            emit(StreamChunk.TextDelta("t1", "gamma"))
            throw CancellationException("stream aborted")
        }
        val req2 = AgentRequest(
            provider = provider2,
            providerSetting = ProviderSetting.OpenAI(),
            messages = listOf(UIMessage.user("hi")),
        )
        val emitted = mutableListOf<AgentEvent>()
        val error = runCatching {
            flow {
                AgentLoop(req2, hooks2, this, timeSource = timeSource, previewInterval = 40.milliseconds).run()
            }.collect { emitted += it }
        }.exceptionOrNull()

        assertTrue(error is CancellationException)
        val updatedTexts = emitted.filterIsInstance<AgentEvent.MessageUpdated>().map { it.message.toText() }
        assertEquals(listOf("alpha-", "alpha-beta-gamma"), updatedTexts)
    }

    @Test
    fun `benchmark 2000 chunks in 100-node conversation caps previewStep and upsertMessage at or below 30 per second`() =
        runTest {
            val timeSource = TestTimeSource()
            val totalChunks = 2_000
            val simulatedDurationSeconds = 2.0 // 2,000 chunks at 1ms each = 2.0s

            val chunks = buildList {
                add(StreamChunk.ReasoningStart("r1"))
                repeat(1_000) { i -> add(StreamChunk.ReasoningDelta("r1", "reason-$i ")) }
                add(StreamChunk.ReasoningEnd("r1"))
                add(StreamChunk.TextStart("t1"))
                repeat(1_000) { i -> add(StreamChunk.TextDelta("t1", "answer-$i ")) }
                add(StreamChunk.TextEnd("t1"))
                add(StreamChunk.Finish("stop"))
            }

            // Simulate a 100-node conversation where upsertMessage copies the 100-element node list
            var conversationNodes = List(100) { idx -> listOf(UIMessage.user("node-$idx")) }
            var upsertCount = 0
            fun simulateUpsertMessage(message: UIMessage) {
                upsertCount++
                val copy = conversationNodes.toMutableList()
                copy[copy.lastIndex] = copy.last() + message
                conversationNodes = copy
            }

            val hooks = CountingPreviewHooks(model)
            val provider = StreamFakeProvider {
                for (chunk in chunks) {
                    emit(chunk)
                    if (chunk is StreamChunk.TextDelta || chunk is StreamChunk.ReasoningDelta) {
                        timeSource += 1.milliseconds
                    }
                }
            }
            val request = AgentRequest(
                provider = provider,
                providerSetting = ProviderSetting.OpenAI(),
                messages = listOf(UIMessage.user("long conversation")),
            )

            val startNs = System.nanoTime()
            var finishedMessage: UIMessage? = null
            flow {
                AgentLoop(request, hooks, this, timeSource = timeSource, previewInterval = 40.milliseconds).run()
            }.collect { event ->
                when (event) {
                    is AgentEvent.MessageUpdated -> simulateUpsertMessage(event.message)
                    is AgentEvent.Finished -> finishedMessage = event.message
                    is AgentEvent.Retrying, AgentEvent.ReviewingApprovals -> Unit
                }
            }
            val batchedElapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

            // Compare exact output against unbatched per-chunk merge
            val unbatchedHandler = StreamChunkHandler(model)
            var unbatched = listOf(UIMessage.user("long conversation"))
            for (chunk in chunks) {
                unbatched = unbatchedHandler.handle(unbatched, chunk)
            }
            val expected = unbatched.last()
            val actual = checkNotNull(finishedMessage)

            assertEquals(
                (expected.parts[0] as UIMessagePart.Reasoning).reasoning,
                (actual.parts[0] as UIMessagePart.Reasoning).reasoning,
            )
            assertEquals(expected.toText(), actual.toText())

            val previewsPerSecond = hooks.previewCount / simulatedDurationSeconds
            val upsertsPerSecond = upsertCount / simulatedDurationSeconds
            println(
                "AgentLoop 2000-chunk / 100-node benchmark: " +
                    "chunks=$totalChunks, duration=${simulatedDurationSeconds}s, " +
                    "previewStep=${hooks.previewCount} (${"%.1f".format(previewsPerSecond)}/s), " +
                    "upsertMessage=$upsertCount (${"%.1f".format(upsertsPerSecond)}/s), " +
                    "wallTime=${"%.2f".format(batchedElapsedMs)}ms"
            )

            assertTrue(
                "Expected previewStep rate <= 30/s, got ${"%.1f".format(previewsPerSecond)}/s (${hooks.previewCount} calls)",
                previewsPerSecond <= 30.0,
            )
            assertTrue(
                "Expected upsertMessage rate <= 30/s, got ${"%.1f".format(upsertsPerSecond)}/s ($upsertCount calls)",
                upsertsPerSecond <= 30.0,
            )
        }
}

private class StreamFakeProvider(
    private val block: suspend FlowCollector<StreamChunk>.() -> Unit,
) : Provider<ProviderSetting> {
    override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()

    override suspend fun generateText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult = error("not used")

    override suspend fun streamText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> = flow { block() }
}

private class CountingPreviewHooks(private val model: Model) : AgentHooks {
    var previewCount = 0

    override suspend fun prepareStep(messages: List<UIMessage>) =
        StepRequest(messages, TextGenerationParams(model = model))

    override suspend fun previewStep(message: UIMessage, newPartsFrom: Int): UIMessage {
        previewCount++
        return message
    }
}
