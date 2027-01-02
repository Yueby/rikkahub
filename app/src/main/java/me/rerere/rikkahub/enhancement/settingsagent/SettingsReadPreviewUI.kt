package me.rerere.rikkahub.enhancement.settingsagent

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Package
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.message.tools.ToolQueryLine
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.theme.semanticColors
import java.text.NumberFormat
import java.util.Locale

private const val MAX_PREVIEW_LIST_ITEMS = 12
private const val MAX_PREVIEW_FIELDS = 14
private const val MAX_SCHEMA_FIELDS = 16
private const val MAX_OVERVIEW_INLINE_NAMES = 6
private const val COLLAPSED_TEXT_MAX_LINES = 10
private const val COLLAPSED_TEXT_MAX_CHARS = 520
private const val MAX_HIGHLIGHT_HITS = 12
private const val READ_REDACTED_LABEL = "已脱敏"

internal data class ReadTextHit(
    val windowOffset: Int,
    val text: String,
    val matchRanges: List<IntRange>,
)

internal fun redactElementForReadPreview(element: JsonElement): JsonElement =
    redactFreeTextInJson(redactJson(element))

internal fun isSensitiveSettingsLeaf(path: String, value: JsonElement?): Boolean {
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (text != null && (text.isRedactedPatchValue() || text.containsRedactionMarker())) {
        return true
    }
    val segments = runCatching { parseSettingsPath(path.trim()) }.getOrNull() ?: return true
    val keys = segments.filterIsInstance<PathSegment.Key>().map { it.name }
    if (keys.any { isSensitiveKey(it) || isHeaders(it) || it.equals("customBodies", true) || it.contains("secret", true) }) {
        return true
    }
    return isSensitiveSettingsPath(path) && value !is JsonObject && value !is JsonArray
}

internal fun parseReadTextHits(
    page: JsonObject?,
    rawQuery: String?,
    ignoreCase: Boolean = false,
): List<ReadTextHit> {
    val hits = page?.get("hits") as? JsonArray ?: return emptyList()
    val query = rawQuery?.takeIf { it.isNotEmpty() }
    val safeQuery = query?.let(::redactFreeTextSecrets)
    return hits.mapNotNull { item ->
        val obj = item.jsonObjectOrNull ?: return@mapNotNull null
        val rawText = obj.readString("text") ?: return@mapNotNull null
        val windowOffset = obj.readInt("offset") ?: 0
        val redactedText = redactFreeTextSecrets(rawText)
        val ranges = computeHitHighlightRanges(
            rawText = rawText,
            redactedText = redactedText,
            windowOffset = windowOffset,
            rawQuery = query,
            safeQuery = safeQuery,
            matchOffsets = obj["matchOffsets"] as? JsonArray,
            ignoreCase = ignoreCase,
        )
        ReadTextHit(
            windowOffset = windowOffset,
            text = redactedText,
            matchRanges = ranges,
        )
    }
}

private fun computeHitHighlightRanges(
    rawText: String,
    redactedText: String,
    windowOffset: Int,
    rawQuery: String?,
    safeQuery: String?,
    matchOffsets: JsonArray?,
    ignoreCase: Boolean,
): List<IntRange> {
    if (rawQuery.isNullOrEmpty() || safeQuery.isNullOrEmpty() || redactedText.isEmpty()) return emptyList()
    val ranges = mutableListOf<IntRange>()
    if (redactedText == rawText && safeQuery == rawQuery && !matchOffsets.isNullOrEmpty()) {
        for (offsetEl in matchOffsets) {
            val absOffset = offsetEl.jsonPrimitiveOrNull?.intOrNull ?: continue
            val relStart = absOffset - windowOffset
            if (relStart !in 0 until redactedText.length) continue
            val relEnd = (relStart + rawQuery.length).coerceAtMost(redactedText.length)
            if (relEnd <= relStart) continue
            val safeStart = redactedText.safeTextBoundary(relStart)
            val safeEnd = redactedText.safeTextBoundary(relEnd, forward = true)
            if (safeEnd <= safeStart) continue
            if (redactedText.substring(safeStart, safeEnd).equals(rawQuery, ignoreCase = ignoreCase)) {
                ranges += safeStart until safeEnd
            }
            if (ranges.size >= MAX_HIGHLIGHT_HITS) break
        }
    } else if (!safeQuery.containsRedactionMarker()) {
        var cursor = 0
        while (cursor < redactedText.length && ranges.size < MAX_HIGHLIGHT_HITS) {
            val found = redactedText.indexOf(safeQuery, cursor, ignoreCase = ignoreCase)
            if (found < 0) break
            val end = (found + safeQuery.length).coerceAtMost(redactedText.length)
            if (end > found) {
                ranges += found until end
                cursor = end
            } else {
                break
            }
        }
    }
    return mergeOverlappingRanges(ranges)
}

private fun mergeOverlappingRanges(ranges: List<IntRange>): List<IntRange> {
    if (ranges.size <= 1) return ranges
    val sorted = ranges.sortedBy { it.first }
    val merged = mutableListOf<IntRange>()
    for (range in sorted) {
        val prev = merged.lastOrNull()
        if (prev != null && range.first <= prev.last + 1) {
            merged[merged.lastIndex] = prev.first..maxOf(prev.last, range.last)
        } else {
            merged += range
        }
    }
    return merged
}

internal fun formatHighlightedSnippet(
    text: String,
    ranges: List<IntRange>,
    highlightStyle: SpanStyle,
): AnnotatedString {
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        for (range in ranges) {
            val start = range.first.coerceIn(cursor, text.length)
            val end = (range.last + 1).coerceIn(start, text.length)
            if (start > cursor) {
                append(text.substring(cursor, start))
            }
            if (end > start) {
                withStyle(highlightStyle) {
                    append(text.substring(start, end))
                }
            }
            cursor = end
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}

internal fun formatInjectionPositionLabel(raw: String?): String? = when (raw?.lowercase()) {
    "before_system_prompt" -> "系统提示词之前"
    "after_system_prompt" -> "系统提示词之后"
    "top_of_chat" -> "对话最开头"
    "bottom_of_chat" -> "最新消息之前"
    "at_depth" -> "按深度注入"
    else -> null
}

internal fun formatInjectionRoleLabel(raw: String?): String? = when (raw?.lowercase()) {
    "system" -> "系统"
    "user" -> "用户"
    "assistant" -> "助手"
    else -> null
}

// ---------- settings_get ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsGetReadBody(context: ToolUIContext) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    val result = context.content?.jsonObjectOrNull
    val path = result?.readString("path")
        ?: result?.readString("editPath")
        ?: context.arguments.editStrField("path")
    val rawQuery = context.arguments.editStrField("query")?.takeIf { it.isNotEmpty() }
    val safeQuery = rawQuery?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }

    if (!context.tool.isExecuted || result == null || result.isEmpty()) {
        ReadPendingRequestNotice(
            target = path?.let { resolveReadTargetLabel(it, result, rawQuery) },
            query = safeQuery,
        )
        return
    }

    val settings = LocalSettings.current
    val resources = LocalResources.current
    val targetLabel = path?.let { resolveReadTargetLabel(it, result, rawQuery) }
    val truncated = result.readBool("truncated") == true
    val hasMore = result.readBool("hasMore") == true
    val nestedPreviewed = result.readBool("nestedStringsPreviewed") == true
    val total = result.readInt("total")?.takeIf { it >= 0 }
    val offset = result.readInt("offset")?.takeIf { it >= 0 } ?: 0
    val length = result.readInt("length")?.takeIf { it >= 0 }
    val matches = countTextPageMatches(result)
    val value = result["value"]
    val isSensitiveLeaf = path != null && isSensitiveSettingsLeaf(path, value)
    val metaText = listOfNotNull(
        when {
            matches != null -> stringResource(R.string.ex_agent_match_count, matches)
            total != null -> stringResource(R.string.ex_agent_total_settings, total)
            length != null -> stringResource(R.string.ex_agent_character_count, length)
            else -> null
        },
        if (hasMore && rawQuery == null && result["hits"] !is JsonArray) "还有更多未加载" else null,
        if (nestedPreviewed) "长文本已节选" else null,
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (targetLabel != null || safeQuery != null || metaText.isNotEmpty() || truncated) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (targetLabel != null) {
                    ToolTargetLine(
                        target = targetLabel,
                        maxLines = Int.MAX_VALUE,
                    )
                }
                if (safeQuery != null) {
                    ToolQueryLine(query = safeQuery, maxLines = Int.MAX_VALUE)
                }
                if (metaText.isNotEmpty() || truncated) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (metaText.isNotEmpty()) {
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (truncated) {
                            WarningPill(text = "结果已截断")
                        }
                    }
                }
            }
        }

        when {
            truncated && value == null -> {
                ReadNoticeCard(
                    headline = "返回内容超过上限，已截断",
                    detail = buildString {
                        if (total != null) append("共 ${formatReadInt(total)} 项")
                        if (offset > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("起始偏移 ${formatReadInt(offset)}")
                        }
                        if (isNotEmpty()) append("。")
                        append("可缩小读取路径或查看下方原始调用详情。")
                    },
                )
            }

            isSensitiveLeaf -> {
                ReadNoticeCard(
                    headline = PATCH_DETAIL_REDACTED_NOTICE,
                    detail = "为避免凭证泄露，敏感字段内容不在此处展开。",
                )
            }

            value is JsonPrimitive && value.isString && (matches != null || length != null || result["hits"] is JsonArray) -> {
                val hits = remember(result, rawQuery) {
                    parseReadTextHits(result, rawQuery, ignoreCase = false)
                }
                val text = remember(value) { redactFreeTextSecrets(value.content) }
                val nextHitsOffset = result.readInt("nextHitsOffset")
                val hasRedactedText = text.containsRedactionMarker()
                if (result["hits"] is JsonArray) {
                    ReadTextHitsSection(
                        hits = hits,
                        safeQuery = safeQuery ?: "",
                        totalLength = length,
                        hasMore = nextHitsOffset != null,
                        hasRedacted = hasRedactedText,
                        monospace = false,
                    )
                } else {
                    ReadPagedTextSection(
                        text = text,
                        offset = offset,
                        totalLength = length ?: text.length,
                        hasMore = hasMore,
                        hasRedacted = hasRedactedText,
                        monospace = false,
                        emptyMetaLabel = "本次仅读取字段元信息",
                    )
                }
            }

            value is JsonObject -> {
                val safeObj = remember(value) {
                    redactElementForReadPreview(value) as? JsonObject ?: JsonObject(emptyMap())
                }
                SettingsGetObjectSection(
                    path = path.orEmpty(),
                    obj = safeObj,
                    settings = settings,
                    resources = resources,
                )
            }

            value is JsonArray -> {
                val safeArr = remember(value) {
                    redactElementForReadPreview(value) as? JsonArray ?: JsonArray(emptyList())
                }
                SettingsGetArraySection(
                    path = path.orEmpty(),
                    items = safeArr,
                    total = total,
                    offset = offset,
                    hasMore = hasMore,
                    settings = settings,
                    resources = resources,
                )
            }

            value != null -> {
                val safeVal = remember(value) { redactElementForReadPreview(value) }
                val formatted = remember(safeVal, path, settings, resources.configuration.locales) {
                    formatSettingsReadScalarValue(path, safeVal, settings, resources)
                }
                ReadValueCard(
                    label = "当前值",
                    value = formatted,
                )
            }

            else -> {
                ReadNoticeCard(
                    headline = "未返回可展示的结构化内容",
                    detail = "可展开下方原始调用详情查看完整响应。",
                )
            }
        }
    }
}

@Composable
private fun resolveReadTargetLabel(path: String, result: JsonObject?, query: String?): ToolTargetLabel? {
    val settings = LocalSettings.current
    val resources = LocalResources.current
    val target = remember(path, result, query, settings) {
        resolveSettingsReadTarget(path, result, query, settings)
    }
    if (target != null) {
        val primary = target.name ?: target.position
        val field = target.label?.let { resId -> resources.getString(resId) }
        when {
            primary != null -> return ToolTargetLabel(primary = primary, secondary = field)
            field != null -> return ToolTargetLabel(primary = field)
        }
    }
    val schema = settingsSchemaTitle(path) { resources.getString(it) } ?: return null
    return if (" · " in schema) {
        ToolTargetLabel(
            primary = schema.substringBeforeLast(" · "),
            secondary = schema.substringAfterLast(" · "),
        )
    } else {
        ToolTargetLabel(primary = schema)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsGetObjectSection(
    path: String,
    obj: JsonObject,
    settings: Settings,
    resources: Resources,
) {
    val entries = obj["entries"] as? JsonArray
    val isLorebook = entries != null && (path.startsWith("/lorebooks") || "description" in obj)
    if (isLorebook) {
        LorebookObjectReadCards(obj = obj, entries = entries)
        return
    }

    val isInjectionOrPrompt = "content" in obj && (
        "position" in obj || "priority" in obj || "injectDepth" in obj || "keywords" in obj ||
            path.startsWith("/modeInjections") || path.startsWith("/quickMessages") || "/entries" in path
        )
    if (isInjectionOrPrompt) {
        PromptObjectReadCards(obj = obj)
        return
    }

    val isAssistant = "systemPrompt" in obj && ("temperature" in obj || "chatModelId" in obj || "localTools" in obj)
    if (isAssistant) {
        AssistantObjectReadCards(path = path, obj = obj, settings = settings, resources = resources)
        return
    }

    GenericSettingsObjectReadCards(path = path, obj = obj, settings = settings, resources = resources)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookObjectReadCards(
    obj: JsonObject,
    entries: JsonArray,
) {
    val unnamedEntry = stringResource(R.string.prompt_page_unnamed_entry)
    val description = obj.readString("description")?.trim()?.takeIf { it.isNotEmpty() }
    val enabled = obj.readBool("enabled")
    val visibleEntries = remember(entries) { entries.take(MAX_PREVIEW_LIST_ITEMS) }
    val overflow = (entries.size - visibleEntries.size).coerceAtLeast(0)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (enabled != null) {
                        EnabledStatusPill(enabled = enabled)
                    }
                    Text(
                        text = "共 ${formatReadInt(entries.size)} 个条目",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (description != null) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (visibleEntries.isEmpty()) {
            ReadNoticeCard(headline = "暂无世界书条目", detail = null)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visibleEntries.fastForEachIndexed { index, element ->
                    val entry = element.jsonObjectOrNull ?: return@fastForEachIndexed
                    val entryName = entry.readString("name")?.trim()?.takeIf { it.isNotEmpty() } ?: unnamedEntry
                    val entryEnabled = entry.readBool("enabled")
                    val constant = entry.readBool("constantActive") == true
                    val priority = entry.readInt("priority")
                    val position = formatInjectionPositionLabel(entry.readString("position"))
                    val keywords = entry.readStringList("keywords").ifEmpty { entry.readStringList("keys") }
                    val content = entry.readString("content")?.trim()?.takeIf { it.isNotEmpty() }
                    val shape = cardGroupItemShape(index, visibleEntries.size)

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = shape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = entryName,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (entryEnabled != null) {
                                    EnabledStatusPill(enabled = entryEnabled)
                                }
                            }
                            val entryMeta = listOfNotNull(
                                if (priority != null && priority != 0) "${stringResource(R.string.prompt_page_priority_label)} $priority" else null,
                                position,
                            ).joinToString(" · ")
                            if (constant || entryMeta.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (constant) {
                                        StatusPill(
                                            text = stringResource(R.string.prompt_page_constant_active),
                                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                        )
                                    }
                                    if (entryMeta.isNotEmpty()) {
                                        Text(
                                            text = entryMeta,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            if (keywords.isNotEmpty()) {
                                Text(
                                    text = "${stringResource(R.string.prompt_page_keywords_label)}：${keywords.take(8).joinToString("、")}" +
                                        if (keywords.size > 8) " 等 ${keywords.size} 项" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (content != null) {
                                ExpandableReadTextBlock(
                                    text = content,
                                    monospace = false,
                                    collapsedMaxLines = 4,
                                    collapsedMaxChars = 220,
                                )
                            }
                        }
                    }
                }
            }
            if (overflow > 0) {
                Text(
                    text = "另有 ${formatReadInt(overflow)} 个条目未展开，可查看下方原始调用详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromptObjectReadCards(obj: JsonObject) {
    val enabled = obj.readBool("enabled")
    val constant = obj.readBool("constantActive") == true
    val priority = obj.readInt("priority")
    val position = formatInjectionPositionLabel(obj.readString("position"))
    val role = formatInjectionRoleLabel(obj.readString("role"))
    val depth = obj.readInt("injectDepth")
    val keywords = obj.readStringList("keywords").ifEmpty { obj.readStringList("keys") }
    val content = obj.readString("content")

    val hasMeta = enabled != null || constant || priority != null || position != null || role != null ||
        (depth != null && (depth > 0 || obj.readString("position")?.equals("at_depth", true) == true)) ||
        keywords.isNotEmpty()
    val cardCount = (if (hasMeta) 1 else 0) + (if (content != null) 1 else 0)
    var cardIdx = 0

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (hasMeta) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(cardIdx++, cardCount.coerceAtLeast(1)),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val promptMeta = listOfNotNull(
                        priority?.let { "${stringResource(R.string.prompt_page_priority_label)} $it" },
                        position,
                        role?.let { "${stringResource(R.string.prompt_page_injection_role)} · $it" },
                        if (depth != null && (depth > 0 || obj.readString("position")?.equals("at_depth", true) == true)) {
                            "${stringResource(R.string.prompt_page_inject_depth)} $depth"
                        } else null,
                    ).joinToString(" · ")
                    if (enabled != null || constant || promptMeta.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (enabled != null) {
                                EnabledStatusPill(enabled = enabled)
                            }
                            if (constant) {
                                StatusPill(
                                    text = stringResource(R.string.prompt_page_constant_active),
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                            if (promptMeta.isNotEmpty()) {
                                Text(
                                    text = promptMeta,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (keywords.isNotEmpty()) {
                        Text(
                            text = "${stringResource(R.string.prompt_page_keywords_label)}：${keywords.take(10).joinToString("、")}" +
                                if (keywords.size > 10) " 等 ${keywords.size} 项" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (content != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(cardIdx, cardCount.coerceAtLeast(1)),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_agent_path_content),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.ex_agent_character_count, content.length),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (content.isEmpty()) {
                        Text(
                            text = stringResource(R.string.tool_ui_list_files_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        ExpandableReadTextBlock(
                            text = content,
                            monospace = false,
                            collapsedMaxLines = COLLAPSED_TEXT_MAX_LINES,
                            collapsedMaxChars = COLLAPSED_TEXT_MAX_CHARS,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantObjectReadCards(
    path: String,
    obj: JsonObject,
    settings: Settings,
    resources: Resources,
) {
    val kvRows = remember(path, obj, settings, resources.configuration.locales) {
        buildList {
            obj["chatModelId"]?.let { el ->
                val formatted = formatPatchValue(resources, settings, "/assistants/0/chatModelId", el.toString())
                add(resources.getString(R.string.ex_agent_path_chat_model_id) to formatted)
            }
            obj["reasoningLevel"]?.let { el ->
                val formatted = formatPatchValue(resources, settings, "/assistants/0/reasoningLevel", el.toString())
                add(resources.getString(R.string.ex_agent_path_reasoning_level) to formatted)
            }
            obj["temperature"]?.jsonPrimitiveOrNull?.contentOrNull?.let {
                add(resources.getString(R.string.ex_agent_path_temperature) to it)
            }
            obj["topP"]?.jsonPrimitiveOrNull?.contentOrNull?.let {
                add("Top P" to it)
            }
            obj.readInt("contextMessageSize")?.let {
                add(resources.getString(R.string.ex_agent_path_context_message_size) to formatReadInt(it))
            }
            obj.readInt("maxTokens")?.let {
                add(resources.getString(R.string.assistant_page_max_tokens) to formatReadInt(it))
            }
            obj.readBool("enableMemory")?.let {
                add("记忆" to if (it) "开启" else "关闭")
            }
            obj.readBool("enableWebSearch")?.let {
                add("联网搜索" to if (it) "开启" else "关闭")
            }
            (obj["lorebookIds"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let {
                add(resources.getString(R.string.ex_agent_path_lorebooks) to "已绑定 ${it.size} 项")
            }
            (obj["modeInjectionIds"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let {
                add(resources.getString(R.string.ex_agent_path_mode_injections) to "已绑定 ${it.size} 项")
            }
            (obj["enabledExtensionIds"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let {
                add("扩展脚本" to "已启用 ${it.size} 个")
            }
            (obj["regexes"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let {
                add(resources.getString(R.string.ex_agent_path_regexes) to "共 ${it.size} 条")
            }
        }
    }
    val systemPrompt = obj.readString("systemPrompt")?.takeIf { it.isNotBlank() }
    val cardCount = (if (kvRows.isNotEmpty()) 1 else 0) + (if (systemPrompt != null) 1 else 0)
    var cardIdx = 0

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (kvRows.isNotEmpty()) {
            KeyValueReadCard(
                rows = kvRows,
                shape = cardGroupItemShape(cardIdx++, cardCount.coerceAtLeast(1)),
            )
        }
        if (systemPrompt != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(cardIdx, cardCount.coerceAtLeast(1)),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_agent_path_system_prompt),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.ex_agent_character_count, systemPrompt.length),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ExpandableReadTextBlock(
                        text = systemPrompt,
                        monospace = false,
                        collapsedMaxLines = COLLAPSED_TEXT_MAX_LINES,
                        collapsedMaxChars = COLLAPSED_TEXT_MAX_CHARS,
                    )
                }
            }
        }
    }
}

@Composable
private fun GenericSettingsObjectReadCards(
    path: String,
    obj: JsonObject,
    settings: Settings,
    resources: Resources,
) {
    val hasFriendlyName = !obj.readString("name").isNullOrBlank() || !obj.readString("title").isNullOrBlank()
    val kvRows = mutableListOf<Pair<String, String>>()
    val longBlocks = mutableListOf<Pair<String, String>>()

    for ((key, child) in obj) {
        if (key == "id" && hasFriendlyName) continue
        val childPath = if (path.isBlank() || path == "/") "/$key" else "$path/$key"
        val label = readObjectFieldLabel(childPath, key, resources)
        if (isSensitiveKey(key) || isHeaders(key) || key.equals("customBodies", true) || key.contains("secret", true)) {
            kvRows += label to READ_REDACTED_LABEL
            continue
        }
        if (child is JsonPrimitive && child.isString) {
            val text = child.content
            if (text.isRedactedPatchValue() || text.containsRedactionMarker()) {
                kvRows += label to READ_REDACTED_LABEL
            } else if (text.length > 90 || '\n' in text) {
                longBlocks += label to text
            } else {
                kvRows += label to formatSettingsReadScalarValue(childPath, child, settings, resources)
            }
        } else {
            kvRows += label to formatSettingsReadScalarValue(childPath, child, settings, resources)
        }
    }

    val visibleRows = kvRows.take(MAX_PREVIEW_FIELDS)
    val overflow = (kvRows.size - visibleRows.size).coerceAtLeast(0)
    val visibleBlocks = longBlocks.take(3)
    val cardCount = (if (visibleRows.isNotEmpty()) 1 else 0) + visibleBlocks.size
    var cardIdx = 0

    if (cardCount == 0) {
        ReadNoticeCard(headline = "空对象", detail = null)
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (visibleRows.isNotEmpty()) {
            KeyValueReadCard(
                rows = visibleRows,
                shape = cardGroupItemShape(cardIdx++, cardCount),
                footerText = if (overflow > 0) "另有 ${formatReadInt(overflow)} 项字段，可展开下方原始调用详情查看" else null,
            )
        }
        visibleBlocks.forEach { (label, text) ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(cardIdx++, cardCount),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ExpandableReadTextBlock(
                        text = text,
                        monospace = false,
                        collapsedMaxLines = 6,
                        collapsedMaxChars = 320,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsGetArraySection(
    path: String,
    items: JsonArray,
    total: Int?,
    offset: Int,
    hasMore: Boolean,
    settings: Settings,
    resources: Resources,
) {
    if (items.isEmpty()) {
        ReadNoticeCard(headline = "暂无项目", detail = null)
        return
    }

    val allPrimitives = remember(items) { items.all { it is JsonPrimitive || it is JsonNull } }
    if (allPrimitives) {
        val visible = items.take(MAX_PREVIEW_LIST_ITEMS * 2)
        val overflow = (items.size - visible.size).coerceAtLeast(0)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    visible.forEachIndexed { idx, el ->
                        val itemPath = "$path/$idx"
                        val text = formatSettingsReadScalarValue(itemPath, el, settings, resources)
                        StatusPill(
                            text = text,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (overflow > 0 || hasMore) {
                    val moreText = buildArrayOverflowText(overflow, total, offset + items.size, hasMore)
                    if (moreText != null) {
                        Text(
                            text = moreText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    val visible = remember(items) { items.take(MAX_PREVIEW_LIST_ITEMS) }
    val overflow = (items.size - visible.size).coerceAtLeast(0)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            visible.fastForEachIndexed { index, element ->
                val shape = cardGroupItemShape(index, visible.size)
                val obj = element.jsonObjectOrNull
                val title = obj?.let {
                    it.readString("name")
                        ?: it.readString("title")
                        ?: it.readString("displayName")
                        ?: it.readString("modelId")
                        ?: it.readString("type")
                }?.trim()?.takeIf { it.isNotEmpty() } ?: "#${offset + index + 1}"
                val enabled = obj?.readBool("enabled")
                val metaParts = remember(obj) {
                    if (obj == null) emptyList() else buildList {
                        (obj["entries"] as? JsonArray)?.let { add("${it.size} 个条目") }
                        (obj["models"] as? JsonArray)?.let { add("${it.size} 个模型") }
                        obj.readInt("priority")?.takeIf { it != 0 }?.let { add("优先级 $it") }
                        formatInjectionPositionLabel(obj.readString("position"))?.let { add(it) }
                        obj.readString("version")?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                    }
                }
                val excerpt = obj?.let {
                    it.readString("description")
                        ?: it.readString("content")
                        ?: it.readString("systemPrompt")
                }?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (enabled != null) {
                                EnabledStatusPill(enabled = enabled)
                            }
                        }
                        if (metaParts.isNotEmpty()) {
                            Text(
                                text = metaParts.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (excerpt != null) {
                            Text(
                                text = excerpt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        val moreText = buildArrayOverflowText(overflow, total, offset + items.size, hasMore)
        if (moreText != null) {
            Text(
                text = moreText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

private fun buildArrayOverflowText(
    localOverflow: Int,
    total: Int?,
    loadedEnd: Int,
    hasMore: Boolean,
): String? = when {
    localOverflow > 0 && hasMore && total != null ->
        "已展示部分结果，当前页另有 ${formatReadInt(localOverflow)} 项，总计 ${formatReadInt(total)} 项"
    localOverflow > 0 ->
        "另有 ${formatReadInt(localOverflow)} 项未展开，可查看下方原始调用详情"
    hasMore && total != null ->
        "当前已返回前 ${formatReadInt(loadedEnd)} / ${formatReadInt(total)} 项，后续项未加载"
    hasMore ->
        "还有更多未加载项"
    else -> null
}

// ---------- settings_overview ----------

private data class OverviewGroupCard(
    val title: String,
    val totalCount: Int,
    val items: List<String>,
    val remaining: Int,
)

@Composable
internal fun SettingsOverviewReadBody(context: ToolUIContext) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    val obj = context.content?.jsonObjectOrNull
    if (!context.tool.isExecuted || obj == null || obj.isEmpty()) {
        ReadPendingRequestNotice(target = stringResource(R.string.ex_agent_read_overview), query = null)
        return
    }

    val safeObj = remember(obj) { redactElementForReadPreview(obj) as? JsonObject ?: JsonObject(emptyMap()) }
    val sections = safeObj["sections"] as? JsonObject
    val extensionCount = safeObj.readInt("extensionCount")
    val skillCount = safeObj.readInt("skillCount")
    val snapshots = safeObj["snapshots"] as? JsonArray

    val groups = remember(safeObj, sections, extensionCount, skillCount, snapshots) {
        buildList {
            fun sectionTotal(key: String, fallback: Int): Int =
                (sections?.get(key) as? JsonObject)?.readInt("count") ?: fallback

            fun addNamedGroup(key: String, title: String, detailOf: (JsonObject) -> String? = { null }) {
                val arr = safeObj[key] as? JsonArray ?: return
                val total = sectionTotal(key, arr.size)
                if (total == 0 && arr.isEmpty()) return
                val labels = arr.take(MAX_OVERVIEW_INLINE_NAMES).mapNotNull { el ->
                    val item = el.jsonObjectOrNull ?: return@mapNotNull null
                    val name = item.readString("name")?.takeIf { it.isNotBlank() }
                        ?: item.readString("id")?.take(8)
                        ?: return@mapNotNull null
                    val detail = detailOf(item)
                    if (detail != null) "$name ($detail)" else name
                }
                add(
                    OverviewGroupCard(
                        title = title,
                        totalCount = total,
                        items = labels,
                        remaining = (total - labels.size).coerceAtLeast(0),
                    )
                )
            }

            addNamedGroup("assistants", "助手")
            addNamedGroup("lorebooks", "世界书") { item ->
                item.readInt("entryCount")?.let { "$it 条" }
            }
            addNamedGroup("modeInjections", "模式注入")
            addNamedGroup("quickMessages", "快捷消息")
            addNamedGroup("providers", "服务商") { item ->
                item.readInt("modelCount")?.let { "$it 模型" }
            }
            addNamedGroup("mcpServers", "MCP 服务器")
            addNamedGroup("customThemes", "自定义主题")

            val extensionsArr = safeObj["extensions"] as? JsonArray
            val extTotal = extensionCount ?: extensionsArr?.size ?: 0
            if (extTotal > 0 || !extensionsArr.isNullOrEmpty()) {
                val names = extensionsArr.orEmpty().take(MAX_OVERVIEW_INLINE_NAMES).mapNotNull { el ->
                    val item = el.jsonObjectOrNull ?: return@mapNotNull null
                    val name = item.readString("name")?.takeIf { it.isNotBlank() } ?: item.readString("id") ?: return@mapNotNull null
                    val enabled = item.readBool("enabled")
                    if (enabled == false) "$name (已停用)" else name
                }
                add(OverviewGroupCard("扩展脚本", extTotal, names, (extTotal - names.size).coerceAtLeast(0)))
            }

            val skillsArr = safeObj["skills"] as? JsonArray
            val sTotal = skillCount ?: skillsArr?.size ?: 0
            if (sTotal > 0 || !skillsArr.isNullOrEmpty()) {
                val names = skillsArr.orEmpty().take(MAX_OVERVIEW_INLINE_NAMES).mapNotNull { el ->
                    el.jsonObjectOrNull?.readString("name")?.takeIf { it.isNotBlank() }
                }
                add(OverviewGroupCard("技能", sTotal, names, (sTotal - names.size).coerceAtLeast(0)))
            }

            if (!snapshots.isNullOrEmpty()) {
                val labels = snapshots.take(3).mapNotNull { el ->
                    val item = el.jsonObjectOrNull ?: return@mapNotNull null
                    val summary = item.readString("summary")?.takeIf { it.isNotBlank() }
                    val shortId = item.readString("id")?.take(8)
                    listOfNotNull(shortId?.let { "#$it" }, summary).joinToString(" ").ifBlank { null }
                }
                add(OverviewGroupCard("最近快照", snapshots.size, labels, (snapshots.size - labels.size).coerceAtLeast(0)))
            }
        }
    }

    val overviewMeta = listOfNotNull(
        sections?.size?.let { stringResource(R.string.ex_agent_section_count, it) },
        extensionCount?.let { stringResource(R.string.ex_agent_extension_count, it) },
        skillCount?.let { stringResource(R.string.ex_agent_skill_count, it) },
        safeObj.readInt("automationTaskCount")?.let { stringResource(R.string.ex_agent_automation_count, it) },
        snapshots?.size?.let { stringResource(R.string.ex_agent_overview_snapshot_count, it) },
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (overviewMeta.isNotEmpty()) {
            Text(
                text = overviewMeta,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (groups.isEmpty()) {
            ReadNoticeCard(headline = "当前概览无可展示条目", detail = "可展开下方原始调用详情查看。")
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                groups.fastForEachIndexed { index, group ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = cardGroupItemShape(index, groups.size),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = group.title,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${formatReadInt(group.totalCount)} 项",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (group.items.isNotEmpty()) {
                                val summary = group.items.joinToString(" · ") +
                                    if (group.remaining > 0) " · +${formatReadInt(group.remaining)}" else ""
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- settings_schema ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSchemaReadBody(context: ToolUIContext) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    val obj = context.content?.jsonObjectOrNull
    val path = context.arguments.editStrField("path").orEmpty()
    val resources = LocalResources.current
    val targetLabel = remember(path, resources.configuration.locales) {
        if (path.isBlank()) resources.getString(R.string.ex_agent_path_global)
        else settingsSchemaTitle(path) { resources.getString(it) } ?: redactFreeTextSecrets(path)
    }

    if (!context.tool.isExecuted || obj == null || obj.isEmpty()) {
        ReadPendingRequestNotice(target = targetLabel, query = null)
        return
    }

    val kind = obj.readString("kind")
    val nullable = obj.readBool("nullable") == true
    val properties = obj["properties"] as? JsonObject
    val values = obj["values"] as? JsonArray
    val variants = obj["variants"] as? JsonObject
    val itemsSchema = obj["items"] as? JsonObject
    val anyOf = obj["anyOf"] as? JsonArray

    val kindLabel = formatSchemaKindLabel(kind ?: if (anyOf != null) "ANY_OF" else null)
    val schemaMeta = listOfNotNull(
        kindLabel,
        properties?.size?.let { "$it 个字段" },
        values?.size?.let { "$it 个可选值" },
        variants?.size?.let { "$it 个变体" },
        anyOf?.size?.let { "$it 种类型" },
        if (nullable) "可为空" else null,
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolTargetLine(
                target = ToolTargetLabel(primary = targetLabel),
                maxLines = Int.MAX_VALUE,
            )
            if (schemaMeta.isNotEmpty()) {
                Text(
                    text = schemaMeta,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        when {
            properties != null -> {
                val entries = properties.entries.toList()
                val visible = entries.take(MAX_SCHEMA_FIELDS)
                val overflow = (entries.size - visible.size).coerceAtLeast(0)
                val rows = visible.map { (fieldName, schemaEl) ->
                    val fieldObj = schemaEl.jsonObjectOrNull
                    val fieldKind = formatSchemaKindLabel(fieldObj?.readString("kind")) ?: "值"
                    val suffix = buildList {
                        add(fieldKind)
                        if (fieldObj?.readBool("optional") == true) add("可选")
                        if (fieldObj?.readBool("nullable") == true) add("可空")
                    }.joinToString(" · ")
                    fieldName to suffix
                }
                KeyValueReadCard(
                    rows = rows,
                    shape = RoundedCornerShape(20.dp),
                    monospaceKeys = true,
                    footerText = if (overflow > 0) "另有 ${formatReadInt(overflow)} 个字段，可展开下方原始调用详情查看" else null,
                )
            }

            values != null -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        values.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }.forEach { enumVal ->
                            MonospaceChip(text = enumVal)
                        }
                    }
                }
            }

            variants != null -> {
                val rows = variants.entries.map { (name, variantEl) ->
                    val propCount = (variantEl.jsonObjectOrNull?.get("properties") as? JsonObject)?.size
                    name to if (propCount != null) "$propCount 个字段" else "变体"
                }
                KeyValueReadCard(rows = rows, shape = RoundedCornerShape(20.dp), monospaceKeys = true)
            }

            itemsSchema != null -> {
                val itemKind = formatSchemaKindLabel(itemsSchema.readString("kind")) ?: "元素"
                val itemPropCount = (itemsSchema["properties"] as? JsonObject)?.size
                ReadValueCard(
                    label = "列表元素类型",
                    value = if (itemPropCount != null) "$itemKind（$itemPropCount 个字段）" else itemKind,
                )
            }

            else -> {
                obj.readString("serialName")?.let { serialName ->
                    ReadValueCard(label = "类型定义", value = serialName.substringAfterLast('.'))
                }
            }
        }
    }
}

private fun formatSchemaKindLabel(kind: String?): String? = when (kind?.uppercase()) {
    "CLASS", "OBJECT" -> "对象"
    "LIST" -> "列表"
    "MAP" -> "映射"
    "ENUM" -> "枚举"
    "SEALED" -> "多态对象"
    "ANY_OF" -> "联合类型"
    "STRING" -> "文本"
    "BOOLEAN" -> "布尔"
    "INT", "LONG", "SHORT", "BYTE" -> "整数"
    "FLOAT", "DOUBLE" -> "数值"
    else -> kind
}

// ---------- extension_get ----------

private const val MAX_INLINE_FILE_TREE_ITEMS = 8

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionGetReadBody(context: ToolUIContext) {
    val error = friendlyExtensionErrorText(context.content)
    if (error != null) {
        ToolErrorBanner(error)
        return
    }
    val obj = context.content?.jsonObjectOrNull
    val rawQuery = context.arguments.editStrField("query")?.takeIf { it.isNotEmpty() }
    val safeQuery = rawQuery?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }

    if (!context.tool.isExecuted || obj == null || obj.isEmpty()) {
        ReadPendingRequestNotice(target = compactExtensionTarget(context), query = safeQuery)
        return
    }

    val listItems = obj["extensions"] as? JsonArray
    if (listItems != null) {
        ExtensionListReadSection(obj = obj, items = listItems)
        return
    }

    val targetLabel = remember(context.arguments, context.content) { compactExtensionTarget(context) }
    val manifest = obj["manifest"] as? JsonObject
    val version = manifest?.readString("version")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
    val description = manifest?.readString("description")?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() }
    val kind = obj.readString("kind") ?: manifest?.readString("kind")
    val isLibrary = kind.equals("library", ignoreCase = true)
    val moduleMode = obj.readString("moduleMode") ?: manifest?.readString("moduleMode")
    val relativePath = (obj.readString("relativePath") ?: context.arguments.editStrField("relativePath"))
        ?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val entry = (obj.readString("entry") ?: manifest?.readString("entry"))
        ?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val fileCount = obj.readInt("fileCount")?.takeIf { it >= 0 }
    val directoryCount = obj.readInt("directoryCount")?.takeIf { it >= 0 }
    val fileTree = obj["fileTree"] as? JsonArray
    val nextTreeOffset = obj.readInt("nextTreeOffset")
    val lockedLibraryCount = obj.readInt("lockedLibraryCount")?.takeIf { it >= 0 }
    val lockedLibraries = obj["lockedLibraries"] as? JsonArray
    val nextLibraryOffset = obj.readInt("nextLibraryOffset")
    val searchResults = obj["searchResults"] as? JsonArray
    val nextSearchOffset = obj.readInt("nextSearchOffset")
    val enabled = obj.readBool("enabled")
    val redacted = obj.readBool("redacted") == true
    val source = obj["source"] as? JsonObject
    val sourceLength = source?.readInt("length")?.takeIf { it >= 0 }
    val sourceOffset = source?.readInt("offset")?.takeIf { it >= 0 } ?: 0
    val sourceHasMore = source?.readBool("hasMore") == true
    val nextHitsOffset = source?.readInt("nextHitsOffset")
    val projectSearchMatches = countExtensionProjectSearchMatches(obj)
    val matches = projectSearchMatches ?: countTextPageMatches(source)
    val capabilities = (manifest?.get("capabilities") as? JsonArray)
        .orEmpty()
        .mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.takeIf(String::isNotBlank) }
    val permissions = manifest?.get("permissions") as? JsonObject
    val kvEnabled = permissions?.readBool("kv") == true
    val allowedDomains = (permissions?.get("allowedDomains") as? JsonArray)
        .orEmpty()
        .mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.let(::redactFreeTextSecrets)?.takeIf(String::isNotBlank) }
    val imageDomains = permissions?.previewExtensionDomains("allowedImageDomains")?.takeIf { it.isNotEmpty() }
    val backgroundHttp = permissions?.readBool("allowBackgroundHttp")?.takeIf { it }
    val kvKeysCount = (obj["kvKeys"] as? JsonArray)?.size
    val sourceMeta = listOfNotNull(
        when {
            matches != null -> stringResource(R.string.ex_agent_match_count, matches)
            sourceLength != null -> stringResource(R.string.ex_agent_character_count, sourceLength)
            else -> null
        },
        fileCount?.takeIf { it > 1 || (directoryCount ?: 0) > 0 }?.let { count ->
            val dirText = directoryCount?.takeIf { it > 0 }?.let { " / $it 个目录" }.orEmpty()
            "$count 个文件$dirText"
        },
        lockedLibraryCount?.takeIf { it > 0 }?.let { "锁定 $it 个公共库" },
    ).joinToString(" · ").ifBlank { null }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (targetLabel != null || version != null || enabled != null || safeQuery != null ||
            sourceMeta != null || redacted || relativePath != null || isLibrary || moduleMode != null
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (targetLabel != null || version != null || enabled != null || isLibrary) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (targetLabel != null) {
                            ToolTargetLine(
                                target = ToolTargetLabel(
                                    primary = targetLabel,
                                    secondary = version?.let { "v$it" },
                                ),
                                maxLines = Int.MAX_VALUE,
                                modifier = Modifier.weight(1f),
                            )
                        } else if (version != null) {
                            Text(
                                text = "v$version",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (isLibrary) {
                            StatusPill(
                                text = "公共库",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        } else if (enabled != null) {
                            EnabledStatusPill(enabled = enabled)
                        }
                    }
                }
                if (moduleMode != null || relativePath != null || entry != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        moduleMode?.let { mode ->
                            StatusPill(
                                text = if (mode.equals("esm", true)) "ESM" else "Classic",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        relativePath?.let { path ->
                            val label = if (entry != null && path == entry) "入口：$path" else "文件：$path"
                            MonospaceChip(text = label)
                        }
                        if (entry != null && entry != relativePath) {
                            MonospaceChip(text = "入口：$entry")
                        }
                    }
                }
                if (safeQuery != null) {
                    ToolQueryLine(query = safeQuery, maxLines = Int.MAX_VALUE)
                }
                if (sourceMeta != null || redacted) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (sourceMeta != null) {
                            Text(
                                text = sourceMeta,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (redacted) {
                            WarningPill(text = "源码含已脱敏内容")
                        }
                    }
                }
            }
        }

        if (description != null || capabilities.isNotEmpty() || kvEnabled || allowedDomains.isNotEmpty() ||
            imageDomains != null || backgroundHttp != null || (kvKeysCount != null && kvKeysCount > 0)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (description != null) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (capabilities.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.ex_agent_capabilities, capabilities.joinToString(", ")),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (kvEnabled || (kvKeysCount != null && kvKeysCount > 0)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (kvEnabled) {
                                StatusPill(
                                    text = stringResource(R.string.ex_agent_kv_permission),
                                    containerColor = MaterialTheme.semanticColors.warning.container,
                                    contentColor = MaterialTheme.semanticColors.warning.foreground,
                                )
                            }
                            if (kvKeysCount != null && kvKeysCount > 0) {
                                Text(
                                    text = "KV 键 $kvKeysCount 项",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (allowedDomains.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Internet,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = stringResource(R.string.ex_agent_domain_permissions, allowedDomains.joinToString(", ")),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    ExtensionImageAndBackgroundGrants(imageDomains, backgroundHttp)
                }
            }
        }

        if (!searchResults.isNullOrEmpty()) {
            ExtensionProjectSearchResultsSection(
                searchResults = searchResults,
                rawQuery = rawQuery,
                nextSearchOffset = nextSearchOffset,
            )
        }

        if (!fileTree.isNullOrEmpty() && (fileTree.size > 1 || (directoryCount ?: 0) > 0 || (entry != null && entry != "main.js"))) {
            ExtensionProjectFileTreeSection(
                fileTree = fileTree,
                fileCount = fileCount,
                directoryCount = directoryCount,
                entry = entry,
                currentPath = relativePath,
                nextTreeOffset = nextTreeOffset,
            )
        }

        if (!lockedLibraries.isNullOrEmpty()) {
            ExtensionProjectLockedLibrariesSection(
                lockedLibraries = lockedLibraries,
                totalCount = lockedLibraryCount ?: lockedLibraries.size,
                nextLibraryOffset = nextLibraryOffset,
            )
        }

        if (source != null) {
            if (source["hits"] is JsonArray) {
                if (searchResults.isNullOrEmpty()) {
                    val hits = remember(source, rawQuery) {
                        parseReadTextHits(source, rawQuery, ignoreCase = false)
                    }
                    ReadTextHitsSection(
                        hits = hits,
                        safeQuery = safeQuery ?: "",
                        totalLength = sourceLength,
                        hasMore = nextHitsOffset != null,
                        hasRedacted = redacted,
                        monospace = true,
                    )
                }
            } else {
                val text = remember(source) { redactFreeTextSecrets(source.readString("text").orEmpty()) }
                ReadPagedTextSection(
                    text = text,
                    offset = sourceOffset,
                    totalLength = sourceLength ?: text.length,
                    hasMore = sourceHasMore,
                    hasRedacted = redacted || text.containsRedactionMarker(),
                    monospace = true,
                    emptyMetaLabel = "本次仅读取脚本元信息",
                )
            }
        }
    }
}

@Composable
private fun ExtensionProjectSearchResultsSection(
    searchResults: JsonArray,
    rawQuery: String?,
    nextSearchOffset: Int?,
) {
    val visible = remember(searchResults) { searchResults.take(MAX_PREVIEW_LIST_ITEMS) }
    val overflow = (searchResults.size - visible.size).coerceAtLeast(0)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "项目搜索命中（${searchResults.size} 个文件）" +
                if (nextSearchOffset != null) " · 还有更多文件未加载" else "",
            style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            visible.fastForEachIndexed { index, el ->
                val item = el.jsonObjectOrNull ?: return@fastForEachIndexed
                val path = item.readString("relativePath")?.let(::redactFreeTextSecrets) ?: return@fastForEachIndexed
                val hits = remember(item, rawQuery) {
                    parseReadTextHits(item, rawQuery, ignoreCase = false)
                }
                val matchCount = countTextPageMatches(item) ?: hits.size
                val fileHasMore = item.readInt("nextHitsOffset") != null

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = cardGroupItemShape(index, visible.size),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.File01,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = path,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = Int.MAX_VALUE,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(R.string.ex_agent_match_count, matchCount),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        hits.take(4).forEach { hit ->
                            HighlightedReadBox(
                                hit = hit,
                                monospace = true,
                                showOffset = hits.size > 1 || hit.windowOffset > 0,
                            )
                        }
                        if (fileHasMore) {
                            Text(
                                text = "该文件还有更多匹配未加载",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        if (overflow > 0) {
            Text(
                text = "另有 ${formatReadInt(overflow)} 个命中文件未展开，可查看下方原始调用详情",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun ExtensionProjectFileTreeSection(
    fileTree: JsonArray,
    fileCount: Int?,
    directoryCount: Int?,
    entry: String?,
    currentPath: String?,
    nextTreeOffset: Int?,
) {
    var expanded by remember(fileTree) { mutableStateOf(fileTree.size <= MAX_INLINE_FILE_TREE_ITEMS) }
    val visible = if (expanded) fileTree else fileTree.take(MAX_INLINE_FILE_TREE_ITEMS)
    val overflow = (fileTree.size - MAX_INLINE_FILE_TREE_ITEMS).coerceAtLeast(0)
    val headerMeta = listOfNotNull(
        fileCount?.let { "$it 个文件" },
        directoryCount?.takeIf { it > 0 }?.let { "$it 个目录" },
    ).joinToString(" · ")

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "项目文件树",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (headerMeta.isNotEmpty()) {
                    Text(
                        text = headerMeta,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            visible.forEach { el ->
                val item = el.jsonObjectOrNull ?: return@forEach
                val path = item.readString("relativePath")?.let(::redactFreeTextSecrets) ?: return@forEach
                val isDir = item.readBool("isDirectory") == true
                val isEntry = !isDir && entry != null && path == entry
                val isCurrent = !isDir && currentPath != null && path == currentPath && !isEntry

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (isDir) HugeIcons.Folder01 else HugeIcons.File01,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (isEntry) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (isDir) "$path/" else path,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (isEntry || isCurrent) FontWeight.Medium else FontWeight.Normal,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = Int.MAX_VALUE,
                        modifier = Modifier.weight(1f),
                    )
                    if (isEntry) {
                        StatusPill(
                            text = "入口",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else if (isCurrent) {
                        StatusPill(
                            text = "当前",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (overflow > 0) {
                Text(
                    text = if (expanded) "收起文件树" else "展开其余 $overflow 项",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.End)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            if (nextTreeOffset != null) {
                Text(
                    text = "还有更多文件树条目未加载（treeOffset $nextTreeOffset）",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ExtensionProjectLockedLibrariesSection(
    lockedLibraries: JsonArray,
    totalCount: Int,
    nextLibraryOffset: Int?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "已锁定公共库（$totalCount）",
            style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            lockedLibraries.fastForEachIndexed { index, el ->
                val lib = el.jsonObjectOrNull ?: return@fastForEachIndexed
                val id = lib.readString("id")?.let(::redactFreeTextSecrets) ?: return@fastForEachIndexed
                val version = lib.readString("version")?.let(::redactFreeTextSecrets)
                val digest = lib.readString("digest")?.let(::redactFreeTextSecrets)
                val libEntry = lib.readString("entry")?.let(::redactFreeTextSecrets)

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = cardGroupItemShape(index, lockedLibraries.size),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Package,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                            Text(
                                text = "@lib/$id",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            version?.let {
                                Text(
                                    text = "v$it",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        val meta = listOfNotNull(
                            libEntry?.let { "入口 $it" },
                            digest?.let { "摘要 ${formatShortDigest(it)}" },
                        ).joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = Int.MAX_VALUE,
                            )
                        }
                    }
                }
            }
        }
        if (nextLibraryOffset != null) {
            Text(
                text = "还有更多已锁定公共库未加载（libraryOffset $nextLibraryOffset）",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExtensionListReadSection(obj: JsonObject, items: JsonArray) {
    val total = obj.readInt("total") ?: items.size
    val offset = obj.readInt("offset") ?: 0
    val hasMore = obj.readBool("hasMore") == true
    val visible = remember(items) { items.take(MAX_PREVIEW_LIST_ITEMS) }
    val overflow = (items.size - visible.size).coerceAtLeast(0)

    val listMeta = listOfNotNull(
        stringResource(R.string.ex_agent_total_extensions, total),
        if (hasMore) "还有更多未加载" else null,
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = listMeta,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (visible.isEmpty()) {
            ReadNoticeCard(headline = "未安装扩展脚本", detail = null)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visible.fastForEachIndexed { index, el ->
                    val item = el.jsonObjectOrNull ?: return@fastForEachIndexed
                    val name = item.readString("name")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
                        ?: item.readString("id")?.let(::redactFreeTextSecrets)
                        ?: "#${offset + index + 1}"
                    val id = item.readString("id")?.let(::redactFreeTextSecrets)
                    val version = item.readString("version")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
                    val itemKind = item.readString("kind")
                    val itemIsLibrary = itemKind.equals("library", ignoreCase = true)
                    val itemMode = item.readString("moduleMode")
                    val enabled = item.readBool("enabled")

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = cardGroupItemShape(index, visible.size),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (itemIsLibrary) {
                                    StatusPill(
                                        text = "公共库",
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                } else if (enabled != null) {
                                    EnabledStatusPill(enabled = enabled)
                                }
                            }
                            val subMeta = listOfNotNull(
                                id,
                                version?.let { "v$it" },
                                if (itemMode.equals("esm", true)) "ESM" else null,
                            ).joinToString(" · ")
                            if (subMeta.isNotEmpty()) {
                                Text(
                                    text = subMeta,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            val moreText = buildArrayOverflowText(overflow, total, offset + items.size, hasMore)
            if (moreText != null) {
                Text(
                    text = moreText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

// ---------- skill_get ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SkillGetReadBody(context: ToolUIContext) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    val obj = context.content?.jsonObjectOrNull
    val rawQuery = context.arguments.editStrField("query")?.takeIf { it.isNotEmpty() }
    val safeQuery = rawQuery?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }

    if (!context.tool.isExecuted || obj == null || obj.isEmpty()) {
        ReadPendingRequestNotice(target = compactSkillTarget(context), query = safeQuery)
        return
    }

    val listItems = obj["skills"] as? JsonArray
    if (listItems != null) {
        SkillListReadSection(obj = obj, items = listItems)
        return
    }

    val targetLabel = remember(context.arguments, context.content) { compactSkillTarget(context) }
    val skillObj = obj["skill"] as? JsonObject
    val description = skillObj?.readString("description")?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() }
    val builtin = skillObj?.readBool("builtin")
    val redacted = obj.readBool("redacted") == true
    val contentPage = obj["content"] as? JsonObject
    val contentLength = contentPage?.readInt("length")?.takeIf { it >= 0 }
    val contentOffset = contentPage?.readInt("offset")?.takeIf { it >= 0 } ?: 0
    val contentHasMore = contentPage?.readBool("hasMore") == true
    val nextHitsOffset = contentPage?.readInt("nextHitsOffset")
    val matches = countTextPageMatches(contentPage)
    val builtinLabel = builtin?.let { if (it) "内置技能" else "用户技能" }
    val contentMeta = when {
        matches != null -> stringResource(R.string.ex_agent_match_count, matches)
        contentLength != null -> stringResource(R.string.ex_agent_character_count, contentLength)
        else -> null
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (targetLabel != null || builtinLabel != null || safeQuery != null || contentMeta != null || redacted) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (targetLabel != null) {
                    ToolTargetLine(
                        target = ToolTargetLabel(primary = targetLabel, secondary = builtinLabel),
                        maxLines = Int.MAX_VALUE,
                    )
                } else if (builtinLabel != null) {
                    Text(
                        text = builtinLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (safeQuery != null) {
                    ToolQueryLine(query = safeQuery, maxLines = Int.MAX_VALUE)
                }
                if (contentMeta != null || redacted) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (contentMeta != null) {
                            Text(
                                text = contentMeta,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (redacted) {
                            WarningPill(text = "内容含已脱敏字段")
                        }
                    }
                }
            }
        }

        if (description != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }

        if (contentPage != null) {
            if (contentPage["hits"] is JsonArray) {
                val hits = remember(contentPage, rawQuery) {
                    parseReadTextHits(contentPage, rawQuery, ignoreCase = false)
                }
                ReadTextHitsSection(
                    hits = hits,
                    safeQuery = safeQuery ?: "",
                    totalLength = contentLength,
                    hasMore = nextHitsOffset != null,
                    hasRedacted = redacted,
                    monospace = false,
                )
            } else {
                val text = remember(contentPage) { redactFreeTextSecrets(contentPage.readString("text").orEmpty()) }
                ReadPagedTextSection(
                    text = text,
                    offset = contentOffset,
                    totalLength = contentLength ?: text.length,
                    hasMore = contentHasMore,
                    hasRedacted = redacted || text.containsRedactionMarker(),
                    monospace = false,
                    emptyMetaLabel = "本次仅读取技能元信息",
                )
            }
        }
    }
}

@Composable
private fun SkillListReadSection(obj: JsonObject, items: JsonArray) {
    val total = obj.readInt("total") ?: items.size
    val offset = obj.readInt("offset") ?: 0
    val hasMore = obj.readBool("hasMore") == true
    val visible = remember(items) { items.take(MAX_PREVIEW_LIST_ITEMS) }
    val overflow = (items.size - visible.size).coerceAtLeast(0)

    val skillListMeta = listOfNotNull(
        stringResource(R.string.ex_agent_total_skills, total),
        if (hasMore) "还有更多未加载" else null,
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = skillListMeta,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (visible.isEmpty()) {
            ReadNoticeCard(headline = "暂无可用技能", detail = null)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visible.fastForEachIndexed { index, el ->
                    val item = el.jsonObjectOrNull ?: return@fastForEachIndexed
                    val name = item.readString("name")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
                        ?: "#${offset + index + 1}"
                    val description = item.readString("description")?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() }
                    val builtin = item.readBool("builtin")

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = cardGroupItemShape(index, visible.size),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (builtin != null) {
                                    Text(
                                        text = if (builtin) "内置" else "用户",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (description != null) {
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            val moreText = buildArrayOverflowText(overflow, total, offset + items.size, hasMore)
            if (moreText != null) {
                Text(
                    text = moreText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

// ---------- lorebook_search ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LorebookSearchReadBody(context: ToolUIContext) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    val args = context.arguments.jsonObjectOrNull
    val settings = LocalSettings.current
    val scopedBook = remember(args, settings.lorebooks) {
        val selector = args?.readString("lorebook_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return@remember null
        val resolved = runCatching { settings.lorebooks.resolveAgentLorebook(selector) }.getOrNull()
        cleanCompactTargetName(resolved?.name) ?: cleanCompactTargetName(selector)
    }
    val rawQuery = args?.readString("query")?.trim()?.takeIf { it.isNotEmpty() }
    val safeQuery = rawQuery?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
    val includeContent = args?.readBool("include_content") == true
    val result = context.content?.jsonObjectOrNull

    if (!context.tool.isExecuted || result == null || result.isEmpty()) {
        ReadPendingRequestNotice(target = scopedBook, query = safeQuery)
        return
    }

    val books = (result["lorebooks"] as? JsonArray).orEmpty()
    val entriesArray = result["entries"] as? JsonArray
    val entries = entriesArray.orEmpty()
    val hitCount = countLorebookSearchMatches(entriesArray)
    val hasMore = result.readBool("hasMore") == true
    val hasMoreBooks = result.readBool("hasMoreLorebooks") == true
    val truncated = result.readBool("truncated") == true
    val unnamedEntry = stringResource(R.string.prompt_page_unnamed_entry)

    val searchMeta = listOfNotNull(
        if (hitCount > 0 || (includeContent && safeQuery != null)) {
            stringResource(R.string.ex_agent_match_count, hitCount)
        } else null,
        stringResource(R.string.ex_agent_lorebook_search_result, books.size, entries.size),
        if (hasMore || hasMoreBooks) "还有更多结果未加载" else null,
    ).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (scopedBook != null) {
                ToolTargetLine(
                    target = ToolTargetLabel(primary = scopedBook),
                    maxLines = Int.MAX_VALUE,
                )
            }
            if (safeQuery != null) {
                ToolQueryLine(query = safeQuery, maxLines = Int.MAX_VALUE)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = searchMeta,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (truncated) {
                    WarningPill(text = "结果已截断")
                }
            }
        }

        when {
            entries.isNotEmpty() -> {
                val visibleEntries = remember(entries) { entries.take(MAX_PREVIEW_LIST_ITEMS) }
                val overflow = (entries.size - visibleEntries.size).coerceAtLeast(0)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    visibleEntries.fastForEachIndexed { index, element ->
                        val entry = element.jsonObjectOrNull ?: return@fastForEachIndexed
                        val bookName = entry.readString("lorebookName")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
                        val entryName = entry.readString("name")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() } ?: unnamedEntry
                        val headline = listOfNotNull(bookName, entryName).joinToString(" / ")
                        val enabled = entry.readBool("enabled")
                        val constant = entry.readBool("constantActive") == true
                        val priority = entry.readInt("priority")
                        val contentChars = entry.readInt("contentChars")
                        val entryTruncated = entry.readBool("truncated") == true
                        val keywords = entry.readStringList("keywords").map(::redactFreeTextSecrets)
                        val hits = remember(entry, rawQuery) {
                            parseReadTextHits(entry, rawQuery, ignoreCase = true)
                        }
                        val preview = entry.readString("contentPreview")?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = cardGroupItemShape(index, visibleEntries.size),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = headline,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (enabled != null) {
                                        EnabledStatusPill(enabled = enabled)
                                    }
                                }

                                val entryMeta = listOfNotNull(
                                    if (priority != null && priority != 0) "${stringResource(R.string.prompt_page_priority_label)} $priority" else null,
                                    contentChars?.let { stringResource(R.string.ex_agent_character_count, it) },
                                ).joinToString(" · ")
                                if (constant || entryMeta.isNotEmpty() || entryTruncated) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (constant) {
                                            StatusPill(
                                                text = stringResource(R.string.prompt_page_constant_active),
                                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                            )
                                        }
                                        if (entryMeta.isNotEmpty()) {
                                            Text(
                                                text = entryMeta,
                                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (entryTruncated) {
                                            WarningPill(text = "该条目已截断")
                                        }
                                    }
                                }

                                if (keywords.isNotEmpty()) {
                                    Text(
                                        text = "${stringResource(R.string.prompt_page_keywords_label)}：${keywords.take(8).joinToString("、")}" +
                                            if (keywords.size > 8) " 等 ${keywords.size} 项" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                if (hits.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        hits.take(4).forEach { hit ->
                                            HighlightedReadBox(
                                                hit = hit,
                                                monospace = false,
                                                showOffset = hits.size > 1 || hit.windowOffset > 0,
                                            )
                                        }
                                    }
                                } else if (preview != null) {
                                    ExpandableReadTextBlock(
                                        text = preview,
                                        monospace = false,
                                        collapsedMaxLines = 4,
                                        collapsedMaxChars = 240,
                                    )
                                }
                            }
                        }
                    }
                }
                if (overflow > 0) {
                    Text(
                        text = stringResource(R.string.ex_agent_lorebook_more_entries, overflow),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            books.isNotEmpty() -> {
                val visibleBooks = remember(books) { books.take(MAX_PREVIEW_LIST_ITEMS) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (safeQuery != null) {
                        Text(
                            text = "未命中符合「$safeQuery」的条目，已匹配以下世界书：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        visibleBooks.fastForEachIndexed { index, el ->
                            val book = el.jsonObjectOrNull ?: return@fastForEachIndexed
                            val name = book.readString("lorebookName")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.prompt_page_unnamed_lorebook)
                            val bookEnabled = book.readBool("lorebookEnabled")
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = cardGroupItemShape(index, visibleBooks.size),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (bookEnabled != null) {
                                        EnabledStatusPill(enabled = bookEnabled)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                ReadNoticeCard(
                    headline = if (safeQuery != null) "未找到匹配「$safeQuery」的条目" else "未找到匹配的世界书或条目",
                    detail = null,
                )
            }
        }
    }
}

// ---------- Shared Read Preview Primitives ----------

@Composable
private fun ReadTextHitsSection(
    hits: List<ReadTextHit>,
    safeQuery: String,
    totalLength: Int?,
    hasMore: Boolean,
    hasRedacted: Boolean,
    monospace: Boolean,
) {
    if (hits.isEmpty()) {
        ReadNoticeCard(
            headline = if (safeQuery.isNotBlank()) "未找到匹配「$safeQuery」的内容" else "未找到匹配内容",
            detail = totalLength?.let { "目标正文共 ${formatReadInt(it)} 字符。" },
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            hits.fastForEachIndexed { index, hit ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = cardGroupItemShape(index, hits.size),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (hits.size > 1 || hit.windowOffset > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (hits.size > 1) "匹配片段 #${index + 1}" else "匹配上下文",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "第 ${formatReadInt(hit.windowOffset + 1)} 字起",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HighlightedReadBox(
                            hit = hit,
                            monospace = monospace,
                            showOffset = false,
                        )
                    }
                }
            }
        }

        if (hasMore || hasRedacted) {
            val note = listOfNotNull(
                if (hasMore) "还有更多匹配未显示" else null,
                if (hasRedacted) "内容含已脱敏字段" else null,
            ).joinToString(" · ")
            Text(
                text = note,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun HighlightedReadBox(
    hit: ReadTextHit,
    monospace: Boolean,
    showOffset: Boolean,
) {
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightStyle = remember(highlightBg, highlightFg) {
        SpanStyle(
            background = highlightBg,
            color = highlightFg,
            fontWeight = FontWeight.SemiBold,
        )
    }
    val annotated = remember(hit.text, hit.matchRanges, highlightStyle) {
        formatHighlightedSnippet(hit.text, hit.matchRanges, highlightStyle)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showOffset) {
            Text(
                text = "第 ${formatReadInt(hit.windowOffset + 1)} 字起",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = annotated,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            } else {
                MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp)
            },
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ReadPagedTextSection(
    text: String,
    offset: Int,
    totalLength: Int,
    hasMore: Boolean,
    hasRedacted: Boolean,
    monospace: Boolean,
    emptyMetaLabel: String,
) {
    if (text.isEmpty() && totalLength > 0) {
        ReadNoticeCard(
            headline = emptyMetaLabel,
            detail = "正文共 ${formatReadInt(totalLength)} 字符，本次未拉取正文片段。",
        )
        return
    }
    if (text.isEmpty()) {
        ReadNoticeCard(headline = stringResource(R.string.tool_ui_list_files_empty), detail = null)
        return
    }

    val isPartial = offset > 0 || hasMore || text.length < totalLength
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ExpandableReadTextBlock(
                text = text,
                monospace = monospace,
                collapsedMaxLines = COLLAPSED_TEXT_MAX_LINES,
                collapsedMaxChars = COLLAPSED_TEXT_MAX_CHARS,
            )
            if (isPartial || hasRedacted) {
                val rangeNote = if (isPartial) {
                    val start = offset + 1
                    val end = (offset + text.length).coerceAtMost(totalLength)
                    "仅展示第 ${formatReadInt(start)}–${formatReadInt(end)} 字（共 ${formatReadInt(totalLength)} 字）"
                } else {
                    null
                }
                val note = listOfNotNull(
                    rangeNote,
                    if (hasMore) "后续内容未加载" else null,
                    if (hasRedacted) "含已脱敏内容" else null,
                ).joinToString(" · ")
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ExpandableReadTextBlock(
    text: String,
    monospace: Boolean,
    collapsedMaxLines: Int,
    collapsedMaxChars: Int,
) {
    val lines = remember(text) { text.lines() }
    val needsCollapse = remember(text, lines, collapsedMaxLines, collapsedMaxChars) {
        lines.size > collapsedMaxLines || text.length > collapsedMaxChars
    }
    var expanded by remember(text) { mutableStateOf(false) }
    val displayText = remember(text, lines, expanded, needsCollapse, collapsedMaxLines, collapsedMaxChars) {
        if (!needsCollapse || expanded) {
            text
        } else {
            val byLines = lines.take(collapsedMaxLines).joinToString("\n")
            if (byLines.length <= collapsedMaxChars) {
                byLines
            } else {
                byLines.substring(0, byLines.safeTextBoundary(collapsedMaxChars)) + "…"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = displayText,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            } else {
                MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp)
            },
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (needsCollapse) {
            Text(
                text = if (expanded) "收起内容" else "展开全部（共 ${formatReadInt(text.length)} 字符）",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun KeyValueReadCard(
    rows: List<Pair<String, String>>,
    shape: Shape,
    monospaceKeys: Boolean = false,
    footerText: String? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rows.forEach { (key, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = key,
                        style = if (monospaceKeys) {
                            MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        } else {
                            MaterialTheme.typography.bodySmall
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.45f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (value == READ_REDACTED_LABEL) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(0.55f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!footerText.isNullOrBlank()) {
                Text(
                    text = footerText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReadValueCard(label: String, value: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun ReadNoticeCard(headline: String, detail: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = headline,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReadPendingRequestNotice(target: ToolTargetLabel?, query: String?) {
    if (target == null && query == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (target != null) {
            ToolTargetLine(
                target = target,
                maxLines = Int.MAX_VALUE,
            )
        }
        if (query != null) {
            ToolQueryLine(query = query, maxLines = Int.MAX_VALUE)
        }
    }
}

@Composable
private fun ReadPendingRequestNotice(target: String?, query: String?) {
    ReadPendingRequestNotice(
        target = target?.let { ToolTargetLabel(primary = it) },
        query = query,
    )
}

@Composable
private fun EnabledStatusPill(enabled: Boolean) {
    val colors = MaterialTheme.semanticColors
    StatusPill(
        text = if (enabled) "已启用" else "已停用",
        containerColor = if (enabled) colors.success.container else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (enabled) colors.success.foreground else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WarningPill(text: String) {
    val colors = MaterialTheme.semanticColors
    StatusPill(
        text = text,
        containerColor = colors.warning.container,
        contentColor = colors.warning.foreground,
    )
}

// ---------- Formatting Helpers ----------

private fun readObjectFieldLabel(childPath: String, key: String, resources: Resources): String {
    val schema = settingsSchemaTitle(childPath) { resources.getString(it) }
    if (schema != null) {
        return schema.substringAfterLast(" · ")
    }
    return when (key) {
        "name" -> resources.getString(R.string.ex_agent_path_name)
        "description" -> resources.getString(R.string.prompt_page_description)
        "enabled" -> resources.getString(R.string.prompt_page_enabled)
        "priority" -> resources.getString(R.string.prompt_page_priority_label)
        "position" -> resources.getString(R.string.prompt_page_injection_position)
        "role" -> resources.getString(R.string.prompt_page_injection_role)
        "injectDepth" -> resources.getString(R.string.prompt_page_inject_depth)
        "keywords", "keys" -> resources.getString(R.string.prompt_page_keywords_label)
        "content" -> resources.getString(R.string.ex_agent_path_content)
        "constantActive" -> resources.getString(R.string.prompt_page_constant_active)
        else -> key
    }
}

private fun isModelOrReasoningFieldPath(path: String?): Boolean {
    if (path.isNullOrBlank()) return false
    val lastKey = runCatching {
        parseSettingsPath(path.trim()).lastOrNull() as? PathSegment.Key
    }.getOrNull()?.name ?: return false
    return lastKey == "chatModelId" ||
        lastKey == "fastModelId" ||
        lastKey == "memoryModelId" ||
        lastKey == "autoMemoryModelId" ||
        lastKey == "imageGenerationModelId" ||
        lastKey == "translateModeId" ||
        lastKey == "ocrModelId" ||
        lastKey == "reasoningLevel" ||
        lastKey.endsWith("ModelReasoningLevel")
}

private fun formatSettingsReadScalarValue(
    path: String?,
    element: JsonElement,
    settings: Settings,
    resources: Resources,
): String {
    if (path != null && isModelOrReasoningFieldPath(path)) {
        val formatted = formatPatchValue(resources, settings, path, element.toString())
        return if (formatted.isRedactedPatchValue()) READ_REDACTED_LABEL else formatted
    }
    return formatReadScalar(element, resources)
}

private fun formatReadScalar(element: JsonElement, resources: Resources): String = when (element) {
    JsonNull -> resources.getString(R.string.tool_ui_list_files_empty)
    is JsonArray -> resources.getString(R.string.ex_agent_array_preview, element.size)
    is JsonObject -> resources.getString(R.string.ex_agent_object_preview, element.size)
    is JsonPrimitive -> when {
        element.isString -> {
            val s = element.content
            when {
                s.isRedactedPatchValue() || s.containsRedactionMarker() -> READ_REDACTED_LABEL
                s.isEmpty() -> resources.getString(R.string.tool_ui_list_files_empty)
                else -> formatInjectionPositionLabel(s) ?: formatInjectionRoleLabel(s) ?: s
            }
        }
        element.booleanOrNull == true -> resources.getString(R.string.media_creation_page_param_on)
        element.booleanOrNull == false -> resources.getString(R.string.media_creation_page_param_off)
        else -> element.content
    }
}

private fun formatReadInt(value: Int): String =
    NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)

private fun JsonObject.readString(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.readInt(key: String): Int? =
    get(key)?.jsonPrimitiveOrNull?.intOrNull

private fun JsonObject.readBool(key: String): Boolean? =
    get(key)?.jsonPrimitiveOrNull?.booleanOrNull

private fun JsonObject.readStringList(key: String): List<String> =
    (get(key) as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    }
