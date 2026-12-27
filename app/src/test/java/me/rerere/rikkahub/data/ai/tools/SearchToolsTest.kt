package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.InputSchema
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.search.ScrapedResult
import me.rerere.search.ScrapedResultMetadata
import me.rerere.search.ScrapedResultUrl
import me.rerere.search.SearchServiceOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchToolsTest {
    @Test
    fun `exa search tool exposes optional evidence parameters`() {
        val settings = Settings(
            searchServices = listOf(SearchServiceOptions.ExaOptions()),
            searchServiceSelected = 0,
        )
        val searchTool = createSearchTools(settings).single { it.name == "search_web" }
        val schema = searchTool.parameters() as InputSchema.Obj

        assertEquals(listOf("query"), schema.required)
        assertTrue(schema.properties.containsKey("startPublishedDate"))
        assertTrue(schema.properties.containsKey("endPublishedDate"))
        assertTrue(schema.properties.containsKey("includeDomains"))
        assertTrue(schema.properties.containsKey("excludeDomains"))
        assertTrue(schema.properties.containsKey("maxAgeHours"))
        assertTrue(searchTool.description.contains("scrape_web"))
        assertTrue(searchTool.description.contains("[citation,domain](id)"))
        assertTrue(searchTool.description.contains("images[]"))
    }

    @Test
    fun `search without scraper does not suggest an unavailable tool`() {
        val settings = Settings(searchServices = listOf(SearchServiceOptions.BraveOptions()), searchServiceSelected = 0)
        val tool = createSearchTools(settings).single()
        assertEquals("search_web", tool.name)
        assertFalse(tool.description.contains("scrape_web"))
    }

    @Test
    fun `exa scrape tool keeps url required and freshness optional`() {
        val settings = Settings(
            searchServices = listOf(SearchServiceOptions.ExaOptions()),
            searchServiceSelected = 0,
        )
        val scrapeTool = createSearchTools(settings).single { it.name == "scrape_web" }
        val schema = scrapeTool.parameters() as InputSchema.Obj

        assertEquals(listOf("url"), schema.required)
        assertTrue(schema.properties.containsKey("maxAgeHours"))
        assertTrue(schema.properties.containsKey("offset"))
        assertTrue(schema.properties.containsKey("limit"))
    }

    @Test
    fun `scrape continuation reuses only matching requests and preserves metadata and Unicode`() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val tool = createScrapeTool(InputSchema.Obj(JsonObject(emptyMap()))) { args ->
            calls += args
            ScrapedResult(listOf(
                ScrapedResultUrl("a", "ab🌍", ScrapedResultMetadata(publishedDate = "2025-05-02")),
                ScrapedResultUrl("b", "cd"),
            ))
        }
        suspend fun read(offset: Int, age: Int = 2): JsonObject {
            val args = Json.parseToJsonElement("""{"urls":["a","b"],"maxAgeHours":$age,"offset":$offset,"limit":3}""")
            return Json.parseToJsonElement((tool.execute(args).single() as UIMessagePart.Text).text).jsonObject
        }
        fun JsonObject.content() = getValue("urls").jsonArray.joinToString("") {
            it.jsonObject.getValue("content").jsonPrimitive.content
        }
        val first = read(0)
        assertEquals("ab", first.content())
        assertEquals("2", first["nextOffset"].toString())
        assertTrue(first.toString().contains("2025-05-02"))
        val second = read(2)
        assertEquals("🌍c", second.content())
        assertEquals(first["retrievedAt"], second["retrievedAt"])
        val last = read(5)
        assertEquals("d", last.content())
        assertFalse("nextOffset" in last)
        assertEquals(Json.parseToJsonElement("""{"urls":["a","b"],"maxAgeHours":2}"""), calls.single())
        read(2, age = 0)
        read(0, age = 0)
        assertEquals(3, calls.size)
    }
}
