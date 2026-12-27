package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.toLocalString
import me.rerere.search.ScrapedResult
import me.rerere.search.SearchService
import me.rerere.search.SearchServiceOptions
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock
import kotlin.uuid.Uuid

fun createSearchTools(settings: Settings): Set<Tool> {
    val options = settings.searchServices.getOrElse(settings.searchServiceSelected) { SearchServiceOptions.DEFAULT }
    val service = SearchService.getService(options)
    val scrapeSchema = service.scrapingParameters(options) as? InputSchema.Obj
    val verify = if (scrapeSchema != null) " or verify the source with scrape_web" else ""
    return buildSet {
        add(
            Tool(
                name = "search_web",
                description = """
                    Search for current facts, news or verification. Today is ${LocalDate.now().toLocalString(true)}.
                    Use focused keywords and relevant supported date/domain filters. Prefer primary sources.
                    Check title, URL, publishedDate and content. Rank and retrievedAt do not establish publication date.
                    For missing dates, absent primary sources or conflicting evidence, refine the search$verify.
                    After each supported sentence add one or more `[citation,domain](id)` using items[].id. Omit unused citations.
                    When helpful, embed 2–4 relevant images, usually first, as `![](url)` using only unchanged images[] URLs.
                """.trimIndent(),
                parameters = { service.parameters(options) },
                execute = {
                    val result = service.search(
                        params = it.jsonObject,
                        commonOptions = settings.searchCommonOptions,
                        serviceOptions = options,
                    ).getOrThrow().copy(retrievedAt = Clock.System.now().toString())
                    val results =
                        JsonInstantPretty.encodeToJsonElement(result).jsonObject.let { json ->
                            val map = json.toMutableMap()
                            map["items"] =
                                JsonArray(map["items"]!!.jsonArray.mapIndexed { index, item ->
                                    JsonObject(item.jsonObject.toMutableMap().apply {
                                        put("id", JsonPrimitive(Uuid.random().toString().take(6)))
                                        put("index", JsonPrimitive(index + 1))
                                    })
                                })
                            JsonObject(map)
                        }
                    listOf(UIMessagePart.Text(results.toString()))
                }
            )
        )

        if (scrapeSchema != null) {
            add(createScrapeTool(scrapeSchema) { params ->
                service.scrape(params, settings.searchCommonOptions, options).getOrThrow()
            })
        }
    }
}

internal fun createScrapeTool(schema: InputSchema.Obj, fetch: suspend (JsonObject) -> ScrapedResult): Tool {
    val parameters = schema.copy(properties = buildJsonObject {
        schema.properties.forEach { (key, value) -> put(key, value) }
        putTextWindowProperties()
    })
    // 仅本轮续读复用最近一次抓取。首次读取仍遵循提供方的时效参数。
    val recent = AtomicReference<Pair<JsonObject, ScrapedResult>?>()
    return Tool(
        name = "scrape_web",
        description = "Read requested pages or verify insufficient snippets. For long content, repeat the same " +
            "request with offset=nextOffset across urls[].content in order.",
        parameters = { parameters },
        execute = {
            val args = it.jsonObject
            val window = TextWindow.from(args)
            val params = JsonObject(args - "offset" - "limit")
            val cached = recent.get()?.takeIf { window.offset > 0 && it.first == params }?.second
            val result = cached ?: fetch(params).copy(retrievedAt = Clock.System.now().toString()).also { result ->
                val totalChars = result.urls.sumOf { it.content.length.toLong() }
                recent.set(if (totalChars <= 1_048_576) params to result else null)
            }
            listOf(UIMessagePart.Text(result.page(window)))
        },
    )
}

private fun ScrapedResult.page(window: TextWindow): String {
    val total = urls.sumOf { it.content.length }
    return window.render { limit ->
        var start = window.offset.coerceAtMost(total)
        var base = 0
        var copied = 0
        var finished = false
        val pages = urls.map { page ->
            val text = page.content
            val skip = (start - base).coerceIn(0, text.length)
            val from = text.textBoundary(skip)
            start -= skip - from
            base += text.length
            val end = if (finished) from else text.pageEnd(from, limit - copied)
            copied += end - from
            finished = finished || end < text.length || copied >= limit
            page.copy(content = text.substring(from, end))
        }
        val payload = JsonInstantPretty.encodeToJsonElement(copy(urls = pages)).jsonObject
        val end = start + copied
        if (start == 0 && end == total) return@render payload
        buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("offset", start)
            put("totalLength", total)
            if (end < total) put("nextOffset", end)
        }
    }
}
