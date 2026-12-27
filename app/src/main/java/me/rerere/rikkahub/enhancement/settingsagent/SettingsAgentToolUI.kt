package me.rerere.rikkahub.enhancement.settingsagent

import android.content.res.Resources
import android.icu.text.ListFormatter
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillValidator
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import org.koin.compose.koinInject
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.DatabaseRestore
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SlidersHorizontal
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailHeader
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.message.tools.toolDetailSize
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.theme.semanticColors
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val MAX_INLINE_PATCH_ITEMS = 4
private const val COMPACT_QUERY_MAX_CHARS = 20
private const val PATCH_VALUE_SEPARATOR = "\u2002"
private val REDACTED_PRIMITIVE = JsonPrimitive("__REDACTED__")

private data class PatchDiffTextStyles(
    val target: SpanStyle,
    val oldValue: SpanStyle,
    val newValue: SpanStyle,
)

@Composable
private fun rememberPatchDiffTextStyles(): PatchDiffTextStyles {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val primary = MaterialTheme.colorScheme.primary
    return remember(onSurface, primary) {
        PatchDiffTextStyles(
            target = SpanStyle(color = onSurface, fontWeight = FontWeight.Medium),
            oldValue = SpanStyle(textDecoration = TextDecoration.LineThrough),
            newValue = SpanStyle(color = primary, fontWeight = FontWeight.SemiBold),
        )
    }
}

private fun AnnotatedString.Builder.appendPatchTargetTitle(
    title: String,
    styles: PatchDiffTextStyles,
) {
    val target = title.substringBeforeLast(" · ")
    withStyle(styles.target) { append(target) }
    append(title.substring(target.length))
}

private fun AnnotatedString.Builder.appendPatchComparison(
    before: String,
    after: String,
    styles: PatchDiffTextStyles,
    styleBefore: Boolean = true,
    styleAfter: Boolean = true,
) {
    if (styleBefore) {
        withStyle(styles.oldValue) { append(before) }
    } else {
        append(before)
    }
    append(PATCH_VALUE_SEPARATOR)
    if (styleAfter) {
        withStyle(styles.newValue) { append(after) }
    } else {
        append(after)
    }
}

private fun String.isMissingPatchSummary(): Boolean = isBlank() || this == "(missing)"

private fun String.isRedactedPatchValue(): Boolean = this == "__REDACTED__" || this == "[REDACTED]"

private fun isIncompletePatchValue(summary: String, formatted: String): Boolean =
    formatted == "…" && summary != "\"…\""

private fun patchDetailValue(
    diff: SettingDiffItem,
    before: String,
    after: String,
    styles: PatchDiffTextStyles,
): AnnotatedString? {
    if (!diff.hasSummaries) return null
    val hasBefore = !diff.beforeSummary.isMissingPatchSummary()
    val hasAfter = !diff.afterSummary.isMissingPatchSummary()
    val beforeIsPlaceholder =
        !hasBefore || before.isRedactedPatchValue() || isIncompletePatchValue(diff.beforeSummary, before)
    val afterIsPlaceholder =
        !hasAfter || after.isRedactedPatchValue() || isIncompletePatchValue(diff.afterSummary, after)

    // 截断的旧记录可能只留下单侧摘要，不用占位符伪造一次新增或删除。
    val showBefore = hasBefore && diff.op != "add"
    val showAfter = hasAfter && diff.op != "remove"
    if (!showBefore && !showAfter) return null
    if (showBefore && showAfter && (diff.unchanged || before == after)) return AnnotatedString(after)
    return buildAnnotatedString {
        when {
            showBefore && showAfter -> appendPatchComparison(
                before, after, styles,
                styleBefore = !beforeIsPlaceholder,
                styleAfter = !afterIsPlaceholder,
            )
            showBefore -> if (!beforeIsPlaceholder && (diff.op == "remove" || diff.afterSummary == "(missing)")) {
                withStyle(styles.oldValue) { append(before) }
            } else {
                append(before)
            }
            !afterIsPlaceholder && (diff.op == "add" || diff.beforeSummary == "(missing)") ->
                withStyle(styles.newValue) { append(after) }
            else -> append(after)
        }
    }
}

internal fun compactRedactedQuery(raw: String?): String? {
    val cleaned = safeAgentLabel(raw) ?: return null
    if (cleaned.length <= COMPACT_QUERY_MAX_CHARS) return cleaned
    return cleaned.take(COMPACT_QUERY_MAX_CHARS).dropLastWhile { it.isHighSurrogate() } + "…"
}

@Composable
private fun compactReadTitle(
    context: ToolUIContext,
    @StringRes action: Int,
    @StringRes totalLabel: Int,
    page: JsonObject?,
    target: String?,
): String {
    val query = compactRedactedQuery(context.arguments.strField("query"))
    val matches = query?.let { countTextPageMatches(page) }
    val total = context.content?.jsonObjectOrNull?.intField("total")?.takeIf { it >= 0 }
    val length = page?.intField("length")?.takeIf { it >= 0 }
    val outcome = when {
        matches != null -> stringResource(R.string.ex_agent_match_count, matches)
        total != null -> stringResource(totalLabel, total)
        length != null -> stringResource(R.string.ex_agent_character_count, length)
        else -> null
    }
    val parts = if (matches != null) {
        listOfNotNull(stringResource(action), outcome, target, query)
    } else {
        listOfNotNull(stringResource(action), target, outcome, query)
    }
    return parts.distinct().joinToString(" · ")
}

object SettingsAgentToolUI {
    val all: List<ToolUIRenderer> = listOf(
        SettingsOverviewToolUI,
        SettingsSchemaToolUI,
        SettingsGetToolUI,
        ExtensionGetToolUI,
        SkillGetToolUI,
        SettingsEditToolUI,
        SettingsPatchToolUI,
        SettingsRollbackToolUI,
        AssistantDeleteToolUI,
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_SEARCH, R.string.ex_agent_lorebook_search),
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY, R.string.ex_agent_lorebook_upsert_entry),
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY, R.string.ex_agent_lorebook_toggle_entry),
        ExtensionUpsertToolUI,
        ExtensionEditToolUI,
        ExtensionDeleteToolUI,
        SkillEditToolUI,
        SkillWriteToolUI,
        SkillDeleteToolUI,
    )
}

// ---------- Read Tools ----------

private object SettingsOverviewToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_OVERVIEW

    override val genericTitleRes: Int = R.string.ex_agent_read_overview

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.GridView

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(R.string.ex_agent_read_overview)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val action = stringResource(R.string.ex_agent_read_overview)
        val obj = context.content?.jsonObjectOrNull ?: return action
        val parts = buildList {
            (obj["sections"] as? JsonObject)?.size?.let {
                add(stringResource(R.string.ex_agent_section_count, it))
            }
            obj.intField("extensionCount")?.let {
                add(stringResource(R.string.ex_agent_extension_count, it))
            }
            obj.intField("skillCount")?.let {
                add(stringResource(R.string.ex_agent_skill_count, it))
            }
        }
        return if (parts.isNotEmpty()) "$action · ${parts.joinToString(" · ")}" else action
    }

    override fun hasSummary(context: ToolUIContext): Boolean = context.content != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val obj = context.content?.jsonObjectOrNull ?: return
        val sectionsCount = (obj["sections"] as? JsonObject)?.size
        val extCount = obj.intField("extensionCount")
        val skillCount = obj.intField("skillCount")
        val snapshotCount = (obj["snapshots"] as? JsonArray)?.size
        val parts = buildList {
            sectionsCount?.let { add(stringResource(R.string.ex_agent_section_count, it)) }
            extCount?.let { add(stringResource(R.string.ex_agent_extension_count, it)) }
            skillCount?.let { add(stringResource(R.string.ex_agent_skill_count, it)) }
            snapshotCount?.let { add(stringResource(R.string.ex_agent_overview_snapshot_count, it)) }
        }
        if (parts.isNotEmpty()) {
            Text(
                text = parts.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(renderer = this, context = context)
    }
}

@Composable
private fun schemaTitle(path: String): String? {
    val resources = LocalResources.current
    return settingsSchemaTitle(path) { resources.getString(it) }
}

private object SettingsSchemaToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_SCHEMA

    override val genericTitleRes: Int = R.string.ex_agent_query_schema

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Layers01

    @Composable
    override fun title(context: ToolUIContext): String {
        val path = context.arguments.strField("path")?.takeIf { it.isNotBlank() }
        return if (path != null) stringResource(R.string.ex_agent_query_schema_path, path) else stringResource(R.string.ex_agent_query_schema)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val path = context.arguments.strField("path") ?: return stringResource(genericTitleRes)
        return listOfNotNull(stringResource(genericTitleRes), schemaTitle(path)).joinToString(" · ")
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        !context.arguments.strField("path").isNullOrBlank() || context.content.errorText() != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val path = context.arguments.strField("path")?.takeIf { it.isNotBlank() } ?: return
        MonospaceChip(text = path)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(renderer = this, context = context)
    }
}

private object SettingsGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_GET

    override val genericTitleRes: Int = R.string.ex_agent_read_settings

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Settings03

    private fun path(context: ToolUIContext): String? {
        if (isStreamingIncompleteEditArgs(context)) return null
        val result = context.content?.jsonObjectOrNull
        return result.strField("path") ?: result.strField("editPath") ?: context.arguments.strField("path")
    }

    @Composable
    private fun target(context: ToolUIContext, path: String): SettingsReadTarget? {
        val result = context.content?.jsonObjectOrNull
        val query = context.arguments.strField("query")
        val settings = LocalSettings.current
        return remember(path, result, query, settings) {
            resolveSettingsReadTarget(path, result, query, settings)
        }
    }

    @Composable
    private fun readTitle(context: ToolUIContext, compact: Boolean): String {
        val path = path(context) ?: return stringResource(genericTitleRes)
        val target = target(context, path)
        val category = remember(path) { settingsTargetCategory(path) }
        val action = when {
            target?.action == R.string.ex_agent_read_lorebook -> stringResource(target.action)
            target == null -> schemaTitle(path)?.let { stringResource(R.string.ex_agent_read_target, it) }
                ?: stringResource(genericTitleRes)
            category == R.string.ex_agent_path_global -> stringResource(genericTitleRes)
            else -> stringResource(R.string.ex_agent_read_target, stringResource(category))
        }
        return listOfNotNull(
            action,
            target?.labelText(exclude = category),
            if (compact) target?.outcome() else null,
            if (compact) target?.query else null,
        ).joinToString(" · ")
    }

    @Composable
    private fun SettingsReadTarget.labelText(exclude: Int? = null): String? =
        listOfNotNull(name ?: position, label?.takeUnless { it == exclude }?.let { stringResource(it) })
            .joinToString(" · ").ifBlank { null }

    @Composable
    private fun SettingsReadTarget.outcome(): String? = when {
        matches != null -> stringResource(R.string.ex_agent_match_count, matches)
        total != null -> stringResource(R.string.ex_agent_total_settings, total)
        length != null && label != R.string.ex_agent_path_chat_model_id && label != R.string.ex_agent_path_reasoning_level ->
            stringResource(R.string.ex_agent_character_count, length)
        else -> null
    }

    @Composable
    override fun title(context: ToolUIContext): String = readTitle(context, compact = false)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = readTitle(context, compact = true)

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        return !context.arguments.strField("path").isNullOrBlank() ||
            !context.arguments.strField("query").isNullOrBlank() ||
            context.content != null
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        val path = path(context) ?: return
        val target = target(context, path)
        val label = target?.labelText() ?: schemaTitle(path) ?: return
        val outcome = target?.outcome()
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StatusPill(
                text = label,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            if (target?.query != null) {
                StatusPill(
                    text = target.query,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = HugeIcons.Search01,
                )
            }
            if (outcome != null) {
                StatusPill(
                    text = outcome,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(renderer = this, context = context)
    }
}

private object ExtensionGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_GET

    override val genericTitleRes: Int = R.string.ex_agent_view_extension

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String {
        if (isStreamingIncompleteEditArgs(context)) {
            return stringResource(R.string.ex_agent_view_extension)
        }
        val target = compactExtensionTarget(context)
        return if (target != null) {
            stringResource(R.string.ex_agent_view_extension_id, target)
        } else {
            stringResource(R.string.ex_agent_view_extension)
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String = compactReadTitle(
        context,
        genericTitleRes,
        R.string.ex_agent_total_extensions,
        context.content?.jsonObjectOrNull?.get("source")?.jsonObjectOrNull,
        compactExtensionTarget(context),
    )

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        return compactExtensionTarget(context) != null ||
            !context.arguments.strField("query").isNullOrBlank() ||
            context.content != null
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        val contentObj = context.content?.jsonObjectOrNull
        val target = compactExtensionTarget(context)
        val query = context.arguments.strField("query")
            ?.let(::redactFreeTextSecrets)
            ?.takeIf { it.isNotBlank() }
        val total = contentObj?.intField("total")
        val matchCount = if (query != null && context.tool.isExecuted) {
            countTextPageMatches(contentObj?.get("source")?.jsonObjectOrNull)
        } else {
            null
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (target != null) {
                MonospaceChip(text = target)
            } else if (total != null) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_total_extensions, total),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (query != null) {
                StatusPill(
                    text = query,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = HugeIcons.Search01,
                )
            }
            if (matchCount != null) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_match_count, matchCount),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(renderer = this, context = context)
    }
}

internal fun compactExtensionTarget(context: ToolUIContext): String? {
    val result = context.content?.jsonObjectOrNull
    val args = context.arguments.jsonObjectOrNull
    val manifest = args?.get("manifest") as? JsonObject
    val acceptsName = context.tool.toolName == SettingsAgentToolNames.EXTENSION_UPSERT ||
        context.tool.toolName == SettingsAgentToolNames.EXTENSION_GET
    return cleanCompactTargetName(result.stringValue("name"))
        ?: cleanCompactTargetName((result?.get("manifest") as? JsonObject).stringValue("name"))
        ?: cleanCompactTargetName(if (acceptsName) manifest.stringValue("name") ?: args.stringValue("name") else null)
        ?: cleanCompactTargetName(result.stringValue("id") ?: args.stringValue("id") ?: manifest.stringValue("id"))
}

internal fun compactSkillTarget(context: ToolUIContext): String? {
    val result = context.content?.jsonObjectOrNull
    val args = context.arguments.jsonObjectOrNull
    val name = cleanCompactTargetName(result.stringValue("name"))
        ?: cleanCompactTargetName((result?.get("skill") as? JsonObject).stringValue("name"))
        ?: args.stringValue("name")
    return formatCompactSkillTarget(name, result.stringValue("relativePath") ?: args.stringValue("relativePath"))
}

private object SkillGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_GET

    override val genericTitleRes: Int = R.string.ex_agent_view_skill

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Sparkles

    @Composable
    override fun title(context: ToolUIContext): String {
        if (isStreamingIncompleteEditArgs(context)) {
            return stringResource(R.string.ex_agent_view_skill)
        }
        val contentObj = context.content?.jsonObjectOrNull
        val name = (contentObj?.strField("name") ?: context.arguments.strField("name"))
            ?.takeIf { it.isNotBlank() }
        val relPath = (contentObj?.strField("relativePath") ?: context.arguments.strField("relativePath"))
            ?.takeIf { it.isNotBlank() }
        val target = formatSkillFileTarget(name, relPath)
        return if (target != null) {
            stringResource(R.string.ex_agent_view_skill_name, target)
        } else {
            stringResource(R.string.ex_agent_view_skill)
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val result = context.content?.jsonObjectOrNull
        return compactReadTitle(
            context,
            genericTitleRes,
            R.string.ex_agent_total_skills,
            result?.get("content")?.jsonObjectOrNull,
            compactSkillTarget(context),
        )
    }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        return !context.arguments.strField("name").isNullOrBlank() ||
            !context.arguments.strField("query").isNullOrBlank() ||
            context.content != null
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        val contentObj = context.content?.jsonObjectOrNull
        val name = (contentObj?.strField("name") ?: context.arguments.strField("name"))
            ?.takeIf { it.isNotBlank() }
        val relPath = (contentObj?.strField("relativePath") ?: context.arguments.strField("relativePath"))
            ?.takeIf { it.isNotBlank() }
        val fileTarget = formatSkillFileTarget(name, relPath)
        val query = context.arguments.strField("query")
            ?.let(::redactFreeTextSecrets)
            ?.takeIf { it.isNotBlank() }
        val total = contentObj?.intField("total")
        val matchCount = if (query != null && context.tool.isExecuted) {
            countTextPageMatches(contentObj?.get("content")?.jsonObjectOrNull)
        } else {
            null
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (fileTarget != null) {
                MonospaceChip(text = fileTarget)
            } else if (total != null) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_total_skills, total),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (query != null) {
                StatusPill(
                    text = query,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = HugeIcons.Search01,
                )
            }
            if (matchCount != null) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_match_count, matchCount),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(renderer = this, context = context)
    }
}

// ---------- Write / Approval Tools ----------

private object SettingsPatchToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_PATCH

    override val genericTitleRes: Int = R.string.ex_agent_change_settings

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.SlidersHorizontal

    @Composable
    override fun title(context: ToolUIContext): String {
        val diffs = rememberPatchDiffs(context)
        val paths = remember(diffs, context.arguments) {
            if (diffs.isNotEmpty()) diffs.map { it.path } else {
                val operations = context.arguments.jsonObjectOrNull?.get("operations") as? JsonArray
                operations.orEmpty().map { it.jsonObjectOrNull?.strField("path").orEmpty() }
            }
        }
        return patchTitle(paths)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val diffs = rememberPatchDiffs(context)
        return patchTitle(remember(diffs) { diffs.map { it.path } })
    }

    @Composable
    private fun patchTitle(paths: List<String>): String {
        if (paths.isEmpty()) return stringResource(genericTitleRes)
        val resources = LocalResources.current
        val categories = remember(paths, resources.configuration.locales) {
            paths.map(::settingsTargetCategory).distinct().map { resources.getString(it) }
        }
        val label = when {
            categories.size == 1 -> categories.first()
            else -> remember(categories, resources.configuration.locales) {
                ListFormatter.getInstance(resources.configuration.locales[0]).format(categories.take(2)) +
                    if (categories.size > 2) "…" else ""
            }
        }
        return stringResource(R.string.ex_agent_change_target_count, label, paths.size)
    }

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        val diffs = rememberPatchDiffs(context)
        if (diffs.isEmpty()) return null
        val settings = LocalSettings.current
        val resources = LocalResources.current
        val changes = diffs.take(MAX_INLINE_PATCH_ITEMS).map { diff ->
            compactPatchLine(diff, settings, resources)
        }
        val overflow = diffs.size - MAX_INLINE_PATCH_ITEMS
        return ToolCompactEditPreview(
            changes = changes,
            overflow = if (overflow > 0) stringResource(R.string.ex_agent_more_changes, overflow) else null,
        )
    }

    @Composable
    private fun compactPatchLine(diff: SettingDiffItem, settings: Settings, resources: Resources): AnnotatedString {
        val title = patchTargetTitle(diff.path, compact = true)
        val operation = if (diff.op != "replace") patchOpLabel(diff.op) else null
        val unchanged = if (diff.unchanged) stringResource(R.string.ex_agent_patch_unchanged) else null
        val comparison = remember(diff, settings, resources.configuration.locales) {
            if (diff.op != "replace" || diff.unchanged) return@remember null
            compactPatchComparison(diff.path, diff.beforeSummary, diff.afterSummary) { value ->
                formatPatchValue(resources, settings, diff.path, value)
            }
        }
        val styles = rememberPatchDiffTextStyles()
        return buildAnnotatedString {
            if (operation != null) append("$operation · ")
            appendPatchTargetTitle(title, styles)
            if (unchanged != null) append(" · $unchanged")
            if (comparison != null) {
                append("   ")
                appendPatchComparison(comparison.before, comparison.after, styles)
            }
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val navController = LocalNavController.current
        SettingsPatchBody(
            context = context,
            maxItems = MAX_INLINE_PATCH_ITEMS,
            onNavigateToSnapshot = { snapshotId ->
                navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = {
                SettingsPatchBody(
                    context = context,
                    maxItems = Int.MAX_VALUE,
                    onNavigateToSnapshot = { snapshotId ->
                        onDismissRequest()
                        navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                    },
                )
            },
        )
    }
}

private class LorebookToolUI(
    override val toolName: String,
    @StringRes private val titleRes: Int,
) : ToolUIRenderer {
    override val genericTitleRes: Int = titleRes

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Layers01

    @Composable
    override fun title(context: ToolUIContext): String {
        val baseTitle = stringResource(titleRes)
        if (toolName != SettingsAgentToolNames.LOREBOOK_SEARCH || isStreamingIncompleteEditArgs(context)) {
            return baseTitle
        }
        val args = context.arguments.jsonObjectOrNull
        val bookSelector = args?.strField("lorebook_id")?.trim()?.takeIf { it.isNotEmpty() }
        val settings = LocalSettings.current
        val bookLabel = remember(bookSelector, settings.lorebooks) {
            bookSelector?.let { selector ->
                runCatching { settings.lorebooks.resolveAgentLorebook(selector) }.getOrNull()
                    ?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() }
                    ?: selector.redactedLorebookText()
            }
        }
        val query = args?.strField("query")?.trim()?.takeIf { it.isNotEmpty() }?.redactedLorebookText()
        val hint = listOfNotNull(bookLabel, query).joinToString(" · ")
        return if (hint.isNotEmpty()) "$baseTitle · $hint" else baseTitle
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val baseTitle = stringResource(titleRes)
        val result = context.content?.jsonObjectOrNull
        return when (toolName) {
            SettingsAgentToolNames.LOREBOOK_SEARCH -> {
                val args = context.arguments.jsonObjectOrNull
                val rawQuery = args?.strField("query")?.trim()?.takeIf { it.isNotEmpty() }
                val shortQuery = compactRedactedQuery(rawQuery)
                val includeContent = args?.boolField("include_content") == true
                val booksArray = result?.get("lorebooks") as? JsonArray
                val entriesArray = result?.get("entries") as? JsonArray
                val outcome = if (booksArray != null || entriesArray != null) {
                    val hitCount = countLorebookSearchMatches(entriesArray)
                    val entriesSize = entriesArray?.size ?: 0
                    val booksSize = booksArray?.size ?: 0
                    if (hitCount > 0 || (includeContent && rawQuery != null && entriesSize == 0)) {
                        stringResource(R.string.ex_agent_match_count, hitCount)
                    } else {
                        stringResource(R.string.ex_agent_lorebook_search_result, booksSize, entriesSize)
                    }
                } else {
                    null
                }
                listOfNotNull(baseTitle, outcome, shortQuery).joinToString(" · ")
            }

            SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY -> {
                val action = when (result.strField("action")) {
                    "created" -> R.string.prompt_page_add_entry
                    "updated" -> R.string.prompt_page_edit_entry
                    else -> return baseTitle
                }
                "${stringResource(R.string.ex_agent_path_lorebooks)} · ${stringResource(action)}"
            }

            SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> {
                val toggle = resolveLorebookToggle(context.arguments.jsonObjectOrNull, result)
                val count = toggle.count?.takeUnless { it == 1 && toggle.entryName != null }
                listOfNotNull(
                    stringResource(toggle.action),
                    toggle.constantAction?.let { stringResource(it) },
                    toggle.entryName ?: toggle.bookName,
                    count?.let { stringResource(R.string.prompt_page_entries_count_format, it) },
                ).joinToString(" · ")
            }

            else -> baseTitle
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        if (toolName != SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY) return null
        val settings = LocalSettings.current
        val target = remember(context.arguments, context.content, settings.lorebooks) {
            resolveCompactLorebookUpsertTarget(
                arguments = context.arguments.jsonObjectOrNull,
                content = context.content?.jsonObjectOrNull,
                settings = settings,
            )
        } ?: return null
        return ToolCompactEditPreview(target = target)
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        LorebookToolBody(context, MAX_INLINE_PATCH_ITEMS)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(this, context) {
            LorebookToolBody(context, Int.MAX_VALUE, onDismissRequest)
        }
    }
}

internal data class LorebookToggle(
    @StringRes val action: Int,
    @StringRes val constantAction: Int?,
    val entryName: String?,
    val bookName: String?,
    val count: Int?,
)

internal fun resolveLorebookToggle(args: JsonObject?, result: JsonObject?): LorebookToggle {
    val entries = result?.get("updatedEntries") as? JsonArray
    val count = result?.intField("updatedCount")?.takeIf { it >= 0 } ?: entries?.size
    // 每一项都会返回两个最终状态，只有请求明确修改、且完整结果一致的字段才表示本次动作。
    fun confirmed(input: String, output: String): Boolean? {
        if (entries.isNullOrEmpty() || entries.size != count) return null
        val requested = args?.boolField(input) ?: return null
        return requested.takeIf { entries.all { (it as? JsonObject)?.boolField(output) == requested } }
    }
    val constant = when (confirmed("constant_active", "constantActive")) {
        true -> R.string.prompt_page_set_constant_active
        false -> R.string.prompt_page_unset_constant_active
        null -> null
    }
    val action = when (confirmed("enabled", "enabled")) {
        true -> R.string.ex_agent_enable_entry
        false -> R.string.ex_agent_disable_entry
        null -> if (constant != null) R.string.ex_agent_path_lorebooks else R.string.ex_agent_lorebook_toggle_entry
    }
    val entry = entries?.singleOrNull()?.jsonObjectOrNull?.takeIf { count == 1 }
    return LorebookToggle(
        action = action,
        constantAction = constant,
        entryName = cleanCompactTargetName(entry.stringValue("entryName")),
        bookName = cleanCompactTargetName(result.stringValue("lorebookName"))
            ?: cleanCompactTargetName(args.stringValue("lorebook_id")),
        count = count,
    )
}

internal fun resolveCompactLorebookUpsertTarget(
    arguments: JsonObject?,
    content: JsonObject?,
    settings: Settings?,
): String? {
    cleanCompactTargetName(content.stringValue("entryName"))?.let { return it }
    cleanCompactTargetName(arguments.stringValue("name"))?.let { return it }

    val bookSelector = content?.strField("lorebookId")
        ?: arguments?.strField("lorebook_id")
    val book = bookSelector?.trim()?.takeIf { it.isNotEmpty() }?.let { selector ->
        runCatching { settings?.lorebooks?.resolveAgentLorebook(selector) }.getOrNull()
    }
    val entrySelector = content?.strField("entryId") ?: arguments?.strField("entry_id")
    if (book != null && !entrySelector.isNullOrBlank()) {
        val entry = runCatching { book.entries.resolveAgentEntry(entrySelector) }.getOrNull()
        cleanCompactTargetName(entry?.name)?.let { return it }
    }
    return cleanCompactTargetName(arguments.stringValue("entry_id"))
        ?: cleanCompactTargetName(content.stringValue("lorebookName"))
        ?: cleanCompactTargetName(book?.name)
        ?: cleanCompactTargetName(arguments.stringValue("lorebook_id"))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookToolBody(
    context: ToolUIContext,
    maxItems: Int,
    onNavigate: () -> Unit = {},
) {
    val error = context.content.errorText()
    if (error != null) {
        ToolErrorBanner(redactFreeTextSecrets(error))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val result = context.content?.jsonObjectOrNull
        if (context.tool.isExecuted && result != null) {
            val snapshotId = result.strField("snapshotId")
            if (snapshotId != null) {
                val navController = LocalNavController.current
                result.strField("summary")?.let { LorebookToolLine(it) }
                if (result.strField("summary") == null) {
                    result.strField("lorebookName")?.let { LorebookToolLine(it) }
                }
                result.strField("entryName")?.takeIf { it.isNotBlank() }?.let { LorebookToolLine(it) }
                val entries = (result["updatedEntries"] as? JsonArray).orEmpty()
                entries.take(maxItems).forEach { entry ->
                    entry.strField("entryName")?.let { LorebookToolLine(it) }
                }
                LorebookToolOverflow(entries.size, maxItems)
                SnapshotJumpChip(
                    snapshotId = snapshotId,
                    label = stringResource(R.string.ex_agent_snapshot),
                    actionLabel = stringResource(R.string.ex_agent_open_restore),
                    onClick = {
                        onNavigate()
                        navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                    },
                )
            } else {
                val args = context.arguments.jsonObjectOrNull
                val query = args?.strField("query")?.trim()?.takeIf { it.isNotEmpty() }?.redactedLorebookText()
                val includeContent = args?.boolField("include_content") == true
                val books = (result["lorebooks"] as? JsonArray).orEmpty()
                val entriesArray = result["entries"] as? JsonArray
                val entries = entriesArray.orEmpty()
                val hitCount = countLorebookSearchMatches(entriesArray)
                if (query != null || hitCount > 0) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (query != null) {
                            StatusPill(
                                text = query,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                icon = HugeIcons.Search01,
                            )
                        }
                        if (hitCount > 0 || (includeContent && query != null)) {
                            StatusPill(
                                text = stringResource(R.string.ex_agent_match_count, hitCount),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                LorebookToolLine(stringResource(R.string.ex_agent_lorebook_search_result, books.size, entries.size))
                entries.take(maxItems).forEach { entry ->
                    val unnamed = stringResource(R.string.prompt_page_unnamed_entry)
                    val name = entry.strField("name")?.takeIf { it.isNotBlank() } ?: unnamed
                    LorebookToolLine(listOfNotNull(entry.strField("lorebookName"), name).joinToString(" / "))
                }
                if (entries.isEmpty()) books.take(maxItems).forEach { book ->
                    book.strField("lorebookName")?.let { LorebookToolLine(it) }
                }
                LorebookToolOverflow(if (entries.isEmpty()) books.size else entries.size, maxItems)
            }
        } else {
            LorebookToolArguments(context, maxItems)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookToolArguments(context: ToolUIContext, maxItems: Int) {
    val args = redactToolArguments(context.tool.toolName, context.arguments).jsonObjectOrNull ?: return
    val bookSelector = args.strField("lorebook_id")
    if (context.tool.toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) {
        val settings = LocalSettings.current
        val bookLabel = bookSelector?.let { selector ->
            runCatching { settings.lorebooks.resolveAgentLorebook(selector) }.getOrNull()
                ?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() }
                ?: selector.redactedLorebookText()
        }
        val query = args.strField("query")?.trim()?.takeIf { it.isNotEmpty() }?.redactedLorebookText()
        if (bookLabel != null || query != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                bookLabel?.let {
                    StatusPill(
                        text = it,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
                query?.let {
                    StatusPill(
                        text = it,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        icon = HugeIcons.Search01,
                    )
                }
            }
        }
        return
    }

    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val book = bookSelector?.let { runCatching { settings.lorebooks.resolveAgentLorebook(it) }.getOrNull() }
    (book?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() } ?: bookSelector)?.let {
        LorebookToolLine(stringResource(R.string.ex_agent_lorebook_book_name, it))
    }
    val entrySelector = args.strField("entry_id")
    val targets = if (entrySelector != null) listOf(entrySelector) else
        (args["entry_ids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
    targets.take(maxItems).forEach { selector ->
        val entry = runCatching { book?.entries?.resolveAgentEntry(selector) }.getOrNull()
        LorebookToolLine(entry?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() } ?: selector)
    }
    LorebookToolOverflow(targets.size, maxItems)
    if (context.tool.toolName == SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY) {
        val unnamed = stringResource(R.string.prompt_page_unnamed_entry)
        val newName = args.strField("name")?.ifBlank { unnamed }
        if (entrySelector == null) {
            LorebookToolLine(stringResource(R.string.ex_agent_lorebook_add_entry, newName ?: unnamed))
        } else if (newName != null) {
            LorebookToolLine(stringResource(R.string.ex_agent_lorebook_rename_entry, newName))
        }
    }

    val fieldLabels = mapOf(
        "name" to stringResource(R.string.prompt_page_name),
        "content" to stringResource(R.string.prompt_page_injection_content),
        "keywords" to stringResource(R.string.prompt_page_keywords_label),
        "enabled" to stringResource(R.string.prompt_page_enabled),
        "constant_active" to stringResource(R.string.prompt_page_constant_active),
        "position" to stringResource(R.string.prompt_page_injection_position),
        "depth" to stringResource(R.string.prompt_page_inject_depth),
        "priority" to stringResource(R.string.prompt_page_priority_label),
        "scan_depth" to stringResource(R.string.prompt_page_scan_depth),
        "use_regex" to stringResource(R.string.prompt_page_use_regex),
        "case_sensitive" to stringResource(R.string.prompt_page_case_sensitive),
    )
    val fields = fieldLabels.filterKeys { it in args }
    if (fields.isNotEmpty()) {
        val separator = stringResource(R.string.ex_agent_lorebook_field_separator)
        val descriptions = fields.map { (key, label) ->
            when (args.boolField(key)) {
                true -> stringResource(R.string.ex_agent_lorebook_field_on, label)
                false -> stringResource(R.string.ex_agent_lorebook_field_off, label)
                null -> label
            }
        }
        LorebookToolLine(descriptions.joinToString(separator))
    }
    args.strField("reason")?.takeIf { it.isNotBlank() }?.let { LorebookToolLine(it) }
}

@Composable
private fun LorebookToolLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun LorebookToolOverflow(count: Int, maxItems: Int) {
    if (count > maxItems) LorebookToolLine(stringResource(R.string.ex_agent_lorebook_more_entries, count - maxItems))
}

private data class PlannedPatchOp(
    val op: String,
    val path: String,
    val redactedValuePreview: String?,
    val changesDestination: Boolean,
)

@Composable
private fun rememberPatchDiffs(context: ToolUIContext): List<SettingDiffItem> =
    remember(context.content, context.arguments) {
        executedPatchDiffs(context.content?.jsonObjectOrNull, context.arguments.jsonObjectOrNull)
    }

@Composable
private fun patchTargetTitle(path: String, compact: Boolean = false): String {
    val settings = LocalSettings.current
    val resources = LocalResources.current
    return remember(path, settings, compact, resources.configuration.locales) {
        settingsPatchTargetTitle(path, settings, compact) { resources.getString(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsPatchBody(
    context: ToolUIContext,
    maxItems: Int,
    onNavigateToSnapshot: (String) -> Unit,
) {
    val error = context.content.errorText()
    if (error != null) {
        ToolErrorBanner(error)
        return
    }

    val settings = LocalSettings.current
    val resources = LocalResources.current
    if (context.tool.isExecuted) {
        val contentObj = context.content?.jsonObjectOrNull
        val diffs = rememberPatchDiffs(context)
        val snapshotId = contentObj?.strField("snapshotId")?.takeIf { it.isNotBlank() }
        val note = contentObj?.strField("note")?.takeIf { it.isNotBlank() }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (diffs.isNotEmpty()) {
                val visible = diffs.take(maxItems)
                val overflow = (diffs.size - visible.size).coerceAtLeast(0)
                val styles = rememberPatchDiffTextStyles()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    visible.fastForEachIndexed { index, diff ->
                        val title = patchTargetTitle(diff.path)
                        val styledTitle = remember(title, styles) {
                            buildAnnotatedString { appendPatchTargetTitle(title, styles) }
                        }
                        val valueText = remember(diff, settings, resources.configuration.locales, styles) {
                            if (!diff.hasSummaries) {
                                null
                            } else {
                                val before = formatPatchValue(resources, settings, diff.path, diff.beforeSummary)
                                val after = formatPatchValue(resources, settings, diff.path, diff.afterSummary)
                                patchDetailValue(diff, before, after, styles)
                            }
                        }
                        val badgeOp = when {
                            diff.unchanged -> "unchanged"
                            diff.op != "replace" -> diff.op
                            else -> null
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = cardGroupItemShape(index = index, count = visible.size),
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
                                        text = styledTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (badgeOp != null) {
                                        PatchOpBadge(op = badgeOp, shape = CircleShape)
                                    }
                                }
                                if (valueText != null) {
                                    Text(
                                        text = valueText,
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                    if (overflow > 0) {
                        Text(
                            text = stringResource(R.string.ex_agent_more_changes, overflow),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                        )
                    }
                }
            }

            if (snapshotId != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SnapshotJumpChip(
                        snapshotId = snapshotId,
                        label = stringResource(R.string.ex_agent_snapshot),
                        actionLabel = stringResource(R.string.ex_agent_open_restore),
                        onClick = { onNavigateToSnapshot(snapshotId) },
                    )
                }
            }

            if (note != null) {
                val localizedNote = if (note.contains("Existing persisted conversations", ignoreCase = true)) {
                    stringResource(R.string.ex_agent_settings_apply_to_new_chats)
                } else {
                    note
                }
                Text(
                    text = localizedNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        val planned = remember(context.arguments, settings, resources.configuration.locales) {
            (context.arguments.jsonObjectOrNull?.get("operations") as? JsonArray).orEmpty().mapNotNull { item ->
                val obj = item.jsonObjectOrNull ?: return@mapNotNull null
                val op = obj.strField("op") ?: return@mapNotNull null
                val path = obj.strField("path") ?: return@mapNotNull null
                val value = obj["value"]?.takeIf { op != "remove" }
                val preview = value?.let { formatRedactedValuePreview(resources, settings, path, it) }
                PlannedPatchOp(op, path, preview, changesCredentialDestination(path, value))
            }
        }

        if (planned.isEmpty()) {
            Text(
                text = stringResource(R.string.ex_agent_generating_preview),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return
        }

        val visible = planned.take(maxItems)
        val overflow = (planned.size - visible.size).coerceAtLeast(0)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (planned.any { it.changesDestination }) {
                Text(
                    text = stringResource(R.string.ex_agent_credential_destination),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            visible.fastForEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PatchOpBadge(item.op)
                        Text(
                            text = patchTargetTitle(item.path),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (!item.redactedValuePreview.isNullOrBlank()) {
                        Text(
                            text = item.redactedValuePreview,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (overflow > 0) {
                Text(
                    text = stringResource(R.string.ex_agent_more_pending_changes, overflow),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private object SettingsRollbackToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_ROLLBACK

    override val genericTitleRes: Int = R.string.ex_agent_restore_snapshot

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.DatabaseRestore

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(R.string.ex_agent_restore_snapshot)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val restored = context.content?.jsonObjectOrNull?.let { obj ->
            !obj.strField("snapshotId").isNullOrBlank() || !obj.strField("restoredSnapshotId").isNullOrBlank()
        } == true
        return stringResource(
            if (restored) R.string.ex_agent_snapshot_restored else R.string.ex_agent_restore_snapshot,
        )
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val navController = LocalNavController.current
        SettingsRollbackBody(
            context = context,
            onNavigateToSnapshot = { snapshotId ->
                navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = {
                SettingsRollbackBody(
                    context = context,
                    onNavigateToSnapshot = { snapshotId ->
                        onDismissRequest()
                        navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                    },
                )
            },
        )
    }
}

@Composable
private fun SettingsRollbackBody(
    context: ToolUIContext,
    onNavigateToSnapshot: (String) -> Unit,
) {
    val error = context.content.errorText()
    if (error != null) {
        ToolErrorBanner(error)
        return
    }
    val appContext = LocalContext.current
    val targetId = context.content?.jsonObjectOrNull?.strField("snapshotId")
        ?: context.content?.jsonObjectOrNull?.strField("restoredSnapshotId")
        ?: context.arguments.strField("snapshotId")
    val store = remember(appContext) { SettingsSnapshotStore.forContext(appContext) }
    val snapshots by store.snapshotsFlow.collectAsState()
    LaunchedEffect(store) { store.ensureLoaded() }
    val meta = snapshots.find { it.id == targetId }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!targetId.isNullOrBlank()) {
            SnapshotJumpChip(
                snapshotId = targetId,
                label = if (context.tool.isExecuted) stringResource(R.string.ex_agent_restored_to) else stringResource(R.string.ex_agent_target_snapshot),
                actionLabel = stringResource(R.string.ex_agent_open_restore),
                onClick = { onNavigateToSnapshot(targetId) },
            )
        }
        if (meta != null && meta.summary.isNotBlank()) {
            Text(
                text = formatSnapshotSummary(appContext, meta.summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (!context.tool.isExecuted) {
            Text(
                text = stringResource(R.string.ex_agent_backup_before_restore),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private object ExtensionUpsertToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_UPSERT

    override val genericTitleRes: Int = R.string.ex_agent_write_extension

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String {
        val label = extractExtensionMeta(context).let { it.name ?: it.id }
        return if (label != null) stringResource(R.string.ex_agent_write_extension_label, label) else stringResource(genericTitleRes)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        listOfNotNull(stringResource(genericTitleRes), compactExtensionTarget(context)).joinToString(" · ")

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val info = remember(context.arguments, context.content) { extractExtensionMeta(context) }
        val repo = ExtensionRepository.forContext(LocalContext.current)
        val installed by repo.extensionsFlow.collectAsStateWithLifecycle()
        val loaded by produceState(false, repo) {
            value = try {
                repo.listInstalled()
                true
            } catch (_: java.io.IOException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }
        val existing = installed.firstOrNull { it.manifest.id == info.id }
        val hasStoredValues by produceState(false, repo, existing) {
            value = existing != null && try {
                repo.storage.listEntries(existing.manifest.id).isNotEmpty()
            } catch (_: java.io.IOException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }
        val args = context.arguments.jsonObjectOrNull
        val manifestArgs = runCatching { extensionManifestArguments(args ?: JsonObject(emptyMap())) }
            .getOrElse { JsonObject(emptyMap()) }
        val source = args?.strField("source")
        val replacingSource = existing != null && source != null && source != existing.scriptSource
        val effective = remember(info.id, manifestArgs, existing, replacingSource) {
            info.id?.let { id ->
                runCatching { effectiveExtensionManifest(id, manifestArgs, existing, replacingSource) }.getOrNull()
            }
        }
        val enabled = info.enabled ?: existing?.enabled ?: true
        val domains = effective?.permissions?.allowedDomains ?: info.allowedDomains
        val effectiveKv = effective?.permissions?.kv == true
        val effectivePrompt = effective?.capabilities?.contains(ExtensionCapability.PROMPT) == true
        val permissionSeparator = stringResource(R.string.ex_agent_permission_separator)
        val existingRisks = existing?.manifest?.let { manifest ->
            buildList {
                if (manifest.permissions.kv || hasStoredValues) add(stringResource(R.string.ex_agent_kv_storage))
                if (ExtensionCapability.PROMPT in manifest.capabilities) add(stringResource(R.string.ex_agent_prompt))
                if (manifest.permissions.allowedDomains.isNotEmpty()) add(stringResource(R.string.ex_agent_network_access))
            }
        }.orEmpty()
        val grantedPermissions = buildList {
            if (effectiveKv) add(stringResource(R.string.ex_agent_kv_storage))
            if (effectivePrompt) add(stringResource(R.string.ex_agent_prompt_injection))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                info.id?.let { MonospaceChip(text = it) }
                info.version?.let {
                    StatusPill(
                        text = "v$it",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (!context.tool.isExecuted && loaded) {
                    StatusPill(
                        text = if (existing == null) stringResource(R.string.ex_agent_create_extension) else stringResource(R.string.ex_agent_update_extension),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (loaded || info.enabled != null) {
                    StatusPill(
                        text = when {
                            info.enabled != null -> if (enabled) stringResource(R.string.ex_agent_enable) else stringResource(R.string.ex_agent_disable)
                            existing == null -> stringResource(R.string.ex_agent_enabled_by_default)
                            enabled -> stringResource(R.string.ex_agent_keep_enabled)
                            else -> stringResource(R.string.ex_agent_keep_disabled)
                        },
                        containerColor = if (enabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = if (enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (effectiveKv) {
                    StatusPill(
                        text = if (existing?.manifest?.permissions?.kv == true) stringResource(R.string.ex_agent_kv_permission) else stringResource(R.string.ex_agent_grant_kv_permission),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
            if (!context.tool.isExecuted && missingExtensionPermissionDeclaration(existing, manifestArgs, source)) {
                Text(stringResource(R.string.ex_agent_undeclared_permissions), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            } else if (!context.tool.isExecuted && existingRisks.isNotEmpty() && replacingSource) {
                Text(stringResource(R.string.ex_agent_replace_extension_permissions, existingRisks.joinToString(permissionSeparator)), style = MaterialTheme.typography.labelSmall)
            } else if (!context.tool.isExecuted && grantedPermissions.isNotEmpty()) {
                Text(stringResource(R.string.ex_agent_effective_permissions, grantedPermissions.joinToString(permissionSeparator)), style = MaterialTheme.typography.labelSmall)
            }
            effective?.capabilities?.takeIf { it.isNotEmpty() }?.let { capabilities ->
                Text(stringResource(R.string.ex_agent_capabilities, capabilities.joinToString(", ") { it.name.lowercase() }), style = MaterialTheme.typography.labelSmall)
            }
            if (domains.isNotEmpty()) {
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
                            text = stringResource(R.string.ex_agent_domain_permissions, domains.joinToString(", ")),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { Summary(context) },
        )
    }
}

@Composable
private fun assistantDeleteOutcome(result: JsonObject?): String? {
    val conversations = result?.intField("deletedConversations")?.takeIf { it >= 0 }
    val memories = result?.intField("deletedMemories")?.takeIf { it >= 0 }
    return when {
        conversations != null && memories != null && (conversations > 0 || memories > 0) ->
            stringResource(R.string.ex_agent_assistant_deleted_counts, conversations, memories)
        !result.stringValue("assistantId").isNullOrBlank() || !result.stringValue("snapshotId").isNullOrBlank() ->
            stringResource(R.string.ex_agent_assistant_deleted)
        else -> null
    }
}

private object AssistantDeleteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.ASSISTANT_DELETE

    override val genericTitleRes: Int = R.string.ex_agent_delete_assistant

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val resultName = context.content?.jsonObjectOrNull?.strField("assistantName")
            ?.redactedLorebookText()
            ?.takeIf { it.isNotBlank() }
        val selector = context.arguments.strField("assistant_id")?.takeIf { it.isNotBlank() }
        val resolvedName = if (resultName != null) {
            resultName
        } else if (!context.tool.isExecuted && selector != null) {
            val settingsStore: SettingsStore = koinInject()
            val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
            runCatching { settings.assistants.resolveAgentAssistant(selector) }.getOrNull()
                ?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() }
                ?: selector.redactedLorebookText()
        } else {
            selector?.redactedLorebookText()
        }
        return if (!resolvedName.isNullOrBlank()) {
            stringResource(R.string.ex_agent_delete_assistant_name, resolvedName)
        } else {
            stringResource(R.string.ex_agent_delete_assistant)
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val action = stringResource(R.string.ex_agent_delete_assistant)
        val result = context.content?.jsonObjectOrNull
        val name = cleanCompactTargetName(result.stringValue("assistantName"))
            ?: cleanCompactTargetName(context.arguments.jsonObjectOrNull.stringValue("assistant_id"))
        return listOfNotNull(action, name, assistantDeleteOutcome(result)).joinToString(" · ")
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val navController = LocalNavController.current
        AssistantDeleteBody(
            context = context,
            onNavigateToSnapshot = { snapshotId ->
                navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = {
                AssistantDeleteBody(
                    context = context,
                    onNavigateToSnapshot = { snapshotId ->
                        onDismissRequest()
                        navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                    },
                )
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantDeleteBody(
    context: ToolUIContext,
    onNavigateToSnapshot: (String) -> Unit,
) {
    val error = context.content.errorText()
    if (error != null) {
        ToolErrorBanner(error)
        return
    }

    if (context.tool.isExecuted) {
        val result = context.content?.jsonObjectOrNull
        val assistantName = cleanCompactTargetName(result.stringValue("assistantName"))
        val snapshotId = result?.strField("snapshotId")?.takeIf { it.isNotBlank() }
        val statusText = assistantDeleteOutcome(result)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                assistantName?.let { MonospaceChip(text = it) }
                if (statusText != null) StatusPill(
                    text = statusText,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (snapshotId != null) {
                SnapshotJumpChip(
                    snapshotId = snapshotId,
                    label = stringResource(R.string.ex_agent_snapshot),
                    actionLabel = stringResource(R.string.ex_agent_open_restore),
                    onClick = { onNavigateToSnapshot(snapshotId) },
                )
            }
        }
        return
    }

    val selector = context.arguments.strField("assistant_id")?.takeIf { it.isNotBlank() }
    val reason = context.arguments.strField("reason")?.redactedLorebookText()?.takeIf { it.isNotBlank() }
    val settingsStore: SettingsStore = koinInject()
    val conversationRepository: ConversationRepository = koinInject()
    val memoryRepository: MemoryRepository = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val target = remember(settings.assistants, selector) {
        selector?.let { runCatching { settings.assistants.resolveAgentAssistant(it) }.getOrNull() }
    }
    val isCurrentAssistant = target != null && context.assistant?.id == target.id
    val isLastAssistant = target != null && settings.assistants.size <= 1
    val impact by produceState<Pair<Int, Int>?>(null, target?.id) {
        value = if (target == null) null else withContext(Dispatchers.IO) {
            val conversations = runCatching {
                conversationRepository.getConversationsOfAssistant(target.id).first().size
            }.getOrDefault(0)
            val memories = runCatching {
                memoryRepository.getFiles(target.id.toString()).size
            }.getOrDefault(0)
            conversations to memories
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val chipLabel = target?.id?.toString()?.take(8) ?: selector?.redactedLorebookText()
            chipLabel?.let { MonospaceChip(text = it) }
            impact?.let { (conversations, memories) ->
                val hasData = conversations > 0 || memories > 0
                StatusPill(
                    text = if (hasData) {
                        stringResource(R.string.ex_agent_assistant_delete_impact, conversations, memories)
                    } else {
                        stringResource(R.string.ex_agent_assistant_delete_no_data)
                    },
                    containerColor = if (hasData) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (hasData) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                )
            }
        }
        when {
            isCurrentAssistant -> ToolErrorBanner(stringResource(R.string.ex_agent_assistant_delete_current_blocked))
            isLastAssistant -> ToolErrorBanner(stringResource(R.string.ex_agent_assistant_delete_last_blocked))
            else -> Text(
                text = stringResource(R.string.ex_agent_assistant_delete_warning),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (reason != null) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private object ExtensionDeleteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_DELETE

    override val genericTitleRes: Int = R.string.ex_agent_delete_extension

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val label = if (context.tool.isExecuted) compactExtensionTarget(context) else context.arguments.strField("id")
        return if (label != null) stringResource(R.string.ex_agent_delete_extension_id, label) else stringResource(genericTitleRes)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        listOfNotNull(stringResource(genericTitleRes), compactExtensionTarget(context)).joinToString(" · ")

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                id?.let { MonospaceChip(text = it) }
                if (!context.tool.isExecuted || context.content?.jsonObjectOrNull?.boolField("success") == true) StatusPill(
                    text = if (context.tool.isExecuted) stringResource(R.string.ex_agent_extension_deleted) else stringResource(R.string.ex_agent_extension_delete_storage),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { Summary(context) },
        )
    }
}

private object SkillWriteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_WRITE

    override val genericTitleRes: Int = R.string.ex_agent_write_skill

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.content.strField("name") ?: context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        return if (name != null) stringResource(R.string.ex_agent_write_skill_name, name) else stringResource(genericTitleRes)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        listOfNotNull(stringResource(genericTitleRes), compactSkillTarget(context)).joinToString(" · ")

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        val relativePath = context.arguments.strField("relativePath")?.takeIf { it.isNotBlank() } ?: "SKILL.md"
        val skills = koinInject<SkillManager>()
        val existing by produceState(false to false, skills, name, context.tool.isExecuted) {
            value = if (name == null || context.tool.isExecuted) false to false else withContext(Dispatchers.IO) {
                val skill = skills.findSkill(name)
                val builtin = skill?.builtin == true || skills.getBuiltinSkillsDir().listFiles().orEmpty().any {
                    runCatching { SkillValidator.validate(it.resolve("SKILL.md").readText()).getOrNull() == name }
                        .getOrDefault(false)
                }
                builtin to (skill?.builtin == false)
            }
        }
        val overridesBuiltin = context.content?.jsonObjectOrNull?.boolField("overridesBuiltin") ?: existing.first
        val contentLength = context.arguments.strField("content")?.length

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (name != null) {
                MonospaceChip(text = "$name / $relativePath")
            }
            if (!context.tool.isExecuted && contentLength != null) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_character_count, contentLength),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (overridesBuiltin) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_override_builtin_skill),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            if (existing.second) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_overwrite_user_skill),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { Summary(context) },
        )
    }
}

private object SkillDeleteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_DELETE

    override val genericTitleRes: Int = R.string.ex_agent_delete_skill

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.content.strField("name") ?: context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        return if (name != null) stringResource(R.string.ex_agent_delete_skill_name, name) else stringResource(genericTitleRes)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val path = context.content.strField("relativePath") ?: context.arguments.strField("relativePath")
        val action = if (path.isNullOrBlank()) genericTitleRes else R.string.skill_detail_page_delete_file
        return listOfNotNull(stringResource(action), compactSkillTarget(context)).joinToString(" · ")
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        val relativePath = context.arguments.strField("relativePath")?.takeIf { it.isNotBlank() }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (name != null) {
                MonospaceChip(text = if (relativePath != null) "$name / $relativePath" else name)
            }
            if (relativePath == null && (!context.tool.isExecuted || context.content?.jsonObjectOrNull?.boolField("success") == true)) {
                StatusPill(
                    text = if (context.tool.isExecuted) stringResource(R.string.ex_agent_skill_deleted) else stringResource(R.string.ex_agent_delete_entire_skill),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { Summary(context) },
        )
    }
}

// ---------- Message-Level Snapshot Rollback Strip ----------

internal data class SettingsSnapshotRef(
    val id: String,
    val isRollback: Boolean,
)

internal fun extractMessageSettingsSnapshots(message: UIMessage): List<SettingsSnapshotRef> {
    if (message.role != MessageRole.ASSISTANT) return emptyList()
    val seen = LinkedHashMap<String, SettingsSnapshotRef>()
    message.parts.forEach { part ->
        if (part !is UIMessagePart.Tool || !part.isExecuted) return@forEach
        val isRollback = when (part.toolName) {
            SettingsAgentToolNames.SETTINGS_PATCH,
            SettingsAgentToolNames.SETTINGS_EDIT,
            SettingsAgentToolNames.ASSISTANT_DELETE,
            SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY,
            SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> false
            SettingsAgentToolNames.SETTINGS_ROLLBACK -> true
            else -> return@forEach
        }
        val rawOutput = part.output
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n") { it.text }
            .trim()
        if (rawOutput.isEmpty()) return@forEach
        val json = runCatching { JsonInstant.parseToJsonElement(rawOutput) }.getOrNull() ?: return@forEach
        if (json.errorText() != null) return@forEach
        val ids = listOfNotNull(
            json.strField("snapshotId")?.takeIf { it.isNotBlank() },
            json.strField("restoredSnapshotId")?.takeIf { it.isNotBlank() },
        )
        ids.forEach { id ->
            seen.putIfAbsent(id, SettingsSnapshotRef(id = id, isRollback = isRollback))
        }
    }
    return seen.values.toList()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAgentSnapshotBar(
    message: UIMessage,
    modifier: Modifier = Modifier,
) {
    val snapshots = remember(message.role, message.parts) {
        extractMessageSettingsSnapshots(message)
    }
    if (snapshots.isEmpty()) return

    val navController = LocalNavController.current
    val primarySnapshot = snapshots.last()
    val headline = when {
        snapshots.size > 1 -> stringResource(R.string.ex_agent_snapshots_backed_up, snapshots.size)
        primarySnapshot.isRollback -> stringResource(R.string.ex_agent_snapshot_restored)
        else -> stringResource(R.string.ex_agent_snapshot_backed_up)
    }

    Surface(
        onClick = { navController.navigate(Screen.SettingsAgent(highlightSnapshotId = primarySnapshot.id)) },
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CardGroupIcon(
                    icon = HugeIcons.DatabaseRestore,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )

                if (snapshots.size == 1) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.ex_agent_snapshot_number, primarySnapshot.id.take(8)),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                } else {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ex_agent_view_restore),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            if (snapshots.size > 1) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    snapshots.fastForEach { ref ->
                        val isLatest = ref.id == primarySnapshot.id
                        Surface(
                            onClick = {
                                navController.navigate(Screen.SettingsAgent(highlightSnapshotId = ref.id))
                            },
                            shape = CircleShape,
                            color = if (isLatest) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (isLatest) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "#${ref.id.take(8)}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    maxLines = 1,
                                )
                                Icon(
                                    imageVector = HugeIcons.ArrowRight01,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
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
internal fun SnapshotJumpChip(
    snapshotId: String,
    label: String,
    actionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = HugeIcons.DatabaseRestore,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Text(
                    text = snapshotId.take(8),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                Icon(
                    imageVector = HugeIcons.ArrowRight01,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

// ---------- Shared Preview & UI Primitives ----------

@Composable
private fun SettingsAgentToolPreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    structuredContent: (@Composable () -> Unit)? = null,
) {
    // 只有成功且有结构化详情时才默认收起原始参数和结果。
    val succeeded = context.tool.isExecuted && context.tool.approvalState !is ToolApprovalState.Denied &&
        context.content.errorText() == null
    val collapseRaw = structuredContent != null && succeeded
    var showRawDetails by remember(context.tool.toolCallId, collapseRaw) {
        mutableStateOf(!collapseRaw)
    }

    Column(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToolDetailHeader(
            renderer, context,
            title = if (succeeded) renderer.compactTitle(context) else renderer.title(context),
        )
        structuredContent?.invoke()
        CollapsibleRawCallDetails(
            context = context,
            expanded = showRawDetails,
            onToggle = { showRawDetails = !showRawDetails },
        )
    }
}

@Composable
private fun patchOpLabel(op: String): String = stringResource(
    when (op.lowercase()) {
        "add" -> R.string.add
        "remove" -> R.string.ex_agent_edit_op_delete
        "replace" -> R.string.ex_agent_edit_op_replace
        "merge" -> R.string.ex_agent_patch_merge
        "unchanged" -> R.string.ex_agent_patch_unchanged
        else -> R.string.ex_agent_change_settings
    }
)

@Composable
private fun PatchOpBadge(
    op: String,
    shape: Shape = RoundedCornerShape(6.dp),
) {
    val colors = MaterialTheme.semanticColors
    val (bg, fg) = when (op.lowercase()) {
        "add" -> colors.success.container to colors.success.foreground
        "remove" -> colors.error.container to colors.error.foreground
        "replace" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        "merge" -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = shape,
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = patchOpLabel(op),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(
                horizontal = if (shape == CircleShape) 8.dp else 6.dp,
                vertical = 2.dp,
            ),
        )
    }
}

@Composable
internal fun MonospaceChip(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    icon: ImageVector? = null,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ToolErrorBanner(message: String) {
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
                imageVector = HugeIcons.Alert02,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------- JSON & Redaction Helpers ----------

private data class ExtensionPreviewMeta(
    val id: String?,
    val name: String?,
    val version: String?,
    val enabled: Boolean?,
    val allowedDomains: List<String>,
)

private fun extractExtensionMeta(context: ToolUIContext): ExtensionPreviewMeta {
    val args = context.arguments.jsonObjectOrNull
    val manifest = args?.get("manifest")?.jsonObjectOrNull
    val content = context.content?.jsonObjectOrNull

    val id = content?.strField("id")
        ?: args?.strField("id")
        ?: manifest?.strField("id")
    val name = content?.strField("name")
        ?: manifest?.strField("name")
        ?: args?.strField("name")
    val version = content?.strField("version")
        ?: manifest?.strField("version")
        ?: args?.strField("version")
    val enabled = content?.boolField("enabled")
        ?: args?.boolField("enabled")

    val permissionsObj = manifest?.get("permissions")?.jsonObjectOrNull
        ?: args?.get("permissions")?.jsonObjectOrNull
    val allowedDomains = (permissionsObj?.get("allowedDomains") as? JsonArray)
        .orEmpty()
        .mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.takeIf(String::isNotBlank) }

    return ExtensionPreviewMeta(
        id = id?.takeIf(String::isNotBlank),
        name = name?.takeIf(String::isNotBlank),
        version = version?.takeIf(String::isNotBlank),
        enabled = enabled,
        allowedDomains = allowedDomains,
    )
}

private fun patchKeys(path: String): List<String> = runCatching {
    parseSettingsPath(path).filterIsInstance<PathSegment.Key>().map { it.name }
}.getOrDefault(emptyList())

private fun changesCredentialDestination(path: String, value: JsonElement?): Boolean {
    val sections = setOf(
        "providers", "mcpServers", "webDavConfig", "s3Config", "uploadS3Config", "searchServices",
        "ttsProviders", "asrProviders", "mediaGenerationProviders",
    )
    fun containsUrl(element: JsonElement?): Boolean = when (element) {
        is JsonObject -> element.any { (key, child) -> isUrlKey(key) || containsUrl(child) }
        is JsonArray -> element.any(::containsUrl)
        else -> false
    }
    val keys = patchKeys(path)
    return if (path.isEmpty()) {
        (value as? JsonObject)?.any { (key, child) -> key in sections && containsUrl(child) } == true
    } else {
        keys.firstOrNull() in sections && (keys.lastOrNull()?.let(::isUrlKey) == true || containsUrl(value))
    }
}

private fun redactPatchValue(path: String, value: JsonElement): JsonElement {
    val segments = runCatching { parseSettingsPath(path) }.getOrDefault(emptyList())
    val keys = segments.filterIsInstance<PathSegment.Key>().map { it.name }
    if (keys.takeLast(2) == listOf("quotaQuery", "body")) {
        val wrapped = JsonObject(mapOf("quotaQuery" to JsonObject(mapOf("body" to value))))
        return redactJson(wrapped).jsonObject.getValue("quotaQuery").jsonObject.getValue("body")
    }
    val headerIndex = segments.indexOfLast { it is PathSegment.Key && isHeaders(it.name) }
    if (headerIndex >= 0) {
        val container = (segments[headerIndex] as PathSegment.Key).name
        val tail = segments.drop(headerIndex + 1)
        val field = (tail.lastOrNull() as? PathSegment.Key)?.name
        fun redactHeader(value: JsonElement) =
            redactJson(JsonObject(mapOf(container to value))).jsonObject.getValue(container)
        return when {
            tail.isEmpty() -> redactHeader(value)
            tail.size == 1 && field != null && field.toIntOrNull() == null && field != "-" ->
                redactHeader(JsonObject(mapOf(field to value))).jsonObject.getValue(field)
            tail.size == 1 && value is JsonObject -> redactHeader(value)
            tail.size == 2 && (field == "name" || field == "first") && value is JsonPrimitive -> redactJson(value)
            value == JsonNull || (value is JsonPrimitive && value.content.isBlank()) -> value
            else -> REDACTED_PRIMITIVE
        }
    }
    val targetsSecret = keys.any { key ->
        isSensitiveKey(key) || key.contains("secret", true) ||
            key.equals("customBodies", true)
    }
    val urlKey = keys.lastOrNull()?.takeIf(::isUrlKey)
    if (!targetsSecret && urlKey != null) redactUrlPreview(value, urlKey)?.let { return it }
    val redacted = redactPreviewJson(value)
    if (targetsSecret || urlKey != null) {
        return when (redacted) {
            JsonNull -> JsonNull
            is JsonPrimitive -> if (redacted.content.isBlank()) redacted else REDACTED_PRIMITIVE
            else -> REDACTED_PRIMITIVE
        }
    }
    return redacted
}

private fun formatRedactedValuePreview(resources: Resources, settings: Settings, path: String, value: JsonElement): String {
    val safe = redactPatchValue(path, value)
    // Approvals must identify the destination without showing credentials, paths or query parameters.
    if (safe is JsonPrimitive && safe.isString && changesCredentialDestination(path, safe)) {
        safe.content.toHttpUrlOrNull()?.let { url ->
            return url.newBuilder().username("").password("").encodedPath("/").query(null).fragment(null)
                .build().toString().removeSuffix("/")
        }
    }
    return when (safe) {
        is JsonArray -> resources.getString(R.string.ex_agent_array_preview, safe.size)
        is JsonObject -> resources.getString(R.string.ex_agent_object_preview, safe.size)
        else -> formatPatchValue(resources, settings, path, safe.toString()).take(120)
    }
}

private fun redactPreviewJson(value: JsonElement): JsonElement {
    fun maskDetached(element: JsonElement): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map(::maskDetached))
        is JsonObject -> {
            val shapes = listOf("first" to "second", "name" to "value", "key" to "value")
            val secret = shapes.firstOrNull { (name, field) ->
                field in element && element.strField(name)?.let(::isCredentialName) == true
            }?.second
            JsonObject(element.mapValues { (key, child) ->
                if (key == secret && child != JsonNull) REDACTED_PRIMITIVE else maskDetached(child)
            })
        }
        else -> element
    }
    return maskDetached(redactJson(value))
}

internal fun redactToolArguments(toolName: String, arguments: JsonElement): JsonElement {
    val base = redactPreviewJson(arguments)
    if (toolName == SettingsAgentToolNames.SETTINGS_EDIT ||
        toolName == SettingsAgentToolNames.SKILL_EDIT ||
        toolName == SettingsAgentToolNames.EXTENSION_EDIT ||
        toolName == SettingsAgentToolNames.SETTINGS_GET ||
        toolName == SettingsAgentToolNames.EXTENSION_GET ||
        toolName == SettingsAgentToolNames.SKILL_GET ||
        toolName == SettingsAgentToolNames.LOREBOOK_SEARCH
    ) {
        return redactFreeTextInJson(base)
    }
    if (toolName != SettingsAgentToolNames.SETTINGS_PATCH) return base
    val obj = base as? JsonObject ?: return base
    val ops = (arguments as? JsonObject)?.get("operations") as? JsonArray ?: return base
    val safeOps = JsonArray(ops.map { item ->
        val opObj = item as? JsonObject ?: return@map redactPreviewJson(item)
        val safeOp = redactPreviewJson(opObj).jsonObject
        val path = opObj.strField("path") ?: return@map safeOp
        val value = opObj["value"] ?: return@map safeOp
        JsonObject(safeOp + ("value" to redactPatchValue(path, value)))
    })
    return JsonObject(obj + ("operations" to safeOps))
}

private fun JsonElement?.strField(key: String): String? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.contentOrNull

private fun JsonObject.intField(key: String): Int? =
    get(key)?.jsonPrimitiveOrNull?.intOrNull

private fun JsonObject.boolField(key: String): Boolean? =
    get(key)?.jsonPrimitiveOrNull?.booleanOrNull

private fun JsonElement?.errorText(): String? =
    strField("error")?.takeIf { it.isNotBlank() }
