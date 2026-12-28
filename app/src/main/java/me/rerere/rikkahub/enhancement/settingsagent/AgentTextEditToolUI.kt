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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailHeader
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.message.tools.toolDetailSize
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.DotLoading
import me.rerere.ui.components.FormItem
import me.rerere.ui.richtext.DiffDisplayRow
import me.rerere.ui.richtext.DiffRowKind
import me.rerere.ui.richtext.ExpandableDiffView
import me.rerere.ui.theme.semanticColors

private const val MAX_INLINE_EDIT_HUNKS = 3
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
    val matchOffset: Int? = null,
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
    prompts = promptLabels.mapValues { (_, label) -> stringResource(label) },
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
            matchOffset = obj["matchOffset"].agentMatchOffset(),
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
    val cleaned = safeAgentLabel(raw) ?: return null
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

internal data class ResolvedSettingsEditTitleParts(
    val scope: ToolContextScope?,
    val targetLabel: String?,
    val fieldLabel: String?,
) {
    fun fullTargetLabel(): String? =
        listOfNotNull(targetLabel, fieldLabel).joinToString(" · ").ifBlank { null }
}

internal fun resolveSettingsEditTitleParts(
    rawPath: String,
    content: JsonObject?,
    settings: Settings?,
    labels: SettingsEditFieldLabels = SettingsEditFieldLabels(),
    knownFieldLabel: String? = null,
): ResolvedSettingsEditTitleParts {
    val empty = ResolvedSettingsEditTitleParts(scope = null, targetLabel = null, fieldLabel = null)
    if (isSensitiveSettingsPath(rawPath)) return empty
    val segments = runCatching { parseSettingsPath(rawPath.trim()) }.getOrNull() ?: return empty
    if (segments.isEmpty()) return empty

    val rootKey = (segments[0] as? PathSegment.Key)?.name ?: return empty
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
            val entryLabel = cleanCompactTargetName(content.stringValue("entryName"))
                ?: cleanCompactTargetName(entry?.name)
            val bookLabel = cleanCompactTargetName(content.stringValue("lorebookName"))
                ?: cleanCompactTargetName(book?.name)
            when {
                entryLabel != null -> ResolvedSettingsEditTitleParts(
                    scope = ToolContextScope.LorebookEntry(
                        bookKey = "id:$bookId",
                        entryKey = "id:$entryId",
                        entryName = entryLabel,
                    ),
                    targetLabel = entryLabel,
                    fieldLabel = null,
                )

                bookLabel != null -> ResolvedSettingsEditTitleParts(
                    scope = ToolContextScope.LorebookBook(
                        bookKey = "id:$bookId",
                        bookName = bookLabel,
                    ),
                    targetLabel = bookLabel,
                    fieldLabel = null,
                )

                else -> empty
            }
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
            val regexName = cleanCompactTargetName(regex?.name)
            val assistantName = cleanCompactTargetName(assistant?.name)
            val field = labels.regexFields[(segments[4] as PathSegment.Key).name]
            val scope = when {
                regexName != null -> ToolContextScope.SettingsEntity(
                    collection = "regexes",
                    entityKey = "id:$assistantId/id:$regexId",
                    displayName = regexName,
                )

                assistantName != null -> ToolContextScope.SettingsEntity(
                    collection = "assistants",
                    entityKey = "id:$assistantId",
                    displayName = assistantName,
                )

                else -> null
            }
            ResolvedSettingsEditTitleParts(
                scope = scope,
                targetLabel = regexName ?: assistantName,
                fieldLabel = field,
            )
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
            ResolvedSettingsEditTitleParts(
                scope = assistantName?.let {
                    ToolContextScope.SettingsEntity(
                        collection = "assistants",
                        entityKey = "id:$assistantId",
                        displayName = it,
                    )
                },
                targetLabel = assistantName,
                fieldLabel = fieldLabel,
            )
        }

        // /modeInjections[id=<modeId>]/<field>
        rootKey == "modeInjections" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val modeId = (segments[1] as PathSegment.Id).value
            val mode = settings?.modeInjections?.firstOrNull { it.id.toString() == modeId }
            val modeName = cleanCompactTargetName(mode?.name)
            ResolvedSettingsEditTitleParts(
                scope = modeName?.let {
                    ToolContextScope.SettingsEntity(
                        collection = "modeInjections",
                        entityKey = "id:$modeId",
                        displayName = it,
                    )
                },
                targetLabel = modeName,
                fieldLabel = null,
            )
        }

        // /quickMessages[id=<qmId>]/<field>
        rootKey == "quickMessages" &&
            segments.size == 3 &&
            segments[1] is PathSegment.Id &&
            segments[2] is PathSegment.Key -> {
            val qmId = (segments[1] as PathSegment.Id).value
            val qm = settings?.quickMessages?.firstOrNull { it.id.toString() == qmId }
            val qmTitle = cleanCompactTargetName(qm?.title)
            ResolvedSettingsEditTitleParts(
                scope = qmTitle?.let {
                    ToolContextScope.SettingsEntity(
                        collection = "quickMessages",
                        entityKey = "id:$qmId",
                        displayName = it,
                    )
                },
                targetLabel = qmTitle,
                fieldLabel = null,
            )
        }

        else -> ResolvedSettingsEditTitleParts(
            scope = null,
            targetLabel = null,
            fieldLabel = cleanCompactTargetName(knownFieldLabel),
        )
    }
}

internal fun resolveCompactSettingsEditTarget(
    rawPath: String,
    content: JsonObject?,
    settings: Settings?,
    labels: SettingsEditFieldLabels = SettingsEditFieldLabels(),
    knownFieldLabel: String? = null,
): String? = resolveSettingsEditTitleParts(
    rawPath = rawPath,
    content = content,
    settings = settings,
    labels = labels,
    knownFieldLabel = knownFieldLabel,
).fullTargetLabel()

internal fun extractFirstCompactAgentEditDiff(arguments: JsonElement): CompactDiffLines? =
    firstCompactAgentEditDiff(compactAgentEditTexts(arguments))

private fun firstCompactAgentEditDiff(edits: List<Pair<String, String>>): CompactDiffLines? =
    edits.firstNotNullOfOrNull { (oldText, newText) -> extractCompactDiffLines(oldText, newText) }

private fun compactAgentEditTexts(arguments: JsonElement): List<Pair<String, String>> {
    val edits = arguments.jsonObjectOrNull?.get("edits") as? JsonArray ?: return emptyList()
    return edits.take(MAX_EXTENSION_EDITS).mapNotNull { edit ->
        val obj = edit.jsonObjectOrNull ?: return@mapNotNull null
        val oldText = obj.editStrictString("oldText") ?: return@mapNotNull null
        val newText = obj.editStrictString("newText") ?: return@mapNotNull null
        oldText to newText
    }
}

@Composable
internal fun rememberFirstCompactAgentEditDiff(arguments: JsonElement): CompactDiffLines? {
    val edits = remember(arguments) { compactAgentEditTexts(arguments) }
    val fastSync = edits.sumOf { (old, new) -> old.length.toLong() + new.length } <= SYNC_DIFF_MAX_CHARS
    return rememberDiffCalculation(edits, fastSync, ::firstCompactAgentEditDiff)
}

/**
 * 仅从差异文档的首个变更块取至多一行旧值和一行新值，候选行先脱敏再截取。
 */
internal fun extractCompactDiffLines(
    rawOldText: String,
    rawNewText: String,
): CompactDiffLines? = extractCompactDiffLines(
    buildExpandableTextDiff(rawOldText.ifEmpty { null }, rawNewText.ifEmpty { null }),
)

internal fun extractCompactDiffLines(document: TextDiffDocument?): CompactDiffLines? {
    val firstChange = document?.blocks?.firstOrNull { it is TextDiffBlock.Change } as? TextDiffBlock.Change
        ?: return null
    // 超出精确对齐预算的双侧变更块可能包含原样保留的行。
    if (firstChange.isApproximate) return null
    return compactChangeLines(firstChange.removed, firstChange.added)
}

private fun compactChangeLines(removed: List<String>, added: List<String>): CompactDiffLines? {
    if (removed.isEmpty()) {
        return firstNonBlankRedactedLine(added)?.let { CompactDiffLines(addedLine = truncateCompactDiffLine(it)) }
    }
    if (added.isEmpty()) {
        return firstNonBlankRedactedLine(removed)?.let { CompactDiffLines(removedLine = truncateCompactDiffLine(it)) }
    }

    val pairCount = minOf(removed.size, added.size, COMPACT_DIFF_MAX_SCAN_LINES)
    for (index in 0 until pairCount) {
        val redactedOld = redactFreeTextSecrets(removed[index])
        val redactedNew = redactFreeTextSecrets(added[index])
        if (redactedOld == redactedNew) continue
        focusCompactDiffPair(redactedOld, redactedNew)?.let { return it }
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

            line.startsWith("\\ No newline") -> Unit

            else -> {
                if (inChange) break
            }
        }
    }
    return compactChangeLines(removed, added)
}

private fun firstNonBlankRedactedLine(lines: List<String>): String? {
    for (i in 0 until minOf(lines.size, COMPACT_DIFF_MAX_SCAN_LINES)) {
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
    if (oldLine == newLine) return null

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

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean {
        val rawPath = arguments.jsonObjectOrNull?.editStrField("path")?.trim()
        return rawPath.isNullOrEmpty() || rawPath.startsWith("/lorebooks")
    }

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? {
        val rawPath = extractSettingsEditPath(context) ?: return null
        return resolveSettingsEditTitleParts(
            rawPath = rawPath,
            content = context.content?.jsonObjectOrNull,
            settings = settings,
        ).scope
    }

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    private fun actionTitle(context: ToolUIContext): String {
        val path = extractSettingsEditPath(context) ?: return stringResource(genericTitleRes)
        val category = remember(path) { settingsTargetCategory(path) }
        return when {
            isLorebookEntryContentPath(path) -> stringResource(R.string.prompt_page_edit_lorebook)
            category == R.string.ex_agent_path_global -> stringResource(genericTitleRes)
            else -> stringResource(R.string.ex_agent_edit_target, stringResource(category))
        }
    }

    @Composable
    override fun title(context: ToolUIContext): String = actionTitle(context)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        actionTitle(context)

    @Composable
    private fun targetLabel(context: ToolUIContext): ToolTargetLabel? {
        val rawPath = extractSettingsEditPath(context) ?: return null
        if (isSensitiveSettingsPath(rawPath)) return null
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val knownFieldLabel = labels.prompts[rawPath.removePrefix("/")]
            ?: remember(rawPath) { knownSettingsReadLabel(rawPath) }?.let { stringResource(it) }
        val parts = remember(rawPath, context.content, settings, labels, knownFieldLabel) {
            resolveSettingsEditTitleParts(
                rawPath = rawPath,
                content = context.content?.jsonObjectOrNull,
                settings = settings,
                labels = labels,
                knownFieldLabel = knownFieldLabel,
            )
        }
        return when {
            parts.targetLabel != null -> ToolTargetLabel(
                primary = parts.targetLabel,
                secondary = if (isLorebookEntryContentPath(rawPath)) {
                    stringResource(R.string.ex_agent_path_content)
                } else parts.fieldLabel,
            )

            parts.fieldLabel != null -> ToolTargetLabel(primary = parts.fieldLabel)
            else -> null
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        formatCompactAgentTextEditTitle(action = actionTitle(context), context = context)

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        val rawPath = extractSettingsEditPath(context) ?: return null
        if (isSensitiveSettingsPath(rawPath)) return null
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        val knownFieldLabel = labels.prompts[rawPath.removePrefix("/")]
            ?: remember(rawPath) { knownSettingsReadLabel(rawPath) }?.let { stringResource(it) }
        val target = remember(rawPath, context.content, settings, labels, knownFieldLabel) {
            resolveCompactSettingsEditTarget(
                rawPath = rawPath,
                content = context.content?.jsonObjectOrNull,
                settings = settings,
                labels = labels,
                knownFieldLabel = knownFieldLabel,
            )
        }
        val diff = rememberFirstCompactAgentEditDiff(context.arguments)
        return ToolCompactEditPreview(
            target = target,
            removedLine = diff?.removedLine,
            addedLine = diff?.addedLine,
        ).takeUnless { it.isEmpty }
    }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.editErrorText() != null) return true
        val rawPath = extractSettingsEditPath(context)
        if (rawPath != null && isSensitiveSettingsPath(rawPath)) return false
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val args = context.arguments.jsonObjectOrNull
        val content = context.content?.jsonObjectOrNull
        return !args?.editStrField("path").isNullOrBlank() ||
            !content?.editStrField("path").isNullOrBlank() ||
            (args?.get("edits") as? JsonArray)?.isNotEmpty() == true
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val rawPath = extractSettingsEditPath(context)
        if (rawPath != null && isSensitiveSettingsPath(rawPath)) {
            context.content.editErrorText()?.let { ToolErrorBanner(it) }
            return
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val noteText = remember(context.arguments, context.content, context.tool.isExecuted) {
            extractSettingsEditNote(context)
        }
        val target = if (context.tool.isPending) {
            friendlyTarget(context)?.let { ToolTargetLabel(primary = it.displayLabel) } ?: targetLabel(context)
        } else {
            targetLabel(context)
        }
        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            targetHeader = target?.let { label ->
                { ToolTargetLine(target = label, maxLines = if (context.tool.isPending) Int.MAX_VALUE else 2) }
            },
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = null,
                    parsed = parsed,
                    inline = true,
                    isPending = context.tool.isPending,
                )
            },
            extraHeader = noteText?.takeIf { !context.tool.isExecuted || target == null || parsed == null }?.let { note ->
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
        )
    }

    @Composable
    private fun friendlyTarget(context: ToolUIContext): ResolvedSettingsEditTarget? {
        val rawPath = extractSettingsEditPath(context) ?: return null
        if (isSensitiveSettingsPath(rawPath)) return null
        val settings = LocalSettings.current
        val labels = rememberSettingsEditFieldLabels()
        return remember(rawPath, settings, labels) {
            resolveSettingsEditTarget(rawPath, settings, labels).takeIf { it.isFriendly }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        val rawPath = extractSettingsEditPath(context)
        val sensitive = rawPath != null && isSensitiveSettingsPath(rawPath)
        val resolved = friendlyTarget(context)
        val fallbackTarget = if (resolved == null && !sensitive) targetLabel(context) else null
        val effectiveResolved = resolved ?: fallbackTarget?.let { label ->
            val display = listOfNotNull(label.primary, label.secondary).joinToString(" · ")
            ResolvedSettingsEditTarget(displayLabel = display, stablePath = display, isFriendly = true)
        }
        val parsed = remember(sensitive, context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            if (sensitive) null else parseAgentTextEdits(context)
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
        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
            metaHeader = {
                SettingsEditMetaHeader(
                    resolved = effectiveResolved,
                    parsed = parsed,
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

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean =
        arguments.jsonObjectOrNull?.editStrField("name").isNullOrBlank()

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveAgentSkillContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = formatCompactAgentTextEditTitle(
        action = stringResource(R.string.ex_agent_edit_skill_text),
        context = context,
    )

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        val target = remember(context.arguments, context.content) { compactSkillTarget(context) }
        val diff = rememberFirstCompactAgentEditDiff(context.arguments)
        return ToolCompactEditPreview(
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
        val target = remember(context.arguments, context.content) { compactSkillTarget(context) }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }

        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            targetHeader = target?.let { label ->
                { ToolTargetLine(target = ToolTargetLabel(primary = label)) }
            },
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = if (context.tool.isPending) {
                        extractSkillEditFileTarget(context)?.takeUnless { it == target }
                    } else null,
                    parsed = parsed,
                    inline = true,
                    isPending = context.tool.isPending,
                )
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val target = remember(context.arguments, context.content) { compactSkillTarget(context) }
        val fileTarget = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractSkillEditFileTarget(context) ?: target
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }

        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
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
) {
    val editCount = parsed?.editCount ?: parsed?.edits?.size ?: 0
    val hasExpandAllBar = (parsed?.edits?.size ?: 0) > DEFAULT_EXPANDED_PREVIEW_HUNKS
    val showCount = !hasExpandAllBar && editCount > 1
    val resultLength = parsed?.resultLength
    if (resolved == null && !showCount && resultLength == null) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (resolved != null) {
            if (resolved.isFriendly) {
                val label = if (" · " in resolved.displayLabel) {
                    ToolTargetLabel(
                        primary = resolved.displayLabel.substringBeforeLast(" · "),
                        secondary = resolved.displayLabel.substringAfterLast(" · "),
                    )
                } else {
                    ToolTargetLabel(primary = resolved.displayLabel)
                }
                ToolTargetLine(
                    target = label,
                    maxLines = Int.MAX_VALUE,
                )
            } else {
                MonospaceChip(text = resolved.stablePath)
            }
        }
        if (showCount || resultLength != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (showCount) {
                    Text(
                        text = stringResource(R.string.ex_agent_edit_hunk_count, editCount),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showCount && resultLength != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                resultLength?.let { length ->
                    Text(
                        text = stringResource(R.string.ex_agent_character_count, length),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ---------- Shared Diff UI Components ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentTextEditMetaHeader(
    targetChip: String?,
    parsed: ParsedAgentTextEdits?,
    inline: Boolean = false,
    isPending: Boolean = false,
) {
    val editCount = parsed?.editCount ?: parsed?.edits?.size ?: 0
    val hasExpandAllBar = !inline && (parsed?.edits?.size ?: 0) > DEFAULT_EXPANDED_PREVIEW_HUNKS
    val showCount = when {
        inline && isPending -> editCount > MAX_INLINE_EDIT_HUNKS
        inline -> false
        else -> !hasExpandAllBar && editCount > 1
    }
    val resultLength = if (inline) null else parsed?.resultLength
    if (targetChip == null && !showCount && resultLength == null) return

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        targetChip?.let { MonospaceChip(text = it) }
        if (showCount) {
            Text(
                text = stringResource(R.string.ex_agent_edit_hunk_count, editCount),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = if (inline && isPending) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (showCount && resultLength != null) {
            Text(
                text = "·",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        resultLength?.let { length ->
            Text(
                text = stringResource(R.string.ex_agent_character_count, length),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun AgentTextEditSummary(
    context: ToolUIContext,
    parsed: ParsedAgentTextEdits?,
    metaHeader: @Composable () -> Unit,
    targetHeader: (@Composable () -> Unit)? = null,
    extraHeader: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    errorText: String? = context.content.editErrorText(),
) {
    val error = errorText
    if (error != null) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            targetHeader?.invoke()
            ToolErrorBanner(error)
        }
        return
    }
    if (parsed == null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            targetHeader?.invoke()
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
    val overflowCount = (maxOf(parsed.edits.size, parsed.editCount ?: 0) - visibleEdits.size).coerceAtLeast(0)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        targetHeader?.invoke()
        metaHeader()
        extraHeader?.invoke()

        if (visibleEdits.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visibleEdits.fastForEachIndexed { position, hunk ->
                    InlineEditHunkCard(
                        hunk = hunk,
                        shape = cardGroupItemShape(index = position, count = visibleEdits.size),
                    )
                }
            }
        } else {
            visibleEdits.fastForEach { hunk ->
                InlineEditHunkCard(hunk = hunk)
            }
        }

        if (overflowCount > 0) {
            Text(
                text = stringResource(R.string.ex_agent_edit_more_hunks, overflowCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (context.tool.isPending) {
                val positions = parsed.edits.drop(visibleEdits.size).mapNotNull { hunk ->
                    hunk.matchOffset?.let { "第 ${hunk.index + 1} 处原文位置 $it" }
                }
                if (positions.isNotEmpty()) {
                    Text(
                        text = positions.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        footer?.invoke()
    }
}

@Composable
internal fun AgentTextEditPreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    parsed: ParsedAgentTextEdits?,
    metaHeader: @Composable () -> Unit,
    extraHeader: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    errorText: String? = context.content.editErrorText(),
) {
    val error = errorText
    val expandableIndices = remember(parsed?.edits) {
        parsed?.edits.orEmpty().filter { it.kind != EditHunkKind.NO_OP }.map { it.index }
    }
    var expandedIndices by remember(context.tool.toolCallId, expandableIndices) {
        mutableStateOf(expandableIndices.take(DEFAULT_EXPANDED_PREVIEW_HUNKS).toSet())
    }
    var showRawDetails by remember(context.tool.toolCallId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToolDetailHeader(renderer, context)

        if (error != null) {
            ToolErrorBanner(error)
        }

        if (parsed != null) {
            metaHeader()
            extraHeader?.invoke()

            if (parsed.edits.isNotEmpty()) {
                if (parsed.edits.size > DEFAULT_EXPANDED_PREVIEW_HUNKS) {
                    val allExpanded = expandableIndices.isNotEmpty() && expandableIndices.all { it in expandedIndices }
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
                        if (expandableIndices.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    expandedIndices = if (allExpanded) {
                                        emptySet()
                                    } else {
                                        expandableIndices.toSet()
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
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    parsed.edits.fastForEachIndexed { position, hunk ->
                        val isExpanded = hunk.index in expandedIndices
                        PreviewEditHunkCard(
                            toolCallId = context.tool.toolCallId,
                            hunk = hunk,
                            showIndex = parsed.edits.size > 1,
                            shape = cardGroupItemShape(index = position, count = parsed.edits.size),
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

private sealed interface EditHunkDiffState {
    data object Loading : EditHunkDiffState
    data class Ready(val document: TextDiffDocument?) : EditHunkDiffState
}

@Composable
internal fun <Input, Result> rememberDiffCalculation(
    input: Input,
    fastSync: Boolean,
    calculate: (Input) -> Result,
): Result? {
    if (fastSync) return remember(input) { calculate(input) }
    val result = remember(input) { mutableStateOf<Result?>(null) }
    LaunchedEffect(input) {
        result.value = withContext(Dispatchers.Default) { calculate(input) }
    }
    return result.value
}

internal fun buildEditHunkDiff(hunk: AgentEditHunk): TextDiffDocument? =
    buildExpandableTextDiff(
        before = hunk.oldText.ifEmpty { null },
        after = hunk.newText.ifEmpty { null },
    )

// 聊天只展示第一处实际差异，详情仍用完整文档。不要把截取后的摘要再当作 unified diff 解析。
@Composable
internal fun InlineDiffPreview(preview: CompactDiffLines) {
    val rows = remember(preview) {
        buildList {
            preview.removedLine?.let { add(DiffDisplayRow.Line(DiffRowKind.REMOVED, it)) }
            preview.addedLine?.let { add(DiffDisplayRow.Line(DiffRowKind.ADDED, it)) }
        }
    }
    ExpandableDiffView(rows = rows, onExpandContext = {}, modifier = Modifier.fillMaxWidth())
}

internal fun hasHiddenCompactDiff(
    document: TextDiffDocument,
    preview: CompactDiffLines?,
): Boolean {
    if (document.hasApproximateChanges) return false
    val shownRemoved = if (preview?.removedLine != null) 1 else 0
    val shownAdded = if (preview?.addedLine != null) 1 else 0
    return document.deletions > shownRemoved || document.additions > shownAdded
}

@Composable
private fun InlineEditHunkCard(
    hunk: AgentEditHunk,
    shape: Shape = RoundedCornerShape(12.dp),
) {
    val diff = rememberDiffCalculation(hunk, isFastSyncDiff(hunk.oldText, hunk.newText)) {
        val document = buildEditHunkDiff(it)
        document to extractCompactDiffLines(document)
    }
    val document = diff?.first
    val preview = diff?.second
    val showDeleteBadge = hunk.kind == EditHunkKind.DELETE
    val showNoOp = diff != null && (hunk.kind == EditHunkKind.NO_OP || document == null)
    val showExactStats = document != null && !showNoOp && hasHiddenCompactDiff(document, preview)
    val showApproxLines = document != null && document.hasApproximateChanges
    val showLoading = diff == null
    val hasHeader = showLoading || showDeleteBadge || showNoOp || showExactStats || showApproxLines

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        hunk.matchOffset?.let { EditHunkPosition(it) }
        if (hasHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (showDeleteBadge) {
                    EditHunkKindBadge(kind = EditHunkKind.DELETE)
                } else if (showNoOp) {
                    EditHunkKindBadge(kind = EditHunkKind.NO_OP)
                }

                Spacer(modifier = Modifier.weight(1f))

                when {
                    showLoading -> DotLoading(size = 8.dp)
                    showExactStats && document != null -> DiffStatsRow(
                        additions = document.additions,
                        deletions = document.deletions,
                    )

                    showApproxLines -> Text(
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
            }
        }

        if (preview != null) {
            InlineDiffPreview(preview)
        } else if (diff != null && !showNoOp) {
            Text(
                text = stringResource(R.string.ex_agent_edit_preview_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
internal fun PreviewEditHunkCard(
    toolCallId: String,
    hunk: AgentEditHunk,
    showIndex: Boolean,
    shape: Shape,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    if (hunk.kind == EditHunkKind.NO_OP) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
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
                if (showIndex) {
                    DiffIndexChip(index = hunk.index)
                }
                hunk.matchOffset?.let { EditHunkPosition(it) }
                if (hunk.previewAnchor.isNotEmpty()) {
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
                EditHunkKindBadge(kind = EditHunkKind.NO_OP)
            }
        }
        return
    }

    // 折叠态不触发 diff 计算；短文本同步计算，大段局部修改放到后台线程，复用批量补丁的可展开差异视图。
    val diffState = if (expanded) {
        rememberDiffCalculation(hunk, isFastSyncDiff(hunk.oldText, hunk.newText)) {
            EditHunkDiffState.Ready(buildEditHunkDiff(it))
        } ?: EditHunkDiffState.Loading
    } else {
        null
    }

    var expandedContextIds by remember(toolCallId, hunk) {
        mutableStateOf(emptySet<Int>())
    }
    val readyDoc = (diffState as? EditHunkDiffState.Ready)?.document

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showIndex) {
                    DiffIndexChip(index = hunk.index)
                }

                if (hunk.kind == EditHunkKind.DELETE) {
                    EditHunkKindBadge(kind = EditHunkKind.DELETE)
                }

                hunk.matchOffset?.let { EditHunkPosition(it) }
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

                if (readyDoc != null && !readyDoc.hasApproximateChanges) {
                    DiffStatsRow(
                        additions = readyDoc.additions,
                        deletions = readyDoc.deletions,
                    )
                } else if (diffState !is EditHunkDiffState.Ready || readyDoc != null) {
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

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (diffState) {
                        null, EditHunkDiffState.Loading -> {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DotLoading(size = 8.dp)
                                Text(
                                    text = "正在生成对比…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        is EditHunkDiffState.Ready -> {
                            val doc = diffState.document
                            if (doc != null) {
                                val rows = remember(doc, expandedContextIds) {
                                    doc.toDisplayRows(expandedContextIds)
                                }
                                ExpandableDiffView(
                                    rows = rows,
                                    onExpandContext = { contextId ->
                                        expandedContextIds = expandedContextIds + contextId
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    softWrap = true,
                                )
                                if (expandedContextIds.isNotEmpty()) {
                                    Text(
                                        text = "收起未变更上下文",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .align(Alignment.End)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { expandedContextIds = emptySet() }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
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
                }
            }
        }
    }
}

@Composable
private fun EditHunkKindBadge(kind: EditHunkKind) {
    val colors = MaterialTheme.semanticColors
    val (labelRes, bg, fg) = when (kind) {
        EditHunkKind.DELETE -> Triple(
            R.string.ex_agent_edit_op_delete,
            colors.error.container,
            colors.error.foreground,
        )

        EditHunkKind.NO_OP -> Triple(
            R.string.ex_agent_edit_no_visual_diff,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )

        EditHunkKind.REPLACE -> return
    }
    Surface(
        shape = CircleShape,
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
                val rawRevision = remember(context.content, context.arguments) {
                    context.content?.jsonObjectOrNull?.editPrimitiveText("revision")?.takeIf { it.isNotBlank() }
                        ?: context.arguments.jsonObjectOrNull?.editPrimitiveText("revision")?.takeIf { it.isNotBlank() }
                }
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
                    if (context.tool.toolName.isNotBlank() || rawRevision != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (context.tool.toolName.isNotBlank()) {
                                MonospaceChip(text = context.tool.toolName)
                            }
                            rawRevision?.let { rev ->
                                MonospaceChip(text = "rev ${shortEditRevision(redactFreeTextSecrets(rev))}")
                            }
                        }
                    }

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

@Composable
private fun EditHunkPosition(offset: Int) {
    Text(
        text = "原文位置 $offset",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

private val legacyEditMatchError = Regex("""^(No match for|Ambiguous) edits\[(\d{1,9})]""")

internal fun JsonElement?.editErrorText(): String? {
    if (editStrField("code") == STALE_TOOL_APPROVAL_CODE) {
        return STALE_TOOL_APPROVAL_MESSAGE
    }
    val error = editStrField("error")?.takeIf { it.isNotBlank() } ?: return null
    val legacyMatch = legacyEditMatchError.find(error)
    val index = this?.jsonObjectOrNull?.get("editIndex").agentMatchOffset()
        ?: legacyMatch?.groupValues?.get(2)?.toIntOrNull()
    val edit = index?.let { "第 ${it.toLong() + 1} 处" } ?: "该处"
    val code = editStrField("errorCode") ?: when (legacyMatch?.groupValues?.get(1)) {
        "No match for" -> AgentTextEditErrorCode.NO_MATCH.name
        "Ambiguous" -> AgentTextEditErrorCode.AMBIGUOUS_MATCH.name
        else -> null
    }
    return when (code) {
        AgentTextEditErrorCode.NO_MATCH.name -> "${edit}未找到匹配的原文，本次未修改"
        AgentTextEditErrorCode.AMBIGUOUS_MATCH.name -> "${edit}匹配到多段原文，本次未修改"
        AgentTextEditErrorCode.OFFSET_MISMATCH.name -> "${edit}指定位置与原文不符，本次未修改"
        AgentTextEditErrorCode.INVALID_MATCH_OFFSET.name -> "${edit}指定位置无效，本次未修改"
        AgentTextEditErrorCode.STALE_REVISION.name -> "原文已更新，请重新读取，本次未修改"
        else -> redactFreeTextSecrets(error)
    }
}
