package me.rerere.ai.provider.stream

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.providers.claude.withClaudeInputStreaming
import me.rerere.ai.provider.providers.google.GENERATE_STREAM_FIELD
import me.rerere.ai.provider.providers.google.INTERACTIONS_STREAM_FIELD
import me.rerere.ai.provider.providers.google.withGenerateContentStreaming
import me.rerere.ai.provider.providers.google.withInteractionsStreaming
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.util.HttpException
import me.rerere.ai.util.json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentStreamingTest {
    private val neon = Model(modelId = "gemini-4-neon-high")
    private val native =
        body("""{"tools":[{"functionDeclarations":[{"name":"f"}]},{"googleSearch":{}}],
        "toolConfig":{"includeServerSideToolInvocations":true,"functionCallingConfig":{"mode":"AUTO"}}}""")

    private fun body(raw: String) = json.parseToJsonElement(raw).jsonObject

    @Test
    fun nativeMergesToolConfigAndRespectsCustomOverrides() {
        for (id in listOf("gemini-3-pro-preview", "gemini-4-neon", "models/gemini-4-neon-high")) {
            val config = native.withGenerateContentStreaming(Model(modelId = id)).getValue("toolConfig").jsonObject
            assertEquals(JsonPrimitive(true), config["includeServerSideToolInvocations"])
            val calling = config.getValue("functionCallingConfig").jsonObject
            assertEquals(JsonPrimitive("AUTO"), calling["mode"])
            assertEquals(JsonPrimitive(true), calling[GENERATE_STREAM_FIELD])
        }
        for (id in listOf("gemini-3.1-flash-lite-preview", "gemini-2.5-pro", "gemini-3.1-flash-image")) {
            assertSame(native, native.withGenerateContentStreaming(Model(modelId = id)))
        }
        for (value in listOf("""{"mode":"NONE"}""", """{"streamFunctionCallArguments":false}""")) {
            val custom = JsonObject(native + ("toolConfig" to body("""{"functionCallingConfig":$value}""")))
            assertSame(custom, custom.withGenerateContentStreaming(neon))
        }
        val search = body("""{"tools":[{"googleSearch":{}}]}""")
        assertSame(search, search.withGenerateContentStreaming(neon))
    }

    @Test
    fun interactionsOnlyEnablesPureClientFunctions() {
        val tools = """[{"type":"function","name":"f"}]"""
        val enabled = body("""{"tools":$tools}""").withInteractionsStreaming(neon)
        assertEquals(JsonPrimitive(true), enabled.getValue("generation_config").jsonObject[INTERACTIONS_STREAM_FIELD])
        for (raw in listOf(
            """{"tools":[{"type":"function"},{"type":"google_search"}]}""",
            """{"tools":[{"type":"function","parameters":{"type":"file_reference"}}]}""",
            """{"tools":$tools,"generation_config":{"tool_choice":"none"}}""",
            """{"tools":$tools,"generation_config":{"stream_function_call_arguments":false}}""",
        )) {
            val original = body(raw)
            assertSame(original, original.withInteractionsStreaming(neon))
        }
    }

    @Test
    fun claudeDirectOnlyEnablesClientToolsAndPreservesCacheControl() {
        val original =
            body("""{"tools":[{"input_schema":{},"cache_control":{"type":"ephemeral"}},
            {"type":"web_search_20250305"},{"input_schema":{},"eager_input_streaming":false}]}""")
        assertSame(original, original.withClaudeInputStreaming("https://api.anthropic.com.proxy.example/v1"))
        val tools = original.withClaudeInputStreaming("https://api.anthropic.com/v1").getValue("tools").jsonArray
        assertEquals(JsonPrimitive(true), tools[0].jsonObject["eager_input_streaming"])
        assertTrue("cache_control" in tools[0].jsonObject)
        assertFalse("eager_input_streaming" in tools[1].jsonObject)
        assertEquals(JsonPrimitive(false), tools[2].jsonObject["eager_input_streaming"])
    }

    @Test
    fun unsupportedFieldFallsBackOnceThenSkipsProbe() = runTest {
        val requests = mutableListOf<JsonObject>()
        val streaming = ToolArgumentStreaming(GENERATE_STREAM_FIELD)
        val stream = streaming.stream("endpoint", { native }, { it.withGenerateContentStreaming(neon) }) { request ->
            flow {
                requests.add(request)
                if (request !== native) throw HttpException("Unknown name 'stream_function_call_arguments'", 400)
                emit(StreamChunk.Finish("STOP"))
            }
        }
        repeat(2) { assertEquals(1, stream.toList().size) }
        assertEquals(listOf(native.withGenerateContentStreaming(neon), native, native), requests)
    }

    @Test
    fun failedFallbackDoesNotDisableNextProbe() = runTest {
        val requests = mutableListOf<JsonObject>()
        val streaming = ToolArgumentStreaming(GENERATE_STREAM_FIELD)
        val failure = HttpException("bad request", 400)
        val stream = streaming.stream("endpoint", { native }, { it.withGenerateContentStreaming(neon) }) { request ->
            flow {
                requests.add(request)
                when (requests.size) {
                    1 -> throw HttpException("functionCallingConfig.$GENERATE_STREAM_FIELD is not supported", 400)
                    2 -> throw failure
                    else -> emit(StreamChunk.Finish("STOP"))
                }
            }
        }
        assertSame(failure, runCatching { stream.toList() }.exceptionOrNull())
        assertEquals(1, stream.toList().size)
        val enhanced = native.withGenerateContentStreaming(neon)
        assertEquals(listOf(enhanced, native, enhanced), requests)
    }

    @Test
    fun noRetryOnUnrelatedFailureAfterOutputOrWhenFallbackFails() = runTest {
        val rejection = HttpException("Extra inputs are not permitted: $GENERATE_STREAM_FIELD", 422)
        suspend fun attempts(error: HttpException, emitFirst: Boolean = false, enable: Boolean = true): Int {
            var attempts = 0
            val stream = ToolArgumentStreaming(GENERATE_STREAM_FIELD).stream(
                "endpoint",
                { native },
                { if (enable) it.withGenerateContentStreaming(neon) else it },
            ) {
                flow {
                    attempts++
                    if (emitFirst) emit(StreamChunk.TextStart("t"))
                    throw error
                }
            }
            assertSame(error, runCatching { stream.toList() }.exceptionOrNull())
            return attempts
        }
        assertEquals(1, attempts(HttpException("unknown field: other", 400)))
        val unrelated = "Unknown field 'other' in request with stream_function_call_arguments=true"
        assertEquals(1, attempts(HttpException(unrelated, 400)))
        assertEquals(1, attempts(HttpException("Unknown field: ${GENERATE_STREAM_FIELD}_other", 400)))
        assertEquals(1, attempts(HttpException(
            """{"type":"extra_forbidden","loc":["body","other"],"input":{"$GENERATE_STREAM_FIELD":true}}""",
            422,
        )))
        assertEquals(2, attempts(HttpException(
            """{"type":"extra_forbidden","loc":["body","generation_config","stream_function_call_arguments"]}""",
            422,
        )))
        assertEquals(2, attempts(HttpException("Unknown name \"$GENERATE_STREAM_FIELD\" at 'tool_config'", 400)))
        assertEquals(1, attempts(HttpException("unknown field: $GENERATE_STREAM_FIELD", 500)))
        assertEquals(1, attempts(rejection, emitFirst = true))
        assertEquals(1, attempts(rejection, enable = false))
        assertEquals(2, attempts(rejection))
    }
}
