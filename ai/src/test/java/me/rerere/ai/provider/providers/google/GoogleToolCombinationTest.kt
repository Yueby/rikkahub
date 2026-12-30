package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.ServerToolMetadata
import me.rerere.ai.ui.ServerToolProtocol
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleToolCombinationTest {
    private val provider = GoogleProvider(OkHttpClient())

    @Test
    fun `built-in and function tools enable server-side tool invocations`() {
        val body = invokeBuildRequestBody(
            messages = listOf(UIMessage.user("search and call a tool")),
            params = TextGenerationParams(
                model = toolModel(tools = setOf(BuiltInTools.Search)),
                tools = listOf(testTool()),
            ),
        )

        val tools = body["tools"]!!.jsonArray
        assertEquals(2, tools.size)
        assertTrue(tools.any { it.jsonObject.containsKey("functionDeclarations") })
        assertTrue(tools.any { it.jsonObject.containsKey("googleSearch") })
        assertTrue(
            body["toolConfig"]!!.jsonObject["includeServerSideToolInvocations"]!!
                .jsonPrimitive.boolean
        )
    }

    @Test
    fun `single tool category does not enable server-side tool invocations`() {
        val builtInOnly = invokeBuildRequestBody(
            messages = listOf(UIMessage.user("search")),
            params = TextGenerationParams(
                model = toolModel(tools = setOf(BuiltInTools.Search)),
            ),
        )
        val functionOnly = invokeBuildRequestBody(
            messages = listOf(UIMessage.user("call a tool")),
            params = TextGenerationParams(
                model = toolModel(),
                tools = listOf(testTool()),
            ),
        )

        assertFalse(builtInOnly.containsKey("toolConfig"))
        assertFalse(functionOnly.containsKey("toolConfig"))
    }

    @Test
    fun `Gemini declarations filter unsupported annotations but preserve names and default values`() {
        val properties =
            parseObject("""{
            "deprecated": {"type": "boolean", "deprecated": true, "readOnly": true},
            "nested": {"type": "array", "deprecated": false, "items": {
                "type": "object", "deprecated": true, "default": {"deprecated": true}, "properties": {
                    "deprecated": {"type": "boolean", "deprecated": false},
                    "format": {"type": "string", "format": "uri"}
                }
            }}
        }""")
        val body = invokeBuildRequestBody(
            messages = listOf(UIMessage.user("call a tool")),
            params = TextGenerationParams(
                model = toolModel(),
                tools = listOf(testTool().copy(parameters = { InputSchema.Obj(properties) })),
            ),
        )

        val declaration = body["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!
            .jsonArray.single().jsonObject
        val parameters = declaration["parameters"]!!.jsonObject
        assertEquals("object", parameters["type"]!!.jsonPrimitive.content)
        assertEquals(parseObject("""{
            "deprecated": {"type": "boolean"},
            "nested": {"type": "array", "items": {"type": "object", "default": {"deprecated": true}, "properties": {
                "deprecated": {"type": "boolean"}, "format": {"type": "string"}
            }}}
        }"""), parameters["properties"])
    }

    @Test
    fun `late search result follows parallel signed and unsigned client calls in the same model turn`() {
        val thought = parseObject("""{"text":"Looking this up","thought":true,"thoughtSignature":"thought-1"}""")
        val memory = functionCall("memory-1", "memory_read", "memory-signature")
        val save = functionCall("save-1", "save_weather")
        val contents = invokeBuildContents(decodeTurn(
            listOf(UIMessage.user("search and save")),
            "turn-1",
            listOf(thought, searchCall, memory, save),
            listOf(searchResult),
        ))

        assertEquals(listOf("user", "model", "user"), contents.roles())
        assertEquals(JsonArray(listOf(thought, searchCall, memory, save, searchResult)), contents.partsAt(1))
        assertEquals(listOf("memory-1", "save-1"), contents.responseIdsAt(2))
    }

    @Test
    fun `client call followed by search across frames yields a single model turn`() {
        val memory = functionCall("memory-1", "memory_read", "memory-signature")
        val contents = invokeBuildContents(decodeTurn(
            listOf(UIMessage.user("search and recall")),
            "turn-1",
            listOf(memory, searchCall),
            listOf(searchResult),
        ))

        assertEquals(listOf("user", "model", "user"), contents.roles())
        assertEquals(JsonArray(listOf(memory, searchCall, searchResult)), contents.partsAt(1))
        assertEquals(listOf("memory-1"), contents.responseIdsAt(2))
    }

    @Test
    fun `non-streamed mixed calls keep server result positions within the model turn`() {
        val memory = functionCall("memory-1", "memory_read", "memory-signature")
        val save = functionCall("save-1", "save_weather")
        val original = JsonArray(listOf(memory, searchCall, save, searchResult))
        val parser = GoogleProvider::class.java.getDeclaredMethod("parseMessageParts", JsonArray::class.java)
        parser.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val parsed = parser.invoke(provider, original) as List<UIMessagePart>
        val assistant = UIMessage(role = MessageRole.ASSISTANT, parts = parsed).withToolOutputs()
        val contents = invokeBuildContents(listOf(UIMessage.user("search and recall"), assistant))

        assertEquals(listOf("user", "model", "user"), contents.roles())
        assertEquals(original, contents.partsAt(1))
        assertEquals(listOf("memory-1", "save-1"), contents.responseIdsAt(2))
    }

    @Test
    fun `multi-step tool loop restores each signed part after persistence`() {
        val memory = functionCall("memory-1", "memory_read", "memory-signature")
        val save = functionCall("save-1", "save_weather", "save-signature")
        val thought = parseObject("""{"text":"Confirming","thought":true,"thoughtSignature":"thought-2"}""")
        val followUp = parseObject("""{"text":"Confirmed","thought":true,"thoughtSignature":"thought-3"}""")
        val answer = parseObject("""{"text":"Sunny","thoughtSignature":"answer-signature"}""")
        val user = listOf(UIMessage.user("what is the weather"))
        val first = decodeTurn(user, "turn-1", listOf(searchCall), listOf(memory), listOf(searchResult))
        val second = decodeTurn(first, "turn-2", listOf(thought), listOf(followUp, save))
        val third = decodeTurn(second, "turn-3", listOf(answer))
        val persisted = json.decodeFromString<List<UIMessage>>(json.encodeToString(third))
        val contents = invokeBuildContents(persisted)

        assertEquals(listOf("user", "model", "user", "model", "user", "model"), contents.roles())
        assertEquals(JsonArray(listOf(searchCall, memory, searchResult)), contents.partsAt(1))
        assertEquals(listOf("memory-1"), contents.responseIdsAt(2))
        assertEquals(JsonArray(listOf(thought, followUp, save)), contents.partsAt(3))
        assertEquals(listOf("save-1"), contents.responseIdsAt(4))
        assertEquals(JsonArray(listOf(answer)), contents.partsAt(5))
    }

    @Test
    fun `legacy messages keep their original tool boundaries and signatures`() {
        val legacy = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(
            UIMessagePart.ServerTool(
                toolCallId = "search-1",
                toolName = "GOOGLE_SEARCH_WEB",
                status = ServerToolStatus.COMPLETED,
                metadata = ServerToolMetadata(
                    protocol = ServerToolProtocol.GOOGLE_GENERATE_CONTENT,
                    call = searchCall,
                    result = searchResult,
                ).toMetadata(),
            ),
            UIMessagePart.Tool(
                toolCallId = "memory-1",
                toolName = "memory_read",
                input = "{}",
                output = listOf(UIMessagePart.Text("sunny")),
                metadata = GoogleThoughtMetadata(thoughtSignature = "legacy-signature").toMetadata(),
            ),
            UIMessagePart.Text("Sunny"),
        ))

        val contents = invokeBuildContents(listOf(UIMessage.user("what is the weather"), legacy))

        assertEquals(listOf("user", "model", "user", "model"), contents.roles())
        val memory = functionCall("memory-1", "memory_read", "legacy-signature")
        assertEquals(JsonArray(listOf(searchCall, searchResult, memory)), contents.partsAt(1))
        assertEquals(listOf("memory-1"), contents.responseIdsAt(2))
        assertEquals(JsonArray(listOf(parseObject("""{"text":"Sunny"}"""))), contents.partsAt(3))
    }

    @Test
    fun `server tool context and function id survive streaming and history replay`() {
        val toolCallPart = buildJsonObject {
            put("thoughtSignature", "search-call-signature")
            put("toolCall", buildJsonObject {
                put("toolType", "GOOGLE_SEARCH_WEB")
                put("args", buildJsonObject {
                    putJsonArray("queries") { add("latest weather") }
                })
                put("id", "server-call-1")
            })
        }
        val toolResponsePart = buildJsonObject {
            put("thoughtSignature", "search-response-signature")
            put("toolResponse", buildJsonObject {
                put("toolType", "GOOGLE_SEARCH_WEB")
                put("response", buildJsonObject {
                    put("search_suggestions", "weather result")
                })
                put("id", "server-call-1")
            })
        }
        val functionCallPart = buildJsonObject {
            put("functionCall", buildJsonObject {
                put("name", "save_weather")
                put("args", buildJsonObject { put("value", "sunny") })
                put("id", "function-call-1")
            })
            put("thoughtSignature", "function-signature")
        }
        val event = SseEvent(data = json.encodeToString(buildJsonObject {
            putJsonArray("candidates") {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("role", "model")
                        put("parts", buildJsonArray {
                            add(toolCallPart)
                            add(toolResponsePart)
                            add(functionCallPart)
                        })
                    })
                })
            }
        }))

        val decoder = GoogleStreamDecoder("response-1", "gemini-3.7-flash")
        val handler = StreamChunkHandler(toolModel(tools = setOf(BuiltInTools.Search)))
        var messages = listOf(UIMessage.user("search and save"))
        decoder.accept(event).chunks.forEach { messages = handler.handle(messages, it) }
        decoder.onClosed().forEach { messages = handler.handle(messages, it) }

        val assistant = messages.last()
        val serverTool = assistant.parts.filterIsInstance<UIMessagePart.ServerTool>().single()
        assertEquals(ServerToolStatus.COMPLETED, serverTool.status)
        assertEquals("server-call-1", serverTool.toolCallId)
        assertEquals(
            ServerToolProtocol.GOOGLE_GENERATE_CONTENT,
            serverTool.metadataAs<ServerToolMetadata>()?.protocol
        )
        assertEquals(toolCallPart, serverTool.metadataAs<ServerToolMetadata>()?.call)
        assertEquals(toolResponsePart, serverTool.metadataAs<ServerToolMetadata>()?.result)

        val functionTool = assistant.parts.filterIsInstance<UIMessagePart.Tool>().single()
        assertEquals("function-call-1", functionTool.toolCallId)

        val executedAssistant = assistant.copy(parts = assistant.parts.map { part ->
            if (part is UIMessagePart.Tool) {
                part.copy(output = listOf(UIMessagePart.Text("saved")))
            } else {
                part
            }
        })
        val contents = invokeBuildContents(listOf(messages.first(), executedAssistant))
        val modelParts = contents[1].jsonObject["parts"]!!.jsonArray
        assertEquals(toolCallPart, modelParts[0])
        assertEquals(toolResponsePart, modelParts[1])
        assertEquals(
            "function-call-1",
            modelParts[2].jsonObject["functionCall"]!!.jsonObject["id"]!!.jsonPrimitive.content
        )
        assertEquals(
            "function-call-1",
            contents[2].jsonObject["parts"]!!.jsonArray.single()
                .jsonObject["functionResponse"]!!.jsonObject["id"]!!.jsonPrimitive.content
        )
    }

    private fun invokeBuildRequestBody(
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): JsonObject {
        val method = GoogleProvider::class.java.getDeclaredMethod(
            "buildCompletionRequestBody",
            List::class.java,
            TextGenerationParams::class.java,
        )
        method.isAccessible = true
        return method.invoke(provider, messages, params) as JsonObject
    }

    @Test
    fun `streamed tool call merges later thoughtSignature while keeping first part position`() {
        val frame1Start = buildJsonObject {
            put("functionCall", buildJsonObject {
                put("id", "call-1")
                put("name", "memory_read")
            })
        }
        val frame2Signature = buildJsonObject {
            put("functionCall", buildJsonObject {
                put("id", "call-1")
                put("name", "memory_read")
                put("args", buildJsonObject { put("path", "notes.md") })
            })
            put("thoughtSignature", "later-frame-signature")
        }
        val messages = decodeTurn(
            history = listOf(UIMessage.user("Read notes")),
            responseId = "resp-split-sig",
            listOf(frame1Start, functionCall("call-2", "save_weather")),
            listOf(frame2Signature),
        )

        val contents = invokeBuildContents(messages)
        assertEquals(listOf("user", "model", "user"), contents.roles())
        val modelParts = contents.partsAt(1)
        assertEquals(2, modelParts.size)
        assertEquals("call-1", modelParts[0].jsonObject["functionCall"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("later-frame-signature", modelParts[0].jsonObject["thoughtSignature"]?.jsonPrimitive?.content)
        assertEquals("call-2", modelParts[1].jsonObject["functionCall"]!!.jsonObject["id"]!!.jsonPrimitive.content)
    }

    private fun invokeBuildContents(messages: List<UIMessage>): JsonArray {
        val method = GoogleProvider::class.java.getDeclaredMethod("buildContents", List::class.java)
        method.isAccessible = true
        return method.invoke(provider, messages) as JsonArray
    }

    private val searchCall =
        parseObject("""{
        "toolCall":{"id":"search-1","toolType":"GOOGLE_SEARCH_WEB","args":{"queries":["weather"]}},
        "thoughtSignature":"search-call-signature"
    }""")

    private val searchResult =
        parseObject("""{
        "toolResponse":{"id":"search-1","toolType":"GOOGLE_SEARCH_WEB","response":{"result":"sunny"}},
        "thoughtSignature":"search-result-signature"
    }""")

    private fun functionCall(id: String, name: String, signature: String? = null) = buildJsonObject {
        put("functionCall", buildJsonObject {
            put("id", id)
            put("name", name)
            put("args", buildJsonObject {})
        })
        signature?.let { put("thoughtSignature", it) }
    }

    private fun parseObject(data: String) = json.parseToJsonElement(data).jsonObject

    private fun JsonArray.roles() = map { it.jsonObject["role"]!!.jsonPrimitive.content }

    private fun JsonArray.partsAt(index: Int) = this[index].jsonObject["parts"]!!.jsonArray

    private fun JsonArray.responseIdsAt(index: Int) = partsAt(index).map {
        it.jsonObject["functionResponse"]!!.jsonObject["id"]!!.jsonPrimitive.content
    }

    private fun decodeTurn(
        history: List<UIMessage>,
        responseId: String,
        vararg frames: List<JsonObject>,
    ): List<UIMessage> {
        val model = toolModel(tools = setOf(BuiltInTools.Search))
        val decoder = GoogleStreamDecoder(responseId, model.modelId)
        val handler = StreamChunkHandler(model)
        var messages = history
        for (parts in frames) {
            val event = SseEvent(data = json.encodeToString(buildJsonObject {
                putJsonArray("candidates") {
                    add(buildJsonObject {
                        put("content", buildJsonObject { put("parts", JsonArray(parts)) })
                    })
                }
            }))
            decoder.accept(event).chunks.forEach { messages = handler.handle(messages, it) }
        }
        decoder.onClosed().forEach { messages = handler.handle(messages, it) }

        return messages.dropLast(1) + messages.last().withToolOutputs()
    }

    private fun UIMessage.withToolOutputs() = copy(parts = parts.map { part ->
        if (part is UIMessagePart.Tool && !part.isExecuted) {
            part.copy(output = listOf(UIMessagePart.Text("sunny")))
        } else {
            part
        }
    })

    private fun toolModel(tools: Set<BuiltInTools> = emptySet()) = Model(
        modelId = "gemini-3.7-flash",
        abilities = listOf(ModelAbility.TOOL),
        tools = tools,
    )

    private fun testTool() = Tool(
        name = "save_weather",
        description = "Save weather information",
        execute = { emptyList() },
    )
}
