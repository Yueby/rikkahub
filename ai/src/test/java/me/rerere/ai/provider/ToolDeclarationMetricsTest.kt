package me.rerere.ai.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.providers.openai.ChatCompletionsAPI
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolDeclarationMetricsTest {
    private val params = TextGenerationParams(Model(modelId = "test"))

    @Test
    fun chatMeasuresFinalCustomToolsWithoutChangingRequestOrSerializedParams() {
        val api = ChatCompletionsAPI(OkHttpClient(), KeyRoulette.default())
        val tools = Json.parseToJsonElement(
            """[{"function":{"name":"a","description":"查询"}},{"function":{"name":"b","description":"查询"}}]""",
        )
        val original = params.copy(customBody = listOf(CustomBody("tools", tools)))
        val reports = mutableListOf<ToolDeclarationMetrics>()
        val observed = original.copy(onToolDeclarations = { reports.add(it) })
        assertEquals(json.encodeToString(original), json.encodeToString(observed))
        for (stream in listOf(false, true)) {
            fun body(request: TextGenerationParams) = api.buildChatCompletionRequest(
                listOf(UIMessage.user("question")),
                request,
                ProviderSetting.OpenAI(),
                stream,
            )
            assertEquals(json.encodeToString(body(original)), json.encodeToString(body(observed)))
        }
        val bytes = tools.toString().encodeToByteArray().size
        assertEquals(List(2) { ToolDeclarationMetrics(2, bytes, (bytes + 3) / 4, 1) }, reports)
    }

    @Test
    fun countsNestedFunctionsAndBuiltInsButIgnoresSchemaDescriptions() {
        val nested = measure(
            """{"tools":[{"functionDeclarations":[
                {"name":"a","description":"same","parameters":{"description":"same"}},
                {"name":"b","description":"same"},{"name":"c","description":"same"}
            ]},{"googleSearch":{}},{"urlContext":{}}]}""",
        )
        assertEquals(5, nested?.count)
        assertEquals(2, nested?.duplicateDescriptionCount)
        val flat = measure(
            """{"tools":[{"description":"a","input_schema":{}},{"type":"function","description":"a"},
                {"type":"web_search"},{"description":""},{"description":""}]}""",
        )
        assertEquals(5, flat?.count)
        assertEquals(1, flat?.duplicateDescriptionCount)
    }

    @Test
    fun distinguishesOmittedArrayFromEmptyOrMalformedOverrides() {
        assertEquals(ToolDeclarationMetrics(0, 0, 0, 0), measure("{}"))
        assertEquals(ToolDeclarationMetrics(0, 2, 1, 0), measure("""{"tools":[]}"""))
        assertNull(measure("""{"tools":"bad"}"""))
        assertNull(measure("""{"tools":[null]}"""))
        assertNull(measure("""{"tools":[{"function":42}]}"""))
        assertNull(measure("""{"tools":[{"functionDeclarations":[false]}]}"""))
    }

    private fun measure(body: String): ToolDeclarationMetrics? {
        var result: ToolDeclarationMetrics? = null
        val request = params.copy(onToolDeclarations = { result = it })
        request.reportToolDeclarations(Json.parseToJsonElement(body).jsonObject)
        return result
    }
}
