package me.rerere.ai.provider.providers.google

import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.util.json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleFunctionCallsTest {
    private val decoder = GoogleStreamDecoder("response", "gemini-4-neon-high")
    private val handler = StreamChunkHandler()
    private var messages = listOf(UIMessage.user("go"))
    private val chunks = mutableListOf<StreamChunk>()

    private fun apply(events: List<StreamChunk>) {
        chunks.addAll(events)
        messages = events.fold(messages, handler::handle)
    }

    private fun part(value: String) {
        val data = """{"candidates":[{"content":{"parts":[$value]}}]}"""
        apply(decoder.accept(SseEvent(data = data)).chunks)
    }

    private fun call(value: String) = part("""{"functionCall":$value}""")

    @Test
    fun malformedIdentifiersNeverBecomeAnonymousContinuations() {
        for ((index, malformed) in listOf("{}", "[]", "42", "null", "true", "\"\"").withIndex()) {
            call("""{"id":"a$index","name":"write","willContinue":true}""")
            call("""{"id":$malformed,"args":{"text":"bad"}}""")
            call("""{"id":"a$index"}""")
            call("""{"id":"b$index","name":"write","willContinue":true}""")
            call("""{"id":"b$index","name":$malformed,"args":{"text":"bad"}}""")
        }
        call("""{"id":"valid","name":"read","args":{"query":"ok"}}""")
        apply(decoder.onClosed())
        assertEquals("valid", messages.last().getTools().single().toolCallId)
    }

    @Test
    fun neonHighExtensionEditPreservesPopulatedAndEmptyContainers() {
        fun stringArgument(path: String, value: String) {
            call(
                """{"partialArgs":[{"jsonPath":"$path","stringValue":"$value","willContinue":true}],"willContinue":true}"""
            )
            call("""{"partialArgs":[{"jsonPath":"$path","stringValue":""}],"willContinue":true}""")
        }

        call("""{"name":"extension_edit","willContinue":true}""")
        repeat(6) { stringArgument("$.capabilities[$it]", "cap$it") }
        call("""{"partialArgs":[{"jsonPath":"$.capabilities[]"}],"willContinue":true}""")
        stringArgument("$.edits[0].newText", "after")
        stringArgument("$.edits[0].oldText", "before")
        call("""{"partialArgs":[{"jsonPath":"$.edits[0]{}"}],"willContinue":true}""")
        stringArgument("$.id", "example")
        call(
            """{"partialArgs":[{"jsonPath":"$.permissions.allowedDomains[]"},
                {"jsonPath":"$.permissions.kv","boolValue":true}],"willContinue":true}"""
        )
        stringArgument("$.revision", "rev1")
        call("{}")
        apply(decoder.onClosed())

        val tool = messages.last().getTools().single()
        assertEquals("extension_edit", tool.toolName)
        assertEquals(
            """{"capabilities":["cap0","cap1","cap2","cap3","cap4","cap5"],""" +
                """"edits":[{"newText":"after","oldText":"before"}],"id":"example",""" +
                """"permissions":{"allowedDomains":[],"kv":true},"revision":"rev1"}""",
            tool.input,
        )
        assertNull(tool.streamingInputChars)
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallDelta && it.inputDelta.isNotEmpty() })
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallEnd })
    }

    @Test
    fun emptyContainersPreserveArrayIndicesAndObjectKeyOrder() {
        call(
            """{"name":"nested","partialArgs":[{"jsonPath":"$.items[1][]"},{"jsonPath":"$.items[0]{}"},
                {"jsonPath":"$.items[]"},{"jsonPath":"$.options{}"}]}"""
        )
        apply(decoder.onClosed())
        assertEquals("""{"items":[{},[]],"options":{}}""", messages.last().getTools().single().input)
    }

    @Test
    fun invalidOrUnfinishedContainerArgumentsNeverBecomeExecutable() {
        val invalid = listOf(
            """{"jsonPath":"$.v.x","boolValue":true},{"jsonPath":"$.v[]"}""",
            """{"jsonPath":"$.v[0]","numberValue":1},{"jsonPath":"$.v{}"}""",
            """{"jsonPath":"$.v","stringValue":"x"},{"jsonPath":"$.v[]"}""",
            """{"jsonPath":"$.v{}"},{"jsonPath":"$.v","boolValue":true}""",
            """{"jsonPath":"$.v[]"},{"jsonPath":"$.v{}"}""",
            """{"jsonPath":"$.v[]"},{"jsonPath":"$.v[]"}""",
            """{"jsonPath":"$.v[1]{}"},{"jsonPath":"$.v[]"}""",
            """{"jsonPath":"$.v{}","stringValue":"x"}""",
            """{"jsonPath":"$.v[]","willContinue":true}""",
            """{"jsonPath":"$.v{}.x","numberValue":1}""",
            """{"jsonPath":"$.v"}""",
            """{"jsonPath":"$.v[0]","stringValue":"x","willContinue":true},{"jsonPath":"$.v[]"}""",
        )
        invalid.forEachIndexed { index, fragments ->
            call("""{"name":"invalid","id":"bad$index","partialArgs":[$fragments]}""")
        }
        call("""{"name":"unfinished","partialArgs":[{"jsonPath":"$.v[]"}],"willContinue":true}""")
        apply(decoder.onClosed())
        assertTrue(chunks.none { it is StreamChunk.ToolCallEnd })
        assertTrue(messages.last().getTools().isEmpty())
    }

    @Test
    fun anonymousFragmentsPreserveSignaturePositionAndEmitJsonOnce() {
        part("""{"text":"Before"}""")
        call("""{"name":"save","willContinue":true}""")
        val first = messages.last().getTools().single()
        assertEquals(0, first.streamingInputChars)
        assertFalse(first.copy(approvalState = ToolApprovalState.Approved).canResumeExecution)
        call("""{"partialArgs":[{"jsonPath":"$.a[0].s","stringValue":"he","willContinue":true}],"willContinue":true}""")
        val preview = messages.last().getTools().single()
        assertEquals(2, preview.streamingInputChars)
        assertEquals("", preview.input)
        call(
            """{"partialArgs":[{"jsonPath":"$.a[0].s","stringValue":"llo","willContinue":true}],"willContinue":true}"""
        )
        assertEquals(5, messages.last().getTools().single().streamingInputChars)
        call("""{"partialArgs":[{"jsonPath":"$.a[0].s"},{"jsonPath":"$.a[1].n","numberValue":2.5},
            {"jsonPath":"$.b","boolValue":false},{"jsonPath":"$.c","nullValue":"NULL_VALUE"}],"willContinue":true}""")
        part("""{"functionCall":{},"thoughtSignature":"sig"}""")
        part("""{"text":"After"}""")
        apply(decoder.onClosed())
        assertTrue(decoder.onClosed().isEmpty())
        val tool = messages.last().getTools().single()
        assertEquals(first.toolCallId, tool.toolCallId)
        assertEquals(1, tool.googlePartIndex)
        assertEquals("sig", tool.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        assertNull(tool.streamingInputChars)
        assertEquals(ToolApprovalState.Auto, tool.approvalState)
        assertEquals(
            json.parseToJsonElement("""{"a":[{"s":"hello"},{"n":2.5}],"b":false,"c":null}"""),
            tool.inputAsJson(),
        )
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallStart })
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallDelta && it.inputDelta.isNotEmpty() })
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallEnd })
    }

    @Test
    fun signatureDoesNotCompleteANameOnlyCallBeforeFullArguments() {
        call("""{"id":"a","name":"search"}""")
        call("""{"id":"b","name":"empty"}""")
        part("""{"functionCall":{"id":"a"},"thoughtSignature":"sig"}""")
        assertTrue(chunks.none { it is StreamChunk.ToolCallDelta && it.inputDelta.isNotEmpty() })
        call("""{"id":"a","args":{"query":"Kotlin"}}""")
        apply(decoder.onClosed())

        val tools = messages.last().getTools()
        assertEquals(listOf("a", "b"), tools.map { it.toolCallId })
        assertEquals("""{"query":"Kotlin"}""", tools.first().input)
        assertEquals("sig", tools.first().metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        assertEquals(0, tools.first().googlePartIndex)
        assertEquals("", tools.last().input)
        assertEquals(1, chunks.count { it is StreamChunk.ToolCallDelta && it.inputDelta.isNotEmpty() })
    }

    @Test
    fun anonymousPartialArgumentsKeepNameOnlyCallPendingOnDisconnect() {
        call("""{"id":"a","name":"search"}""")
        call("""{"partialArgs":[{"jsonPath":"$.q","stringValue":"abc"}],"willContinue":true}""")
        val preview = messages.last().getTools().single()
        assertEquals("a", preview.toolCallId)
        assertEquals(3, preview.streamingInputChars)
        apply(decoder.onClosed())
        assertTrue(chunks.none { it is StreamChunk.ToolCallEnd })
        assertTrue(messages.last().getTools().isEmpty())
    }

    @Test
    fun anonymousContinuationCannotChooseBetweenNameOnlyAndReceivingCalls() {
        call("""{"id":"a","name":"search"}""")
        call("""{"id":"b","name":"write","willContinue":true}""")
        call("""{"partialArgs":[{"jsonPath":"$.q","stringValue":"ambiguous"}]}""")
        call("""{"id":"c","name":"other","args":{}}""")
        apply(decoder.onClosed())
        assertEquals("c", messages.last().getTools().single().toolCallId)
    }

    @Test
    fun legacyNamedPartsAreIndependentEvenWhenTheFirstHasNoArguments() {
        part(
            """{"functionCall":{"name":"get_screen_time"}},
                {"functionCall":{"name":"get_screen_time","args":{"range":"week"}}}"""
        )
        apply(decoder.onClosed())
        val tools = messages.last().getTools()
        assertEquals(2, tools.size)
        assertTrue(tools[0].toolCallId != tools[1].toolCallId)
        assertEquals("{}", tools[0].inputAsJson().toString())
        assertEquals("""{"range":"week"}""", tools[1].input)
    }

    @Test
    fun interleavedCallsKeepFirstAppearanceOrderAndLegacyNoArgsCalls() {
        call("""{"name":"one","id":"a","willContinue":true}""")
        call("""{"name":"two","id":"b","willContinue":true}""")
        call("""{"id":"b","partialArgs":[{"jsonPath":"$.b","boolValue":true}]}""")
        call("""{"id":"a","args":{"x":1}}""")
        call("""{"name":"empty"}""")
        call("""{"name":"empty"}""")
        apply(decoder.onClosed())
        val tools = messages.last().getTools()
        assertEquals(listOf("one", "two", "empty", "empty"), tools.map { it.toolName })
        assertEquals(4, tools.map { it.toolCallId }.distinct().size)
        assertEquals("""{"x":1}""", tools[0].input)
        assertEquals("""{"b":true}""", tools[1].input)
        assertTrue(tools.all { it.streamingInputChars == null })
    }

    @Test
    fun invalidOrTruncatedArgumentsNeverBecomeExecutable() {
        call("""{"name":"unfinished","id":"a","willContinue":true}""")
        call(
            """{"name":"openString","id":"b","partialArgs":[{"jsonPath":"$.v","stringValue":"x","willContinue":true}]}"""
        )
        call("""{"name":"sparse","id":"c","partialArgs":[{"jsonPath":"$.v[99999999]","numberValue":2}]}""")
        call(
            """{"name":"duplicate","id":"d","partialArgs":[{"jsonPath":"$.v","boolValue":true},{"jsonPath":"$.v","boolValue":false}]}"""
        )
        call("""{"name":"bad","id":"e","partialArgs":[{"jsonPath":"$.v","numberValue":"nan"}]}""")
        part("""{"text":"still here"}""")
        apply(decoder.onClosed())
        assertTrue(chunks.none { it is StreamChunk.ToolCallEnd })
        assertTrue(messages.last().getTools().isEmpty())
        assertEquals("still here", messages.last().toText())
    }

    @Test
    fun conflictingIdsDoNotAffectIndependentCalls() {
        call("""{"name":"one","id":"a","args":{"a":1}}""")
        call("""{"name":"other","id":"a","args":{"a":2}}""")
        call("""{"name":"valid","args":{}}""")
        apply(decoder.onClosed())
        assertEquals("valid", messages.last().getTools().single().toolName)
    }

    @Test
    fun truncationAfterAnEmptyFinalFrameDoesNotCommit() {
        call("""{"name":"two","id":"b","willContinue":true}""")
        call("""{"id":"b"}""")
        apply(decoder.accept(SseEvent(data = """{"candidates":[{"finishReason":"MAX_TOKENS"}]}""")).chunks)
        apply(decoder.onClosed())
        assertTrue(messages.last().getTools().isEmpty())
    }

    @Test
    fun repeatedAnonymousStartsCannotShareArguments() {
        repeat(2) { call("""{"name":"same","willContinue":true}""") }
        call("""{"partialArgs":[{"jsonPath":"$.q","stringValue":"who"}]}""")
        apply(decoder.onClosed())
        assertTrue(messages.last().getTools().isEmpty())
    }

    @Test
    fun unidentifiedContinuationCannotCompleteEitherPendingCall() {
        call("""{"name":"one","id":"a","willContinue":true}""")
        call("""{"name":"two","id":"b","willContinue":true}""")
        call("""{"partialArgs":[{"jsonPath":"$.q","stringValue":"who"}]}""")
        call("""{"id":"a"}""")
        call("""{"id":"b"}""")
        apply(decoder.onClosed())
        assertTrue(messages.last().getTools().isEmpty())
    }
}
