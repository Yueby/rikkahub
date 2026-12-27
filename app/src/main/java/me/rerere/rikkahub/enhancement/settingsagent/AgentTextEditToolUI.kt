package me.rerere.rikkahub.enhancement.settingsagent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.isStreamingArguments
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.generateUnifiedDiff
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.FormItem
import me.rerere.ui.richtext.DiffView
import me.rerere.ui.richtext.parseDiffStats
import me.rerere.ui.theme.semanticColors
import kotlin.uuid.Uuid

private const val MAX_INLINE_EDIT_HUNKS = 3
private const val INLINE_EDIT_DIFF_MAX_LINES = 8
private const val DEFAULT_EXPANDED_PREVIEW_HUNKS = 3
private const val COMPACT_TARGET_MAX_CHARS = 48
private const val COMPACT_DIFF_LINE_MAX_CHARS = 48
private const val COMPACT_DIFF_CONTEXT_CHARS = 8
private const val COMPACT_DIFF_LONG_PREFIX_THRESHOLD = 18
private const val COMPACT_DIFF_FOCUS_MIN_LENGTH = 28
private const val COMPACT_DIFF_MAX_SCAN_LINES = 64

internal enum class EditHunkKind {
    REPLACE,
    DELETE,
    NO_OP,
}

internal data class AgentEditHunk(
    val index: Int,
    val oldText: String,
    val newText: String,
) {
    val kind: EditHunkKind = when {
        oldText == newText -> EditHunkKind.NO_OP
        newText.isEmpty() -> EditHunkKind.DELETE
        else -> EditHunkKind.REPLACE
    }

    val oldLineCount: Int = countEditLines(oldText)
    val newLineCount: Int = countEditLines(newText)

    val previewAnchor: String = (oldText.ifEmpty { newText })
        .take(512)
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        ?.take(72)
        .orEmpty()
}

internal data class ParsedAgentTextEdits(
    val revision: String?,
    val edits: List<AgentEditHunk>,
    val editCount: Int?,
    val resultLength: Int?,
)

internal data class ComputedEditHunkDiff(
    val diff: String?,
    val additions: Int,
    val deletions: Int,
)

internal data class CompactDiffLines(
    val removedLine: String? = null,
    val addedLine: String? = null,
)

internal data class SettingsEditFieldLabels(
    val prompts: Map<String, String> = emptyMap(),
    val regexFields: Map<String, String> = emptyMap(),
    val systemPrompt: String = "systemPrompt",
    val messageTemplate: String = "messageTemplate",
    val compressPrompt: String = "compressPrompt",
    val regexes: String = "regexes",
    val content: String = "content",
    val modeInjections: String = "modeInjections",
    val quickMessages: String = "quickMessages",
    val unnamedEntry: String = "Unnamed Entry",
    val unnamedLorebook: String = "Unnamed Lorebook",
    val unnamed: String = "Unnamed",
)

@Composable
internal fun rememberSettingsEditFieldLabels(): SettingsEditFieldLabels = SettingsEditFieldLabels(
    prompts = promptLabels.mapValues { (_, label) ->
        "${stringResource(label)} · ${stringResource(R.string.setting_model_page_prompt)}"
    },
    regexFields = mapOf(
        "findRegex" to stringResource(R.string.assistant_page_regex_find_regex),
        "replaceString" to stringResource(R.string.assistant_page_regex_replace_string),
    ),
    systemPrompt = stringResource(R.string.ex_agent_path_system_prompt),
    messageTemplate = stringResource(R.string.assistant_page_message_template),
    compressPrompt = stringResource(R.string.assistant_page_compress_prompt),
    regexes = stringResource(R.string.ex_agent_path_regexes),
    content = stringResource(R.string.ex_agent_path_content),
    modeInjections = stringResource(R.string.ex_agent_path_mode_injections),
    quickMessages = stringResource(R.string.ex_agent_path_quick_messages),
    unnamedEntry = stringResource(R.string.prompt_page_unnamed_entry),
    unnamedLorebook = stringResource(R.string.prompt_page_unnamed_lorebook),
    unnamed = stringResource(R.string.prompt_page_unnamed),
)

internal data class ResolvedSettingsEditTarget(
    val displayLabel: String,
    val stablePath: String,
    val isFriendly: Boolean,
)

internal fun isStreamingIncompleteEditArgs(context: ToolUIContext): Boolean {
    if (context.tool.isStreamingArguments) return true
    if (context.tool.isExecuted || context.tool.isPending) return false
    if (!context.loading) return false
    val args = context.arguments.jsonObjectOrNull ?: return true
    return args.isEmpty()
}

internal fun parseAgentTextEdits(context: ToolUIContext): ParsedAgentTextEdits? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val args = context.arguments.jsonObjectOrNull
    val content = context.content?.jsonObjectOrNull
    if ((args == null || args.isEmpty()) && (content == null || content.isEmpty())) return null

    val requested = (args?.get("edits") as? JsonArray).orEmpty()
    if (requested.size !in 1..MAX_EXTENSION_EDITS) return null
    var remaining = MAX_EDIT_CHARS
    val edits = requested.mapIndexed { idx, item ->
        val obj = item.jsonObjectOrNull ?: return null
        val rawOld = obj.editStrictString("oldText")?.takeIf { it.isNotEmpty() } ?: return null
        val rawNew = obj.editStrictString("newText") ?: return null
        if (rawOld.length > remaining || rawNew.length > remaining - rawOld.length) return null
        remaining -= rawOld.length + rawNew.length
        AgentEditHunk(
            index = idx,
            oldText = redactFreeTextSecrets(rawOld),
            newText = redactFreeTextSecrets(rawNew),
        )
    }

    val revision = content?.editPrimitiveText("revision")?.takeIf { it.isNotBlank() }
        ?: args?.editPrimitiveText("revision")?.takeIf { it.isNotBlank() }
    val editCount = content?.get("editCount")?.jsonPrimitiveOrNull?.intOrNull
    val resultLength = content?.get("length")?.jsonPrimitiveOrNull?.intOrNull

    return ParsedAgentTextEdits(
        revision = revision,
        edits = edits,
        editCount = editCount,
        resultLength = resultLength,
    )
}

internal fun shortEditRevision(revision: String): String =
    if (revision.length > 10) {
        revision.substringAfter(':').ifBlank { revision }.take(8)
    } else {
        revision
    }

internal fun resolveSettingsEditTarget(
    rawPath: String,
    settings: Settings?,
    labels: SettingsEditFieldLabels = SettingsEditFieldLabels(),
): ResolvedSettingsEditTarget {
    val stablePath = redactFreeTextSecrets(rawPath.trim())
    val fallback = ResolvedSettingsEditTarget(
        displayLabel = stablePath,
        stablePath = stablePath,
        isFriendly = false,
    )
    if (stablePath.isEmpty()) return fallback
    labels.prompts[stablePath.removePrefix("/")]?.let { return ResolvedSettingsEditTarget(it, stablePath, true) }
    val segments = runCatching { parseSettingsPath(rawPath.trim()) }.getOrNull() ?: return fallback
    if (segments.isEmpty()) return fallback

    val rootKey = (segments[0] as? PathSegment.Key)?.name ?: return fallback
    return when {
        // /lorebooks[id=<bookId>]/entries[id=<entryId>]/content
        rootKey == "lorebooks" &&
            segments.size == 5 &&
            segments[1] is PathSegment.Id &&
            segments[2] == PathSegment.Key("entries") &&
            segments[3] is PathSegment.Id &&
            segments[4] is PathSegment.Key -> {
            val bookId = (segments[1] as PathSegment.Id).value
            val entryId = (segments[3] as PathSegment.Id).value
            val fieldName = (segments[4] as PathSegment.Key).name
            val fieldLabel = if (fieldName == "content") labels.content else fieldName
            val book = settings?.lorebooks?.firstOrNull { it.id.toString() == bookId }
            val entry = book?.entries?.firstOrNull { it.id.toString() == entryId }
            if (book != null && entry != null) {
                val bookName = book.name.cleanTargetName() ?: labels.unnamedLorebook
                val entryName = entry.name.cleanTargetName() ?: labels.unnamedEntry
                ResolvedSettingsEditTarget(
                    displayLabel = "$bookName / $entryName · $fieldLabel",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else if (book != null) {
                val bookName = book.name.cleanTargetName() ?: labels.unnamedLorebook
                ResolvedSettingsEditTarget(
                    displayLabel = "$bookName · $fieldLabel",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else {
                fallback
            }
        }

        // /assistants[id=<assistantId>]/regexes[id=<regexId>]/(findRegex|replaceString)
        rootKey == "assistants" &&
            segments.size == 5 &&
            segments[1] is PathSegment.Id &&
            segments[2] == PathSegment.Key("regexes") &&
            segments[3] is PathSegment.Id &&
            segments[4] is PathSegment.Key -> {
            val assistantId = (segments[1] as PathSegment.Id).value
            val regexId = (segments[3] as PathSegment.Id).value
            val fieldName = (segments[4] as PathSegment.Key).name
            val assistant = settings?.assistants?.firstOrNull { it.id.toString() == assistantId }
            val regex = assistant?.regexes?.firstOrNull { it.id.toString() == regexId }
            if (assistant != null && regex != null) {
                val assistantName = assistant.name.cleanTargetName() ?: labels.unnamed
                val regexName = regex.name.cleanTargetName() ?: labels.regexes
                ResolvedSettingsEditTarget(
                    displayLabel = "$assistantName / $regexName · ${labels.regexFields[fieldName] ?: fieldName}",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else if (assistant != null) {
                val assistantName = assistant.name.cleanTargetName() ?: labels.unnamed
                ResolvedSettingsEditTarget(
                    displayLabel = "$assistantName · ${labels.regexes} / $fieldName",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else {
                fallback
            }
        }

        // /assistants[id=<assistantId>]/(systemPrompt|messageTemplate|compressPrompt)
        rootKey == "assistants" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val assistantId = (segments[1] as PathSegment.Id).value
            val fieldName = (segments[2] as PathSegment.Key).name
            val fieldLabel = when (fieldName) {
                "systemPrompt" -> labels.systemPrompt
                "messageTemplate" -> labels.messageTemplate
                "compressPrompt" -> labels.compressPrompt
                else -> fieldName
            }
            val assistant = settings?.assistants?.firstOrNull { it.id.toString() == assistantId }
            if (assistant != null) {
                val assistantName = assistant.name.cleanTargetName() ?: labels.unnamed
                ResolvedSettingsEditTarget(
                    displayLabel = "$assistantName · $fieldLabel",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else {
                fallback
            }
        }

        // /modeInjections[id=<modeId>]/content
        rootKey == "modeInjections" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val modeId = (segments[1] as PathSegment.Id).value
            val fieldName = (segments[2] as PathSegment.Key).name
            val fieldLabel = if (fieldName == "content") labels.content else fieldName
            val mode = settings?.modeInjections?.firstOrNull { it.id.toString() == modeId }
            if (mode != null) {
                val modeName = mode.name.cleanTargetName() ?: labels.unnamed
                ResolvedSettingsEditTarget(
                    displayLabel = "${labels.modeInjections} / $modeName · $fieldLabel",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else {
                fallback
            }
        }

        // /quickMessages[id=<qmId>]/content
        rootKey == "quickMessages" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val qmId = (segments[1] as PathSegment.Id).value
            val fieldName = (segments[2] as PathSegment.Key).name
            val fieldLabel = if (fieldName == "content") labels.content else fieldName
            val qm = settings?.quickMessages?.firstOrNull { it.id.toString() == qmId }
            if (qm != null) {
                val qmTitle = qm.title.cleanTargetName() ?: labels.unnamed
                ResolvedSettingsEditTarget(
                    displayLabel = "${labels.quickMessages} / $qmTitle · $fieldLabel",
                    stablePath = stablePath,
                    isFriendly = true,
                )
            } else {
                fallback
            }
        }

        else -> fallback
    }
}

internal fun formatSkillFileTarget(name: String?, relativePath: String?): String? {
    val safeName = name?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val safeRel = relativePath?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() } ?: "SKILL.md"
    return "$safeName/$safeRel"
}

internal fun countTextPageMatches(page: JsonObject?): Int? {
    if (page == null) return null
    val hits = page["hits"] as? JsonArray
    if (hits != null) {
        return hits.sumOf { item ->
            val offsets = item.jsonObjectOrNull?.get("matchOffsets") as? JsonArray
            offsets?.size ?: 1
        }
    }
    if ("matchOffset" in page) {
        return if (page["matchOffset"]?.jsonPrimitiveOrNull?.intOrNull != null) 1 else 0
    }
    return null
}

internal fun countLorebookSearchMatches(entries: JsonArray?): Int {
    if (entries == null) return 0
    return entries.sumOf { entry ->
        val hits = entry.jsonObjectOrNull?.get("hits") as? JsonArray ?: return@sumOf 0
        hits.sumOf { hit ->
            val offsets = hit.jsonObjectOrNull?.get("matchOffsets") as? JsonArray
            offsets?.size ?: 1
        }
    }
}

internal fun redactFreeTextInJson(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.mapValues { (_, child) -> redactFreeTextInJson(child) })
    is JsonArray -> JsonArray(element.map(::redactFreeTextInJson))
    is JsonPrimitive -> if (element.isString && element.content != "__REDACTED__") {
        JsonPrimitive(redactFreeTextSecrets(element.content))
    } else {
        element
    }
}

internal fun formatRedactedOutputForDisplay(rawText: String): String =
    runCatching {
        val parsed = JsonInstant.parseToJsonElement(rawText)
        JsonInstantPretty.encodeToString(redactFreeTextInJson(redactJson(parsed)))
    }.getOrElse { redactFreeTextSecrets(rawText) }

private fun String.cleanTargetName(): String? =
    redactFreeTextSecrets(this)
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(64)
        .takeIf { it.isNotEmpty() }

internal fun isLorebookEntryContentPath(rawPath: String?): Boolean {
    val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val segments = runCatching { parseSettingsPath(trimmed) }.getOrNull() ?: return false
    return segments.size == 5 &&
        segments[0] == PathSegment.Key("lorebooks") &&
        segments[1] is PathSegment.Id &&
        segments[2] == PathSegment.Key("entries") &&
        segments[3] is PathSegment.Id &&
        segments[4] == PathSegment.Key("content")
}

internal fun JsonElement?.actualOutputEditCount(): Int? =
    this?.jsonObjectOrNull?.get("editCount")?.jsonPrimitiveOrNull?.intOrNull?.takeIf { it >= 0 }

@Composable
internal fun formatCompactAgentTextEditTitle(
    action: String,
    context: ToolUIContext,
): String {
    val editCount = context.content.actualOutputEditCount()
    return if (editCount != null) {
        "$action · ${stringResource(R.string.ex_agent_edit_hunk_count, editCount)}"
    } else {
        action
    }
}

internal fun cleanCompactTargetName(raw: String?): String? {
    val cleaned = raw
        ?.let(::redactFreeTextSecrets)
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    if (cleaned.startsWith("/") || "[id=" in cleaned) return null
    if (Uuid.parseOrNull(cleaned) != null) return null
    if (cleaned.length <= COMPACT_TARGET_MAX_CHARS) return cleaned
    val cut = cleaned.previewBoundary(COMPACT_TARGET_MAX_CHARS - 1)
    return cleaned.substring(0, cut) + "…"
}

internal fun extractCompactFileName(rawPath: String?): String? {
    val cleaned = rawPath
        ?.let(::redactFreeTextSecrets)
        ?.trim()
        ?.trimEnd('/', '\\')
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    val base = cleaned.substringAfterLast('/').substringAfterLast('\\').trim()
    if (base.isEmpty() || base == "." || base == "..") return null
    return cleanCompactTargetName(base)
}

internal fun formatCompactSkillTarget(name: String?, relativePath: String?): String? {
    val safeName = cleanCompactTargetName(name) ?: return null
    val rawRel = relativePath
        ?.let(::redactFreeTextSecrets)
        ?.trim()
        ?.trim('/', '\\')
        ?.takeIf { it.isNotEmpty() }
        ?: return safeName
    if (rawRel == "SKILL.md") return safeName
    val fileName = extractCompactFileName(rawRel) ?: return safeName
    if (fileName == "SKILL.md") return safeName
    val combined = "$safeName/$fileName"
    if (combined.length <= COMPACT_TARGET_MAX_CHARS) return combined
    val cut = combined.previewBoundary(COMPACT_TARGET_MAX_CHARS - 1)
    return combined.substring(0, cut) + "…"
}

internal fun resolveCompactSettingsEditTarget(
    rawPath: String,
    content: JsonObject?,
    settings: Settings?,
    labels: SettingsEditFieldLabels = SettingsEditFieldLabels(),
    knownFieldLabel: String? = null,
): String? {
    if (isSensitiveSettingsPath(rawPath)) return null
    val segments = runCatching { parseSettingsPath(rawPath.trim()) }.getOrNull() ?: return null
    if (segments.isEmpty()) return null

    val rootKey = (segments[0] as? PathSegment.Key)?.name ?: return null
    return when {
        // /lorebooks[id=<bookId>]/entries[id=<entryId>]/<field>：优先条目名，缺失时退回世界书名，绝不暴露原始路径/UUID
        rootKey == "lorebooks" &&
            segments.size == 5 &&
            segments[1] is PathSegment.Id &&
            segments[2] == PathSegment.Key("entries") &&
            segments[3] is PathSegment.Id &&
            segments[4] is PathSegment.Key -> {
            val bookId = (segments[1] as PathSegment.Id).value
            val entryId = (segments[3] as PathSegment.Id).value
            val book = settings?.lorebooks?.firstOrNull { it.id.toString() == bookId }
            val entry = book?.entries?.firstOrNull { it.id.toString() == entryId }
            cleanCompactTargetName(entry?.name)
                ?: cleanCompactTargetName(content?.editStrField("entryName"))
                ?: cleanCompactTargetName(book?.name)
                ?: cleanCompactTargetName(content?.editStrField("lorebookName"))
        }

        // /assistants[id=<assistantId>]/regexes[id=<regexId>]/<field>
        rootKey == "assistants" &&
            segments.size == 5 &&
            segments[1] is PathSegment.Id &&
            segments[2] == PathSegment.Key("regexes") &&
            segments[3] is PathSegment.Id &&
            segments[4] is PathSegment.Key -> {
            val assistantId = (segments[1] as PathSegment.Id).value
            val regexId = (segments[3] as PathSegment.Id).value
            val assistant = settings?.assistants?.firstOrNull { it.id.toString() == assistantId }
            val regex = assistant?.regexes?.firstOrNull { it.id.toString() == regexId }
            val name = cleanCompactTargetName(regex?.name) ?: cleanCompactTargetName(assistant?.name)
            val field = labels.regexFields[(segments[4] as PathSegment.Key).name]
            listOfNotNull(name, field).joinToString(" · ").ifBlank { null }
        }

        // /assistants[id=<assistantId>]/(systemPrompt|messageTemplate|compressPrompt)
        rootKey == "assistants" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val assistantId = (segments[1] as PathSegment.Id).value
            val fieldName = (segments[2] as PathSegment.Key).name
            val fieldLabel = when (fieldName) {
                "systemPrompt" -> labels.systemPrompt
                "messageTemplate" -> labels.messageTemplate
                "compressPrompt" -> labels.compressPrompt
                else -> null
            }
            val assistant = settings?.assistants?.firstOrNull { it.id.toString() == assistantId }
            val assistantName = cleanCompactTargetName(assistant?.name)
            listOfNotNull(assistantName, fieldLabel)
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" · ")
        }

        // /modeInjections[id=<modeId>]/<field>
        rootKey == "modeInjections" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val modeId = (segments[1] as PathSegment.Id).value
            val mode = settings?.modeInjections?.firstOrNull { it.id.toString() == modeId }
            cleanCompactTargetName(mode?.name)
        }

        // /quickMessages[id=<qmId>]/<field>
        rootKey == "quickMessages" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val qmId = (segments[1] as PathSegment.Id).value
            val qm = settings?.quickMessages?.firstOrNull { it.id.toString() == qmId }
            cleanCompactTargetName(qm?.title)
        }

        else -> cleanCompactTargetName(knownFieldLabel)
    }
}

internal fun extractFirstCompactAgentEditDiff(arguments: JsonElement): CompactDiffLines? {
    val edits = arguments.jsonObjectOrNull?.get("edits") as? JsonArray ?: return null
    val limit = minOf(edits.size, MAX_EXTENSION_EDITS)
    for (i in 0 until limit) {
        val obj = edits[i].jsonObjectOrNull ?: continue
        val rawOld = obj.editStrictString("oldText") ?: continue
        val rawNew = obj.editStrictString("newText") ?: continue
        val snippet = extractCompactDiffLines(rawOld, rawNew)
        if (snippet != null) return snippet
    }
    return null
}

/**
 * 提取聊天行紧凑对比的首处变化（最多一行旧、一行新）：
 * 先对完整候选行脱敏再定位与截断，去除共同上下文并跳过全量 diff 计算。
 */
internal fun extractCompactDiffLines(
    rawOldText: String,
    rawNewText: String,
): CompactDiffLines? {
    if (rawOldText == rawNewText) return null
    val oldLines = splitComparableLines(rawOldText)
    val newLines = splitComparableLines(rawNewText)

    var prefix = 0
    while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
        prefix++
    }
    var oldEnd = oldLines.size
    var newEnd = newLines.size
    while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
        oldEnd--
        newEnd--
    }
    if (prefix == oldEnd && prefix == newEnd) return null

    if (prefix == newEnd) {
        val removed = firstNonBlankRedactedLine(oldLines, prefix, oldEnd) ?: return null
        return CompactDiffLines(removedLine = truncateCompactDiffLine(removed))
    }

    if (prefix == oldEnd) {
        val added = firstNonBlankRedactedLine(newLines, prefix, newEnd) ?: return null
        return CompactDiffLines(addedLine = truncateCompactDiffLine(added))
    }

    val pairCount = minOf(oldEnd - prefix, newEnd - prefix, COMPACT_DIFF_MAX_SCAN_LINES)
    for (offset in 0 until pairCount) {
        val redactedOld = redactFreeTextSecrets(oldLines[prefix + offset])
        val redactedNew = redactFreeTextSecrets(newLines[prefix + offset])
        if (redactedOld == redactedNew) continue
        focusCompactDiffPair(redactedOld, redactedNew)?.let { return it }
    }

    // 扫描上限以外的配对行并不代表单侧新增或删除。
    if (pairCount == COMPACT_DIFF_MAX_SCAN_LINES) return null
    if (oldEnd - prefix > pairCount) {
        firstNonBlankRedactedLine(oldLines, prefix + pairCount, oldEnd)?.let {
            return CompactDiffLines(removedLine = truncateCompactDiffLine(it))
        }
    }
    if (newEnd - prefix > pairCount) {
        firstNonBlankRedactedLine(newLines, prefix + pairCount, newEnd)?.let {
            return CompactDiffLines(addedLine = truncateCompactDiffLine(it))
        }
    }
    return null
}

internal fun extractCompactDiffFromUnifiedDiff(diff: String): CompactDiffLines? {
    val removed = mutableListOf<String>()
    val added = mutableListOf<String>()
    var inChange = false
    // 文件头只在首个区块之前。区块内的 --- 或 +++ 可能来自 SQL 注释或自增表达式。
    for (line in diff.lineSequence().dropWhile { !it.startsWith("@@") }) {
        when {
            line.startsWith("@@") -> {
                if (inChange) break
            }

            line.startsWith("-") -> {
                inChange = true
                if (removed.size < COMPACT_DIFF_MAX_SCAN_LINES) removed += line.drop(1)
            }

            line.startsWith("+") -> {
                inChange = true
                if (added.size < COMPACT_DIFF_MAX_SCAN_LINES) added += line.drop(1)
            }

            else -> {
                if (inChange) break
            }
        }
    }
    if (removed.isEmpty() && added.isEmpty()) return null
    return extractCompactDiffLines(
        rawOldText = removed.joinToString("\n"),
        rawNewText = added.joinToString("\n"),
    )
}

private fun splitComparableLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val trimmedEnd = if (normalized.endsWith('\n')) normalized.dropLast(1) else normalized
    return if (trimmedEnd.isEmpty()) emptyList() else trimmedEnd.split('\n')
}

private fun firstNonBlankRedactedLine(lines: List<String>, start: Int, end: Int): String? {
    val limit = minOf(end, start + COMPACT_DIFF_MAX_SCAN_LINES)
    for (i in start until limit) {
        val cleaned = redactFreeTextSecrets(lines[i]).normalizeCompactWhitespace()
        if (cleaned.isNotEmpty()) return cleaned
    }
    return null
}

private fun String.normalizeCompactWhitespace(): String = replace('\t', ' ').trim()

// 上下文窗口可以向外扩至完整的脱敏标记，硬上限则退回到标记之前。
private fun String.previewBoundary(index: Int, forward: Boolean = false): Int {
    val boundary = safeTextBoundary(index, forward)
    for (marker in listOf("[REDACTED]", "__REDACTED__")) {
        val start = lastIndexOf(marker, startIndex = boundary - 1)
        if (start >= 0 && boundary < start + marker.length) {
            return if (forward) start + marker.length else start
        }
    }
    return boundary
}

private fun truncateCompactDiffLine(line: String, maxChars: Int = COMPACT_DIFF_LINE_MAX_CHARS): String {
    if (line.length <= maxChars) return line
    val end = line.previewBoundary(maxChars - 1)
    return line.substring(0, end) + "…"
}

private fun focusCompactDiffPair(redactedOld: String, redactedNew: String): CompactDiffLines? {
    val trimmedOld = redactedOld.normalizeCompactWhitespace()
    val trimmedNew = redactedNew.normalizeCompactWhitespace()
    if (trimmedOld.isEmpty() && trimmedNew.isEmpty()) return null
    if (trimmedOld.isEmpty()) {
        return CompactDiffLines(addedLine = truncateCompactDiffLine(trimmedNew))
    }
    if (trimmedNew.isEmpty()) {
        return CompactDiffLines(removedLine = truncateCompactDiffLine(trimmedOld))
    }

    val oldLine = if (trimmedOld != trimmedNew) trimmedOld else redactedOld.replace('\t', ' ')
    val newLine = if (trimmedOld != trimmedNew) trimmedNew else redactedNew.replace('\t', ' ')

    var commonPrefix = 0
    val minLen = minOf(oldLine.length, newLine.length)
    while (commonPrefix < minLen && oldLine[commonPrefix] == newLine[commonPrefix]) {
        commonPrefix++
    }
    commonPrefix = oldLine.safeTextBoundary(commonPrefix)

    val maxLineLen = maxOf(oldLine.length, newLine.length)
    val needsFocus = maxLineLen > COMPACT_DIFF_LINE_MAX_CHARS ||
        (commonPrefix > COMPACT_DIFF_LONG_PREFIX_THRESHOLD && maxLineLen > COMPACT_DIFF_FOCUS_MIN_LENGTH)
    if (!needsFocus) {
        return CompactDiffLines(removedLine = oldLine, addedLine = newLine)
    }

    var commonSuffix = 0
    val maxSuffix = minLen - commonPrefix
    while (
        commonSuffix < maxSuffix &&
        oldLine[oldLine.length - 1 - commonSuffix] == newLine[newLine.length - 1 - commonSuffix]
    ) {
        commonSuffix++
    }
    if (commonSuffix > 0) {
        val oldSuffixStart = oldLine.length - commonSuffix
        val safeOldSuffixStart = oldLine.safeTextBoundary(oldSuffixStart, forward = true)
        commonSuffix = (oldLine.length - safeOldSuffixStart).coerceAtLeast(0)
    }

    val leadStart = oldLine.previewBoundary((commonPrefix - COMPACT_DIFF_CONTEXT_CHARS).coerceAtLeast(0))
    val hasLeadingEllipsis = leadStart > 0

    fun sliceFocused(source: String): String {
        val diffEnd = source.length - commonSuffix
        val trailEnd = source.previewBoundary(
            (diffEnd + COMPACT_DIFF_CONTEXT_CHARS).coerceAtMost(source.length),
            forward = true,
        )
        val hasTrailingEllipsis = trailEnd < source.length
        val prefixEllipsis = if (hasLeadingEllipsis) "…" else ""
        val suffixEllipsis = if (hasTrailingEllipsis) "…" else ""
        val coreBudget = (COMPACT_DIFF_LINE_MAX_CHARS - prefixEllipsis.length).coerceAtLeast(8)
        val rawSlice = source.substring(leadStart, trailEnd)
        return if (rawSlice.length + suffixEllipsis.length <= coreBudget) {
            prefixEllipsis + rawSlice + suffixEllipsis
        } else {
            val cut = rawSlice.previewBoundary(coreBudget - 1)
            prefixEllipsis + rawSlice.substring(0, cut) + "…"
        }
    }

    val focusedOld = sliceFocused(oldLine)
    val focusedNew = sliceFocused(newLine)
    if (focusedOld == focusedNew) return null
    return CompactDiffLines(removedLine = focusedOld, addedLine = focusedNew)
}

// ---------- Settings Edit & Skill Edit Tool UIs ----------

internal object SettingsEditToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_EDIT

    override val genericTitleRes: Int = R.string.ex_agent_edit_settings_text

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String {
        val baseTitle = stringResource(R.string.ex_agent_edit_settings_text)
        val rawPath = extractSettingsEditPath(context) ?: return baseTitle
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val resolved = remember(rawPath, settings, labels) {
            resolveSettingsEditTarget(rawPath, settings, labels)
        }
        return "$baseTitle · ${resolved.displayLabel}"
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val rawPath = extractSettingsEditPath(context)
        val action = if (isLorebookEntryContentPath(rawPath)) {
            stringResource(R.string.prompt_page_edit_lorebook)
        } else {
            stringResource(R.string.ex_agent_edit_settings_text)
        }
        return formatCompactAgentTextEditTitle(action = action, context = context)
    }

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        val rawPath = extractSettingsEditPath(context) ?: return null
        if (isSensitiveSettingsPath(rawPath)) return null
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val knownFieldLabel = labels.prompts[rawPath.removePrefix("/")]
            ?: remember(rawPath) { knownSettingsReadLabel(rawPath) }?.let { stringResource(it) }
        return remember(rawPath, context.arguments, context.content, settings, labels, knownFieldLabel) {
            val target = resolveCompactSettingsEditTarget(
                rawPath = rawPath,
                content = context.content?.jsonObjectOrNull,
                settings = settings,
                labels = labels,
                knownFieldLabel = knownFieldLabel,
            )
            val diff = extractFirstCompactAgentEditDiff(context.arguments)
            ToolCompactEditPreview(
                target = target,
                removedLine = diff?.removedLine,
                addedLine = diff?.addedLine,
            ).takeUnless { it.isEmpty }
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.editErrorText() != null) return true
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val args = context.arguments.jsonObjectOrNull
        val content = context.content?.jsonObjectOrNull
        return !args?.editStrField("path").isNullOrBlank() ||
            !content?.editStrField("path").isNullOrBlank() ||
            (args?.get("edits") as? JsonArray)?.isNotEmpty() == true ||
            !content?.editStrField("snapshotId").isNullOrBlank()
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val navController = LocalNavController.current
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val rawPath = extractSettingsEditPath(context)
        val resolved = remember(rawPath, settings, labels) {
            rawPath?.let { resolveSettingsEditTarget(it, settings, labels) }
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val noteText = remember(context.arguments, context.content, context.tool.isExecuted) {
            extractSettingsEditNote(context)
        }
        val snapshotId = remember(context.content, context.tool.isExecuted) {
            if (context.tool.isExecuted) {
                context.content?.jsonObjectOrNull?.editStrField("snapshotId")?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
        val diffPath = remember(resolved?.stablePath) {
            resolved?.stablePath?.trimStart('/')?.ifBlank { "settings" } ?: "settings"
        }

        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                SettingsEditMetaHeader(
                    resolved = resolved,
                    parsed = parsed,
                    showStablePathAlongsideFriendly = false,
                )
            },
            extraHeader = noteText?.let { note ->
                {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            footer = snapshotId?.let { id ->
                {
                    SnapshotJumpChip(
                        snapshotId = id,
                        label = stringResource(R.string.ex_agent_snapshot),
                        actionLabel = stringResource(R.string.ex_agent_open_restore),
                        onClick = {
                            navController.navigate(Screen.SettingsAgent(highlightSnapshotId = id))
                        },
                    )
                }
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val rawPath = extractSettingsEditPath(context)
        val resolved = remember(rawPath, settings, labels) {
            rawPath?.let { resolveSettingsEditTarget(it, settings, labels) }
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val noteText = remember(context.arguments, context.content, context.tool.isExecuted) {
            extractSettingsEditNote(context)
        }
        val snapshotId = remember(context.content, context.tool.isExecuted) {
            if (context.tool.isExecuted) {
                context.content?.jsonObjectOrNull?.editStrField("snapshotId")?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
        val diffPath = remember(resolved?.stablePath) {
            resolved?.stablePath?.trimStart('/')?.ifBlank { "settings" } ?: "settings"
        }

        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                SettingsEditMetaHeader(
                    resolved = resolved,
                    parsed = parsed,
                    showStablePathAlongsideFriendly = true,
                )
            },
            extraHeader = noteText?.let { note ->
                {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            footer = snapshotId?.let { id ->
                {
                    SnapshotJumpChip(
                        snapshotId = id,
                        label = stringResource(R.string.ex_agent_snapshot),
                        actionLabel = stringResource(R.string.ex_agent_open_restore),
                        onClick = {
                            onDismissRequest()
                            navController.navigate(Screen.SettingsAgent(highlightSnapshotId = id))
                        },
                    )
                }
            },
        )
    }
}

internal object SkillEditToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_EDIT

    override val genericTitleRes: Int = R.string.ex_agent_edit_skill_text

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String {
        val baseTitle = stringResource(R.string.ex_agent_edit_skill_text)
        val fileTarget = extractSkillEditFileTarget(context) ?: return baseTitle
        return "$baseTitle · $fileTarget"
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String = formatCompactAgentTextEditTitle(
        action = stringResource(R.string.ex_agent_edit_skill_text),
        context = context,
    )

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? =
        remember(context.arguments, context.content) {
            val content = context.content?.jsonObjectOrNull
            val args = context.arguments.jsonObjectOrNull
            val name = content?.editStrField("name")?.takeIf { it.isNotBlank() }
                ?: args?.editStrField("name")?.takeIf { it.isNotBlank() }
            val relPath = content?.editStrField("relativePath")?.takeIf { it.isNotBlank() }
                ?: args?.editStrField("relativePath")?.takeIf { it.isNotBlank() }
            val target = formatCompactSkillTarget(name, relPath)
            val diff = extractFirstCompactAgentEditDiff(context.arguments)
            ToolCompactEditPreview(
                target = target,
                removedLine = diff?.removedLine,
                addedLine = diff?.addedLine,
            ).takeUnless { it.isEmpty }
        }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.editErrorText() != null) return true
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val args = context.arguments.jsonObjectOrNull
        val content = context.content?.jsonObjectOrNull
        return !args?.editStrField("name").isNullOrBlank() ||
            !content?.editStrField("name").isNullOrBlank() ||
            (args?.get("edits") as? JsonArray)?.isNotEmpty() == true
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val fileTarget = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractSkillEditFileTarget(context)
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val diffPath = fileTarget ?: "SKILL.md"

        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = fileTarget,
                    parsed = parsed,
                )
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val fileTarget = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractSkillEditFileTarget(context)
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val diffPath = fileTarget ?: "SKILL.md"

        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = fileTarget,
                    parsed = parsed,
                )
            },
        )
    }
}

private fun extractSettingsEditPath(context: ToolUIContext): String? {
    val fromContent = context.content?.jsonObjectOrNull?.editStrField("path")?.takeIf { it.isNotBlank() }
    if (fromContent != null) return fromContent
    if (isStreamingIncompleteEditArgs(context)) return null
    return context.arguments.jsonObjectOrNull?.editStrField("path")?.takeIf { it.isNotBlank() }
}

private fun extractSettingsEditNote(context: ToolUIContext): String? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val raw = if (context.tool.isExecuted) {
        context.content?.jsonObjectOrNull?.editStrField("summary")?.takeIf { it.isNotBlank() }
            ?: context.arguments.jsonObjectOrNull?.editStrField("reason")?.takeIf { it.isNotBlank() }
    } else {
        context.arguments.jsonObjectOrNull?.editStrField("reason")?.takeIf { it.isNotBlank() }
    }
    return raw?.let(::redactFreeTextSecrets)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun extractSkillEditFileTarget(context: ToolUIContext): String? {
    val content = context.content?.jsonObjectOrNull
    val fromContentName = content?.editStrField("name")?.takeIf { it.isNotBlank() }
    if (fromContentName != null) {
        return formatSkillFileTarget(
            name = fromContentName,
            relativePath = content.editStrField("relativePath"),
        )
    }
    if (isStreamingIncompleteEditArgs(context)) return null
    val args = context.arguments.jsonObjectOrNull ?: return null
    return formatSkillFileTarget(
        name = args.editStrField("name"),
        relativePath = args.editStrField("relativePath"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsEditMetaHeader(
    resolved: ResolvedSettingsEditTarget?,
    parsed: ParsedAgentTextEdits?,
    showStablePathAlongsideFriendly: Boolean,
) {
    val editCount = parsed?.editCount ?: parsed?.edits?.size ?: 0
    val hasItems = resolved != null || editCount > 0 || parsed?.revision != null || parsed?.resultLength != null
    if (!hasItems) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (resolved != null) {
                if (resolved.isFriendly) {
                    StatusPill(
                        text = resolved.displayLabel,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                } else {
                    MonospaceChip(text = resolved.stablePath)
                }
            }
            if (editCount > 0) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_edit_hunk_count, editCount),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            parsed?.resultLength?.let { length ->
                StatusPill(
                    text = stringResource(R.string.ex_agent_character_count, length),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            parsed?.revision?.let { rev ->
                MonospaceChip(text = "rev ${shortEditRevision(rev)}")
            }
        }
        if (showStablePathAlongsideFriendly && resolved != null && resolved.isFriendly) {
            MonospaceChip(text = resolved.stablePath)
        }
    }
}

// ---------- Shared Diff UI Components ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentTextEditMetaHeader(
    targetChip: String?,
    parsed: ParsedAgentTextEdits?,
) {
    val editCount = parsed?.editCount ?: parsed?.edits?.size ?: 0
    val hasItems = targetChip != null || editCount > 0 || parsed?.revision != null || parsed?.resultLength != null
    if (!hasItems) return

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        targetChip?.let { MonospaceChip(text = it) }
        if (editCount > 0) {
            StatusPill(
                text = stringResource(R.string.ex_agent_edit_hunk_count, editCount),
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        parsed?.resultLength?.let { length ->
            StatusPill(
                text = stringResource(R.string.ex_agent_character_count, length),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        parsed?.revision?.let { rev ->
            MonospaceChip(text = "rev ${shortEditRevision(rev)}")
        }
    }
}

@Composable
internal fun AgentTextEditSummary(
    context: ToolUIContext,
    parsed: ParsedAgentTextEdits?,
    diffPath: String,
    metaHeader: @Composable () -> Unit,
    extraHeader: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val error = context.content.editErrorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    if (parsed == null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            extraHeader?.invoke()
            Text(
                text = stringResource(R.string.ex_agent_edit_preview_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            footer?.invoke()
        }
        return
    }

    val visibleEdits = remember(parsed.edits) {
        parsed.edits.take(MAX_INLINE_EDIT_HUNKS)
    }
    val overflowCount = (parsed.edits.size - visibleEdits.size).coerceAtLeast(0)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        metaHeader()
        extraHeader?.invoke()

        visibleEdits.fastForEach { hunk ->
            InlineEditHunkCard(
                hunk = hunk,
                diffPath = diffPath,
                showIndex = parsed.edits.size > 1,
            )
        }

        if (overflowCount > 0) {
            Text(
                text = stringResource(R.string.ex_agent_edit_more_hunks, overflowCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        footer?.invoke()
    }
}

@Composable
internal fun AgentTextEditPreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    parsed: ParsedAgentTextEdits?,
    diffPath: String,
    metaHeader: @Composable () -> Unit,
    extraHeader: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val error = context.content.editErrorText()
    val editCount = parsed?.edits?.size ?: 0
    var expandedIndices by remember(context.tool.toolCallId, editCount) {
        mutableStateOf((0 until minOf(editCount, DEFAULT_EXPANDED_PREVIEW_HUNKS)).toSet())
    }
    var showRawDetails by remember(context.tool.toolCallId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxHeight(0.8f)
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CardGroupIcon(
                icon = renderer.icon(context),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = renderer.title(context),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = context.tool.toolName,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
        }

        if (parsed != null) {
            metaHeader()
            extraHeader?.invoke()

            if (parsed.edits.isNotEmpty()) {
                if (parsed.edits.size > DEFAULT_EXPANDED_PREVIEW_HUNKS) {
                    val allExpanded = expandedIndices.size == parsed.edits.size
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_agent_edit_hunk_count, parsed.edits.size),
                            style = MaterialTheme.typography.titleSmallEmphasized.copy(
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(
                            onClick = {
                                expandedIndices = if (allExpanded) {
                                    emptySet()
                                } else {
                                    (0 until parsed.edits.size).toSet()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (allExpanded) {
                                        R.string.ex_agent_edit_collapse_all
                                    } else {
                                        R.string.ex_agent_edit_expand_all
                                    },
                                ),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    parsed.edits.fastForEach { hunk ->
                        val isExpanded = hunk.index in expandedIndices
                        PreviewEditHunkCard(
                            hunk = hunk,
                            diffPath = diffPath,
                            showIndex = parsed.edits.size > 1,
                            expanded = isExpanded,
                            onToggle = {
                                expandedIndices = if (isExpanded) {
                                    expandedIndices - hunk.index
                                } else {
                                    expandedIndices + hunk.index
                                }
                            },
                        )
                    }
                }
            }
        } else if (error == null) {
            extraHeader?.invoke()
            Text(
                text = stringResource(R.string.ex_agent_edit_preview_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        footer?.invoke()

        CollapsibleRawCallDetails(
            context = context,
            expanded = showRawDetails,
            onToggle = { showRawDetails = !showRawDetails },
        )
    }
}

private fun countEditLines(text: String): Int {
    if (text.isEmpty()) return 0
    val end = when {
        text.length >= 2 && text[text.length - 2] == '\r' && text[text.length - 1] == '\n' -> text.length - 2
        text[text.length - 1] == '\n' -> text.length - 1
        else -> text.length
    }
    if (end <= 0) return 1
    var lines = 1
    for (i in 0 until end) {
        if (text[i] == '\n') lines++
    }
    return lines
}

private fun normalizeDiffLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    if (text == "\n" || text == "\r\n") return listOf("")
    return text.removeSuffix("\r\n").removeSuffix("\n").lines()
}

internal fun computeEditHunkDiff(hunk: AgentEditHunk, path: String): ComputedEditHunkDiff {
    if (hunk.oldText == hunk.newText) {
        return ComputedEditHunkDiff(diff = null, additions = 0, deletions = 0)
    }
    val diff = when {
        // 大段整体替换直接按旧、新片段展示，避免在主线程上对海量行逐对比较。
        hunk.newText.isEmpty() || hunk.oldLineCount + hunk.newLineCount > 400 -> {
            val removed = normalizeDiffLines(hunk.oldText)
            val added = normalizeDiffLines(hunk.newText)
            buildString {
                appendLine("--- a/$path")
                appendLine("+++ b/$path")
                append("@@ -1,${removed.size} +1,${added.size} @@")
                removed.forEach { append("\n-").append(it) }
                added.forEach { append("\n+").append(it) }
            }
        }

        else -> generateUnifiedDiff(hunk.oldText, hunk.newText, path)
    }
    val stats = diff?.let(::parseDiffStats)
    return ComputedEditHunkDiff(
        diff = diff,
        additions = stats?.additions ?: 0,
        deletions = stats?.deletions ?: 0,
    )
}

@Composable
private fun InlineEditHunkCard(
    hunk: AgentEditHunk,
    diffPath: String,
    showIndex: Boolean,
) {
    val computed = remember(hunk, diffPath) { computeEditHunkDiff(hunk, diffPath) }
    val colors = MaterialTheme.semanticColors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showIndex) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Text(
                        text = "#${hunk.index + 1}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                            fontSize = 10.sp,
                        ),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            EditHunkKindBadge(kind = hunk.kind)

            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (computed.additions > 0 || hunk.kind != EditHunkKind.DELETE) {
                    Text(
                        text = "+${computed.additions}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.success.foreground,
                    )
                }
                if (computed.deletions > 0) {
                    Text(
                        text = "-${computed.deletions}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.error.foreground,
                    )
                }
            }
        }

        val diff = computed.diff
        if (diff != null) {
            DiffView(
                diff = diff,
                modifier = Modifier.fillMaxWidth(),
                maxLines = INLINE_EDIT_DIFF_MAX_LINES,
                showFileHeader = false,
            )
        } else {
            Text(
                text = stringResource(R.string.ex_agent_edit_no_visual_diff),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun PreviewEditHunkCard(
    hunk: AgentEditHunk,
    diffPath: String,
    showIndex: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    // 折叠态不触发 unified diff 计算，展开后再按需计算完整差异。
    val computed = if (expanded) {
        remember(hunk, diffPath) { computeEditHunkDiff(hunk, diffPath) }
    } else {
        null
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (showIndex) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = "#${hunk.index + 1}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                                fontSize = 10.sp,
                            ),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                EditHunkKindBadge(kind = hunk.kind)

                if (!expanded && hunk.previewAnchor.isNotEmpty()) {
                    Text(
                        text = hunk.previewAnchor,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                if (computed != null) {
                    val colors = MaterialTheme.semanticColors
                    if (computed.additions > 0 || hunk.kind != EditHunkKind.DELETE) {
                        Text(
                            text = "+${computed.additions}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.success.foreground,
                        )
                    }
                    if (computed.deletions > 0) {
                        Text(
                            text = "-${computed.deletions}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.error.foreground,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(
                            R.string.ex_agent_edit_hunk_lines,
                            hunk.oldLineCount,
                            hunk.newLineCount,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded && computed != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                ) {
                    val diff = computed.diff
                    if (diff != null) {
                        DiffView(
                            diff = diff,
                            modifier = Modifier.fillMaxWidth(),
                            showFileHeader = false,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.ex_agent_edit_no_visual_diff),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditHunkKindBadge(kind: EditHunkKind) {
    val (labelRes, bg, fg) = when (kind) {
        EditHunkKind.DELETE -> Triple(
            R.string.ex_agent_edit_op_delete,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )

        EditHunkKind.REPLACE -> Triple(
            R.string.ex_agent_edit_op_replace,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )

        EditHunkKind.NO_OP -> Triple(
            R.string.ex_agent_edit_no_visual_diff,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun CollapsibleRawCallDetails(
    context: ToolUIContext,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Code,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.ex_agent_edit_raw_details),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 仅在展开后按需脱敏并格式化原始 JSON，避免折叠时产生不必要开销。
            if (expanded) {
                val redactedArgsText = remember(context.tool.toolName, context.arguments) {
                    JsonInstantPretty.encodeToString(
                        redactToolArguments(context.tool.toolName, context.arguments),
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FormItem(
                        label = { Text(stringResource(R.string.ex_agent_redacted_arguments)) },
                    ) {
                        HighlightCodeBlock(
                            code = redactedArgsText,
                            language = "json",
                            style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
                        )
                    }

                    if (context.tool.output.isNotEmpty()) {
                        FormItem(
                            label = { Text(stringResource(R.string.ex_agent_execution_result)) },
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                context.tool.output.fastForEach { part ->
                                    if (part is UIMessagePart.Text) {
                                        val formatted = remember(part.text) {
                                            formatRedactedOutputForDisplay(part.text)
                                        }
                                        HighlightCodeBlock(
                                            code = formatted,
                                            language = "json",
                                            style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun JsonObject.editStrictString(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.editStrField(key: String): String? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.contentOrNull

internal fun JsonObject.editPrimitiveText(key: String): String? =
    get(key)?.jsonPrimitiveOrNull?.contentOrNull

internal fun JsonElement?.editErrorText(): String? =
    editStrField("error")?.takeIf { it.isNotBlank() }
