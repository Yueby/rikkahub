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
import androidx.compose.ui.text.style.LineBreak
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
import kotlinx.serialization.json.longOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillValidator
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.enhancement.automation.automationShortLabel
import me.rerere.rikkahub.enhancement.automation.formatRelativeDateTime
import me.rerere.rikkahub.enhancement.automation.formatRunDuration
import me.rerere.rikkahub.enhancement.automation.weekdayShortLabel
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.addsGrantsComparedTo
import me.rerere.rikkahub.enhancement.extensions.detailCapabilityChoices
import org.koin.compose.koinInject
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlarmClock
import me.rerere.hugeicons.stroke.AlarmClockCheck
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.DatabaseRestore
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SlidersHorizontal
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailHeader
import me.rerere.rikkahub.ui.components.message.tools.ToolExpandToggleRow
import me.rerere.rikkahub.ui.components.message.tools.ToolQueryLine
import me.rerere.rikkahub.ui.components.message.tools.ToolSegmentedItemSurface
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.message.tools.resolveSkillContextScope
import me.rerere.rikkahub.ui.components.message.tools.toolDetailSize
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.theme.semanticColors
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.uuid.Uuid

private const val MAX_INLINE_PATCH_ITEMS = 4
private const val COMPACT_QUERY_MAX_CHARS = 20
internal const val PATCH_VALUE_SEPARATOR = "\u2002"
private val REDACTED_PRIMITIVE = JsonPrimitive("__REDACTED__")

internal data class PatchDiffTextStyles(
    val target: SpanStyle,
    val oldValue: SpanStyle,
    val newValue: SpanStyle,
)

@Composable
internal fun rememberPatchDiffTextStyles(): PatchDiffTextStyles {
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

internal fun AnnotatedString.Builder.appendPatchTargetTitle(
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
) {
    withStyle(styles.oldValue) { append(before) }
    append(PATCH_VALUE_SEPARATOR)
    withStyle(styles.newValue) { append(after) }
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
        AutomationToolUI(SettingsAgentToolNames.AUTOMATION_LIST, R.string.ex_agent_automation_list, HugeIcons.AlarmClock),
        AutomationToolUI(SettingsAgentToolNames.AUTOMATION_UPSERT, R.string.ex_agent_automation_upsert, HugeIcons.FileEdit),
        AutomationToolUI(SettingsAgentToolNames.AUTOMATION_TOGGLE, R.string.ex_agent_automation_toggle, HugeIcons.AlarmClockCheck),
        AutomationToolUI(SettingsAgentToolNames.AUTOMATION_DELETE, R.string.ex_agent_automation_delete, HugeIcons.Delete01),
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_SEARCH, R.string.ex_agent_lorebook_search),
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY, R.string.ex_agent_lorebook_upsert_entry),
        LorebookToolUI(SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY, R.string.ex_agent_lorebook_toggle_entry),
        ExtensionUpsertToolUI,
        ExtensionBindToolUI,
        ExtensionEditToolUI,
        ExtensionFilesToolUI,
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
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String =
        stringResource(R.string.ex_agent_read_overview)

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
            obj.intField("automationTaskCount")?.let { add(stringResource(R.string.ex_agent_automation_count, it)) }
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
            obj.intField("automationTaskCount")?.let { add(stringResource(R.string.ex_agent_automation_count, it)) }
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
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { SettingsOverviewReadBody(context) },
        )
    }
}

private class AutomationToolUI(
    override val toolName: String,
    @StringRes override val genericTitleRes: Int,
    private val symbol: ImageVector,
) : ToolUIRenderer {
    override fun icon(context: ToolUIContext) = symbol

    @Composable
    override fun title(context: ToolUIContext) = stringResource(genericTitleRes)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String = stringResource(genericTitleRes)

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? {
        if (toolName != SettingsAgentToolNames.AUTOMATION_LIST) return null
        val result = context.content?.jsonObjectOrNull
        val tasks = (result?.get("tasks") as? JsonArray)?.filterIsInstance<JsonObject>()
        val requestedId = context.arguments.strField("id")
        if (requestedId != null) {
            val single = tasks?.singleOrNull()
            val name = safeAgentLabel(single.strField("name")) ?: requestedId
            return ToolTargetLabel(primary = redactFreeTextSecrets(name))
        }
        val total = result?.intField("total") ?: tasks?.size ?: return null
        return ToolTargetLabel(
            primary = if (total == 0) "暂无任务" else stringResource(R.string.ex_agent_automation_count, total),
        )
    }

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean {
        if (toolName != SettingsAgentToolNames.AUTOMATION_LIST) return hasSummary(context)
        val result = context.content?.jsonObjectOrNull
        if (result.errorText() != null || result.strField("message") != null) return true
        val tasks = (result?.get("tasks") as? JsonArray)?.filterIsInstance<JsonObject>()
        return !tasks.isNullOrEmpty()
    }

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        if (toolName != SettingsAgentToolNames.AUTOMATION_LIST) {
            Summary(context)
            return
        }
        val result = context.content?.jsonObjectOrNull
        val error = result.errorText() ?: result.strField("message")
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        val tasks = (result?.get("tasks") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        if (tasks.isEmpty()) return
        val settings = LocalSettings.current
        val requestedId = context.arguments.strField("id")
        val phoneUseSupported = (result?.get("environment") as? JsonObject)?.boolField("phoneUseSupported")
            ?: PhoneUseManager.isSupported
        val line = if (requestedId != null && tasks.size == 1) {
            automationSummary(
                item = tasks.single(),
                creating = false,
                settings = settings,
                hasResult = true,
                phoneUseSupported = phoneUseSupported,
                explicitArgs = context.arguments.jsonObjectOrNull,
                includeRecentRunsCount = true,
            )
        } else {
            val total = result?.intField("total") ?: tasks.size
            val previewNames = tasks.take(3).mapNotNull { task ->
                safeAgentLabel(task.strField("name"))?.let(::redactFreeTextSecrets)
            }
            if (previewNames.isEmpty()) {
                ""
            } else if (total > previewNames.size) {
                "${previewNames.joinToString(" · ")} 等 $total 项"
            } else {
                previewNames.joinToString(" · ")
            }
        }
        if (line.isNotEmpty()) {
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val result = context.content?.jsonObjectOrNull
        val tasks = result?.get("tasks") as? JsonArray
        val total = result?.intField("total") ?: tasks?.size
        val action = if (toolName == SettingsAgentToolNames.AUTOMATION_TOGGLE) {
            val enabled = result?.boolField("enabled") ?: context.arguments.jsonObjectOrNull?.boolField("enabled")
            when (enabled) {
                true -> "启用定时任务"
                false -> "停用定时任务"
                null -> title(context)
            }
        } else {
            title(context)
        }
        val target = when {
            total == 0 -> "暂无任务"
            total != null && total != 1 -> stringResource(R.string.ex_agent_automation_count, total)
            else -> safeAgentLabel(
                tasks?.singleOrNull().strField("name") ?: result.strField("name") ?: context.arguments.strField("name")
            )
        }
        return listOfNotNull(action, target).joinToString(" · ")
    }

    override fun hasSummary(context: ToolUIContext) = context.content != null || context.arguments.strField("id") != null ||
        context.arguments.strField("name") != null

    @Composable
    override fun Summary(context: ToolUIContext) = Body(context, inline = true)

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(this, context) { Body(context, inline = false) }
    }

    @Composable
    private fun Body(context: ToolUIContext, inline: Boolean) {
        val result = context.content?.jsonObjectOrNull
        val error = result.errorText() ?: result.strField("message")
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        val settings = LocalSettings.current
        val tasks = (result?.get("tasks") as? JsonArray)?.filterIsInstance<JsonObject>()
        val items = tasks ?: listOfNotNull(result ?: context.arguments.jsonObjectOrNull)
        val shown = if (inline) items.take(MAX_INLINE_PATCH_ITEMS) else items
        val creating = toolName == SettingsAgentToolNames.AUTOMATION_UPSERT && context.arguments.strField("id") == null
        val hasResult = result != null
        val explicitArgs = context.arguments.jsonObjectOrNull
        val phoneUseSupported = (result?.get("environment") as? JsonObject)?.boolField("phoneUseSupported")
            ?: PhoneUseManager.isSupported
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val total = result?.intField("total") ?: tasks?.size
            if (total == 0) {
                Text(
                    text = "暂无任务",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (total != null && shown.size < total) {
                Text(
                    text = stringResource(R.string.ex_agent_automation_count, total),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            shown.forEachIndexed { index, item ->
                ToolSegmentedItemSurface(index, shown.size) {
                    val target = safeAgentLabel(item.strField("name")) ?: item.strField("id") ?: context.arguments.strField("id")
                    target?.let { ToolTargetLine(ToolTargetLabel(primary = redactFreeTextSecrets(it))) }
                    val info = automationSummary(
                        item = item,
                        creating = creating,
                        settings = settings,
                        hasResult = hasResult,
                        phoneUseSupported = phoneUseSupported,
                        explicitArgs = explicitArgs,
                        includeRecentRunsCount = toolName == SettingsAgentToolNames.AUTOMATION_LIST,
                    )
                    if (info.isNotEmpty()) {
                        Text(info, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item.strField("prompt")?.let {
                        Text(
                            redactFreeTextSecrets(it), style = MaterialTheme.typography.bodySmall,
                            maxLines = if (inline) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!inline) {
                        item.strField("lastSummary")?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = "上次结果：${redactFreeTextSecrets(it)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (toolName == SettingsAgentToolNames.AUTOMATION_LIST) {
                            val recentRuns = (item["recentRuns"] as? JsonArray)
                                ?.filterIsInstance<JsonObject>()
                                .orEmpty()
                            if (recentRuns.isNotEmpty()) {
                                val now = System.currentTimeMillis()
                                Column(
                                    modifier = Modifier.padding(top = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "近期执行记录（${recentRuns.size} 条）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    recentRuns.forEach { run ->
                                        val startedAt = run.longField("startedAt")
                                        val finishedAt = run.longField("finishedAt")
                                        val statusLabel = run.strField("status")?.let(::localizedAutomationRunStatus)
                                        val headerParts = buildList {
                                            startedAt?.let { add(formatRelativeDateTime(it, now)) }
                                            if (startedAt != null && finishedAt != null) {
                                                add(formatRunDuration(startedAt, finishedAt))
                                            }
                                            statusLabel?.let(::add)
                                            if (run.boolField("isManual") == true) add("手动")
                                            if (run.boolField("isRetry") == true) add("重试")
                                        }
                                        val runSummary = run.strField("summary")
                                            ?.trim()
                                            ?.takeIf { it.isNotEmpty() }
                                            ?.let(::redactFreeTextSecrets)
                                        val line = listOfNotNull(
                                            headerParts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                                            runSummary,
                                        ).joinToString("：")
                                        if (line.isNotEmpty()) {
                                            Text(
                                                text = line,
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
                    }
                }
            }
            if (!inline) (result?.get("environment") as? JsonObject)?.let { env ->
                val phoneUseSupported = env.boolField("phoneUseSupported") == true
                val readiness = buildList {
                    if (phoneUseSupported) {
                        env.strField("phoneUseBackend")?.let(::localizedPhoneUseBackend)?.let { add("操控引擎：$it") }
                        env.strField("shizukuStatus")?.let(::localizedShizukuStatus)?.let { add("Shizuku $it") }
                        env.boolField("hasDevicePin")?.let { add(if (it) "PIN 已设置" else "PIN 未设置") }
                    }
                    env.boolField("canScheduleExactAlarms")?.let { add(if (it) "允许精确闹钟" else "未允许精确闹钟") }
                    env.boolField("ignoringBatteryOptimizations")?.let { add(if (it) "已忽略电池优化" else "受电池优化限制") }
                    if (phoneUseSupported) {
                        env.boolField("floatingWindowReady")?.let { add(if (it) "悬浮窗已就绪" else "悬浮窗未就绪") }
                    }
                }
                if (readiness.isNotEmpty()) {
                    Text(
                        text = readiness.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun localizedPhoneUseBackend(raw: String): String = when (raw) {
    "SHIZUKU" -> "Shizuku 增强"
    "ACCESSIBILITY" -> "无障碍"
    "NONE" -> "未连接"
    else -> raw
}

private fun localizedShizukuStatus(raw: String): String = when (raw) {
    "READY" -> "已就绪"
    "CONNECTING" -> "连接中"
    "DISCONNECTED" -> "连接中断"
    "UNAUTHORIZED" -> "待授权"
    "NOT_RUNNING" -> "未启动"
    "NOT_INSTALLED" -> "未安装"
    "UNSUPPORTED" -> "不支持"
    else -> raw
}

private fun localizedAutomationRunStatus(raw: String): String = when (raw) {
    "SUCCESS" -> "成功"
    "FAILED" -> "失败"
    "TIMEOUT" -> "超时"
    "RUNNING" -> "运行中"
    "SKIPPED" -> "已跳过"
    "NEVER" -> "未执行"
    else -> raw
}

private fun formatAutomationDaysOfWeek(days: Set<Int>): String = when (days) {
    setOf(1, 2, 3, 4, 5) -> "周一至周五"
    setOf(6, 7) -> "周末"
    setOf(1, 2, 3, 4, 5, 6, 7) -> "每天"
    else -> "周" + days.sorted().joinToString("、", transform = ::weekdayShortLabel)
}

private fun automationSummary(
    item: JsonObject,
    creating: Boolean,
    settings: Settings,
    hasResult: Boolean,
    phoneUseSupported: Boolean,
    explicitArgs: JsonObject?,
    includeRecentRunsCount: Boolean = false,
): String {
    val now = System.currentTimeMillis()
    val schedule = item.strField("scheduleType") ?: if (creating) "WEEKLY" else null
    val approval = item.strField("approvalMode") ?: if (creating) "FULL" else null
    val daysOfWeek = if (schedule != "DAILY" && schedule != "ONCE") {
        (item["daysOfWeek"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitiveOrNull?.intOrNull }
            ?.filter { it in 1..7 }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
    val assistantLabel = safeAgentLabel(item.strField("assistantName"))
        ?: item.strField("assistantId")?.let { id ->
            settings.assistants.firstOrNull { it.id.toString() == id }?.name?.let(::safeAgentLabel)
        }
    val modelOverrideLabel = if ("modelIdOverride" in item) {
        val raw = item.strField("modelIdOverride")?.takeIf { it.isNotBlank() }
        when {
            raw != null -> {
                val resolved = Uuid.parseOrNull(raw)?.let { settings.findModelById(it) }?.displayName
                "模型 ${resolved ?: raw}"
            }
            !hasResult -> "模型 跟随助手"
            else -> null
        }
    } else {
        null
    }
    val reasoningOverrideLabel = if ("reasoningLevelOverride" in item) {
        val raw = item.strField("reasoningLevelOverride")?.takeIf { it.isNotBlank() }
        when {
            raw != null -> {
                val label = ReasoningLevel.entries.find { it.name == raw }?.automationShortLabel() ?: raw
                "思考 $label"
            }
            !hasResult -> "思考 跟随助手"
            else -> null
        }
    } else {
        null
    }
    val unlock = item.boolField("unlockBeforeRun")
    val relock = item.boolField("relockAfterRun")
    val lockScreenLabel = if (phoneUseSupported) {
        when {
            unlock == true && relock == true -> "执行前解锁并锁回"
            unlock == true && relock == false -> "执行前解锁（不锁回）"
            unlock == true -> "执行前解锁"
            unlock == false -> "不解锁"
            relock == true -> "完成后锁回"
            relock == false -> "完成后不锁回"
            else -> null
        }
    } else {
        null
    }
    val holidayModeExplicit = !hasResult || (explicitArgs != null && "cnHolidayMode" in explicitArgs)
    val holidayModeLabel = when (item.strField("cnHolidayMode")) {
        "WORKDAYS_ONLY" -> "中国法定工作日（含调休）"
        "NONE" -> if (holidayModeExplicit) "不限节假日" else null
        else -> null
    }
    val randomOffsetExplicit = !hasResult || (explicitArgs != null && "randomOffsetMinutes" in explicitArgs)
    val randomOffsetLabel = item.intField("randomOffsetMinutes")?.let { minutes ->
        when {
            minutes > 0 -> "+0~$minutes 分钟"
            randomOffsetExplicit -> "不偏移"
            else -> null
        }
    }
    val retryExplicit = !hasResult || (explicitArgs != null && "retryOnFailure" in explicitArgs)
    val retryLabel = item.boolField("retryOnFailure")?.let { enabled ->
        when {
            enabled -> "失败自动重试 1 次"
            retryExplicit -> "不自动重试"
            else -> null
        }
    }
    val guardExplicit = !hasResult || (explicitArgs != null && "guardWhenScreenActive" in explicitArgs)
    val guardLabel = if (phoneUseSupported) {
        item.boolField("guardWhenScreenActive")?.let { enabled ->
            when {
                enabled -> "亮屏先提示 5 秒"
                guardExplicit -> "不启用亮屏保护"
                else -> null
            }
        }
    } else {
        null
    }
    val skipNextFlag = item.boolField("skipNext")
    val skipCancelledExplicitly = (!hasResult && skipNextFlag == false) ||
        (explicitArgs?.boolField("skipNext") == false)
    val skipAtMillis = item.longField("skipNextTriggerAtMillis")?.takeIf { it > now }
    val skipLabel = when {
        skipNextFlag == true || skipAtMillis != null -> {
            skipAtMillis?.let { "跳过下一次（${formatRelativeDateTime(it, now)}）" } ?: "跳过下一次"
        }
        skipNextFlag == false && skipCancelledExplicitly -> "恢复下次触发"
        else -> null
    }
    val recentRunsCount = if (includeRecentRunsCount) {
        (item["recentRuns"] as? JsonArray)?.size?.takeIf { it > 0 }
    } else {
        null
    }
    val conversationModeLabel = when (item.strField("conversationMode")) {
        "REUSE_CONVERSATION" -> "复用会话"
        "NEW_CONVERSATION" -> "每次新建"
        else -> null
    }
    val timeoutLabel = item.intField("timeoutSeconds")?.let { sec ->
        if (sec % 60 == 0) "超时 ${sec / 60} 分钟" else "超时 ${sec} 秒"
    }

    return listOfNotNull(
        assistantLabel,
        item.boolField("success")?.takeIf { it }?.let { "已删除" },
        item.boolField("enabled")?.let { if (it) "启用" else "停用" },
        when {
            schedule == "DAILY" -> "每天"
            schedule == "ONCE" -> "一次性"
            daysOfWeek != null -> formatAutomationDaysOfWeek(daysOfWeek)
            schedule == "WEEKLY" -> if (creating) "周一至周五" else "每周"
            else -> null
        },
        if (schedule == "ONCE") null else (item["times"] as? JsonArray)?.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
            ?.joinToString("、") ?: if (creating) "18:05" else null,
        holidayModeLabel,
        randomOffsetLabel,
        item.strField("oneShotEpochMillis")?.toLongOrNull()?.let { formatRelativeDateTime(it, now) },
        skipLabel,
        item.strField("nextTriggerAtMillis")?.toLongOrNull()?.takeUnless { schedule == "ONCE" }
            ?.let { "下次 ${formatRelativeDateTime(it, now)}" },
        modelOverrideLabel,
        reasoningOverrideLabel,
        ToolApprovalMode.entries.find { it.name == approval }?.automationShortLabel(),
        conversationModeLabel,
        lockScreenLabel,
        guardLabel,
        retryLabel,
        timeoutLabel,
        item.strField("lastStatus")?.takeUnless { it == "NEVER" }?.let { "上次 ${localizedAutomationRunStatus(it)}" },
        recentRunsCount?.let { "近期记录 $it 条" },
    ).joinToString(" · ").let(::redactFreeTextSecrets)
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
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String = stringResource(genericTitleRes)

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? {
        val path = context.arguments.strField("path") ?: return null
        val target = schemaTitle(path) ?: return null
        return ToolTargetLabel(primary = target)
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

    private fun schemaCountSummary(context: ToolUIContext): String? {
        val obj = context.content?.jsonObjectOrNull ?: return null
        val properties = (obj["properties"] as? JsonObject)?.size
        val values = (obj["values"] as? JsonArray)?.size
        val variants = (obj["variants"] as? JsonObject)?.size
        val anyOf = (obj["anyOf"] as? JsonArray)?.size
        val parts = buildList {
            properties?.let { add("$it 个字段") }
            values?.let { add("$it 个可选值") }
            variants?.let { add("$it 个变体") }
            anyOf?.let { add("$it 种类型") }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean =
        context.content.errorText() != null || schemaCountSummary(context) != null

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        val summary = remember(context.content) { schemaCountSummary(context) } ?: return
        Text(
            text = summary,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        hasGroupItemSummary(context) ||
            context.arguments.strField("path")?.let { settingsSchemaFields(it).isNotEmpty() } == true

    @Composable
    override fun Summary(context: ToolUIContext) {
        groupItemTitle(context)?.let { ToolTargetLine(target = it) }
        GroupItemSummary(context)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { SettingsSchemaReadBody(context) },
        )
    }
}

@Composable
private fun ReadExcerpt(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

private object SettingsGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_GET

    override val genericTitleRes: Int = R.string.ex_agent_read_settings

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean {
        val rawPath = arguments.strField("path")
        return rawPath.isNullOrBlank() || isEntitySettingsReadPath(rawPath)
    }

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? {
        val rawPath = path(context) ?: return null
        return resolveSettingsReadTarget(
            path = rawPath,
            result = context.content?.jsonObjectOrNull,
            query = context.arguments.strField("query"),
            settings = settings,
        )?.toContextScope()
    }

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
    private fun actionTitle(context: ToolUIContext): String {
        val path = path(context) ?: return stringResource(genericTitleRes)
        val target = target(context, path)
        val category = remember(path) { settingsTargetCategory(path) }
        return when {
            target?.action == R.string.ex_agent_read_lorebook -> stringResource(target.action)
            category == R.string.ex_agent_path_global -> stringResource(genericTitleRes)
            else -> stringResource(R.string.ex_agent_read_target, stringResource(category))
        }
    }

    @Composable
    private fun targetLabel(context: ToolUIContext, fallbackToCategory: Boolean = false): ToolTargetLabel? {
        val path = path(context) ?: return null
        if (isSensitiveSettingsPath(path)) return null
        val target = target(context, path)
        val category = remember(path) { settingsTargetCategory(path) }
        if (target != null) {
            val primary = target.name ?: target.position
            val field = target.label?.takeUnless { it == category }?.let { stringResource(it) }
            return when {
                primary != null -> ToolTargetLabel(primary = primary, secondary = field)
                field != null -> ToolTargetLabel(primary = field)
                fallbackToCategory -> ToolTargetLabel(primary = stringResource(category))
                else -> null
            }
        }
        val schema = schemaTitle(path)
        val categoryText = stringResource(category)
        return when {
            schema != null && schema != categoryText -> ToolTargetLabel(primary = schema)
            fallbackToCategory -> ToolTargetLabel(primary = categoryText)
            else -> null
        }
    }

    @Composable
    private fun SettingsReadTarget.labelText(
        exclude: Int? = null,
        omitTargetName: Boolean = false,
    ): String? = listOfNotNull(
        (name ?: position).takeUnless { omitTargetName },
        label?.takeUnless { it == exclude }?.let { stringResource(it) },
    ).joinToString(" · ").ifBlank { null }

    @Composable
    private fun SettingsReadTarget.outcome(): String? = when {
        valueLabel != null -> stringResource(valueLabel)
        modelId != null -> formatPatchValue(LocalResources.current, LocalSettings.current, "/chatModelId", JsonPrimitive(modelId.toString()).toString())
        injectionNumber != null -> injectionNumber.toString()
        matches != null -> stringResource(R.string.ex_agent_match_count, matches)
        total != null -> stringResource(R.string.ex_agent_total_settings, total)
        length != null && label != R.string.ex_agent_path_chat_model_id && label != R.string.ex_agent_path_reasoning_level ->
            stringResource(R.string.ex_agent_character_count, length)
        else -> null
    }

    @Composable
    override fun title(context: ToolUIContext): String = actionTitle(context)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        actionTitle(context)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String {
        val distinctActions = contexts.map { actionTitle(it) }.distinct()
        return distinctActions.singleOrNull() ?: stringResource(genericTitleRes)
    }

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? =
        targetLabel(context, fallbackToCategory = true)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val path = path(context) ?: return stringResource(genericTitleRes)
        val target = target(context, path)
        val category = remember(path) { settingsTargetCategory(path) }
        return listOfNotNull(
            actionTitle(context),
            target?.labelText(exclude = category),
            target?.outcome(),
            target?.query,
        ).joinToString(" · ")
    }

    private fun SettingsReadTarget.hasOutcome(): Boolean =
        valueLabel != null || modelId != null || injectionNumber != null || matches != null ||
            total != null ||
            (length != null && label != R.string.ex_agent_path_chat_model_id && label != R.string.ex_agent_path_reasoning_level)

    private fun hasTargetLine(context: ToolUIContext): Boolean {
        if (isStreamingIncompleteEditArgs(context)) return false
        val path = path(context) ?: return false
        if (isSensitiveSettingsPath(path)) return false
        val category = settingsTargetCategory(path)
        val target = resolveSettingsReadTarget(path, context.content?.jsonObjectOrNull, context.arguments.strField("query"), settings = null)
        if (target != null) {
            return target.name != null || target.position != null || (target.label != null && target.label != category)
        }
        val fields = settingsSchemaFields(path)
        return fields.size > 1 || (category == R.string.ex_agent_path_global && fields.isNotEmpty())
    }

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val path = path(context) ?: return false
        val target = resolveSettingsReadTarget(path, context.content?.jsonObjectOrNull, context.arguments.strField("query"), settings = null)
            ?: return false
        return target.query != null || target.hasOutcome() || settingsReadExcerpt(path, context.content?.jsonObjectOrNull) != null
    }

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        val path = path(context) ?: return
        val target = target(context, path) ?: return
        val excerpt = remember(path, context.content, target.query) {
            if (target.query == null) settingsReadExcerpt(path, context.content?.jsonObjectOrNull) else null
        }
        if (excerpt != null) {
            ReadExcerpt(excerpt)
            return
        }
        val outcome = target.outcome()
        if (target.query == null && outcome == null) return
        if (target.query != null) {
            ToolQueryLine(query = target.query)
        }
        if (outcome != null) {
            val isScalarValue = target.valueLabel != null || target.modelId != null || target.injectionNumber != null
            Text(
                text = outcome,
                style = if (isScalarValue) {
                    MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                },
                color = if (isScalarValue) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = if (isScalarValue) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        hasGroupItemSummary(context) || hasTargetLine(context)

    @Composable
    override fun Summary(context: ToolUIContext) {
        targetLabel(context, fallbackToCategory = false)?.let {
            ToolTargetLine(target = it)
        }
        GroupItemSummary(context)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { SettingsGetReadBody(context) },
        )
    }
}

private object ExtensionGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_GET

    override val genericTitleRes: Int = R.string.ex_agent_view_extension

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveExtensionContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(R.string.ex_agent_view_extension)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String =
        stringResource(R.string.ex_agent_view_extension)

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? {
        if (isStreamingIncompleteEditArgs(context)) return null
        val target = compactExtensionTarget(context)
        val relPath = extractExtensionGetDisplayPath(context)
        return when {
            target != null -> ToolTargetLabel(primary = target, secondary = relPath)
            relPath != null -> ToolTargetLabel(primary = relPath, monospacePrimary = true)
            else -> null
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val contentObj = context.content?.jsonObjectOrNull
        val searchMatches = countExtensionProjectSearchMatches(contentObj)
        if (searchMatches != null) {
            val action = stringResource(genericTitleRes)
            val query = compactRedactedQuery(context.arguments.strField("query"))
            return listOfNotNull(
                action,
                stringResource(R.string.ex_agent_match_count, searchMatches),
                compactExtensionTarget(context),
                query,
            ).distinct().joinToString(" · ")
        }
        return compactReadTitle(
            context,
            genericTitleRes,
            R.string.ex_agent_total_extensions,
            contentObj?.get("source")?.jsonObjectOrNull,
            compactExtensionTarget(context),
        )
    }

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean {
        if (friendlyExtensionErrorText(context.content) != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val contentObj = context.content?.jsonObjectOrNull
        val target = compactExtensionTarget(context)
        val query = compactRedactedQuery(context.arguments.strField("query"))
        val total = if (target == null) contentObj?.intField("total")?.takeIf { it >= 0 } else null
        val source = contentObj?.get("source")?.jsonObjectOrNull
        val projectSearchMatches = if (query != null && context.tool.isExecuted) {
            countExtensionProjectSearchMatches(contentObj)
        } else null
        val matchCount = projectSearchMatches ?: if (query != null && context.tool.isExecuted) {
            countTextPageMatches(source)
        } else null
        val length = if (matchCount == null) source?.intField("length")?.takeIf { it >= 0 } else null
        val projectMeta = formatExtensionGetProjectMeta(contentObj)
        return total != null || query != null || matchCount != null || length != null ||
            projectMeta != null ||
            agentPageExcerpt(contentObj, "source") != null
    }

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        val error = friendlyExtensionErrorText(context.content)
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        val contentObj = context.content?.jsonObjectOrNull
        val target = compactExtensionTarget(context)
        val query = compactRedactedQuery(context.arguments.strField("query"))
        val total = if (target == null) contentObj?.intField("total")?.takeIf { it >= 0 } else null
        val source = contentObj?.get("source")?.jsonObjectOrNull
        val searchResults = contentObj?.get("searchResults") as? JsonArray
        val projectSearchMatches = if (query != null && context.tool.isExecuted) {
            countExtensionProjectSearchMatches(contentObj)
        } else null
        val matchCount = projectSearchMatches ?: if (query != null && context.tool.isExecuted) {
            countTextPageMatches(source)
        } else null
        val length = if (matchCount == null) source?.intField("length")?.takeIf { it >= 0 } else null
        val projectMeta = remember(contentObj) { formatExtensionGetProjectMeta(contentObj) }
        val hitPaths = remember(searchResults) {
            extractExtensionSearchHitPaths(searchResults)
        }
        val excerpt = remember(contentObj, query) {
            if (query == null) agentPageExcerpt(contentObj, "source") else null
        }
        if (excerpt != null) {
            if (projectMeta != null) {
                Text(
                    text = projectMeta,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ReadExcerpt(excerpt)
            return
        }
        if (total == null && query == null && matchCount == null && length == null && projectMeta == null) return
        if (query != null) {
            ToolQueryLine(query = query)
        }
        val metaText = listOfNotNull(
            total?.let { stringResource(R.string.ex_agent_total_extensions, it) },
            when {
                matchCount != null -> stringResource(R.string.ex_agent_match_count, matchCount)
                length != null -> stringResource(R.string.ex_agent_character_count, length)
                else -> null
            },
            if (hitPaths.isNotEmpty()) {
                val hasMoreFiles = contentObj?.intField("nextSearchOffset") != null
                if (hasMoreFiles) "命中 ${hitPaths.size}+ 个文件" else "命中 ${hitPaths.size} 个文件"
            } else null,
            projectMeta.takeIf { query == null },
        ).joinToString(" · ")
        if (metaText.isNotEmpty()) {
            Text(
                text = metaText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hitPaths.isNotEmpty()) {
            val previewPaths = hitPaths.take(2).joinToString("、") +
                if (hitPaths.size > 2 || contentObj?.intField("nextSearchOffset") != null) "…" else ""
            Text(
                text = previewPaths,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        hasGroupItemSummary(context) ||
            (!isStreamingIncompleteEditArgs(context) &&
                (compactExtensionTarget(context) != null || extractExtensionGetDisplayPath(context) != null))

    @Composable
    override fun Summary(context: ToolUIContext) {
        groupItemTitle(context)?.let { ToolTargetLine(target = it) }
        GroupItemSummary(context)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { ExtensionGetReadBody(context) },
        )
    }
}

internal fun extractExtensionGetDisplayPath(context: ToolUIContext): String? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val argsRel = context.arguments.jsonObjectOrNull?.strField("relativePath")?.trim()?.takeIf { it.isNotEmpty() }
    val contentObj = context.content?.jsonObjectOrNull
    val contentRel = contentObj?.strField("relativePath")?.trim()?.takeIf { it.isNotEmpty() }
    val entry = contentObj?.strField("entry")?.trim()?.takeIf { it.isNotEmpty() }
    val path = when {
        argsRel != null -> contentRel ?: argsRel
        contentRel != null && entry != null && contentRel != entry -> contentRel
        else -> null
    }
    return path?.let(::redactFreeTextSecrets)
}

internal fun extractExtensionSearchHitPaths(searchResults: JsonArray?): List<String> =
    searchResults.orEmpty().mapNotNull { item ->
        item.jsonObjectOrNull?.strField("relativePath")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(::redactFreeTextSecrets)
    }

internal fun countExtensionProjectSearchMatches(contentObj: JsonObject?): Int? {
    val searchResults = contentObj?.get("searchResults") as? JsonArray ?: return null
    return searchResults.sumOf { item ->
        countTextPageMatches(item.jsonObjectOrNull) ?: 0
    }
}

internal fun formatExtensionGetProjectMeta(contentObj: JsonObject?): String? {
    if (contentObj == null) return null
    val kind = contentObj.strField("kind")
    val moduleMode = contentObj.strField("moduleMode")
    val fileCount = contentObj.intField("fileCount")?.takeIf { it > 0 }
    val directoryCount = contentObj.intField("directoryCount")?.takeIf { it > 0 }
    val lockedCount = contentObj.intField("lockedLibraryCount")?.takeIf { it > 0 }
    val isLibrary = kind.equals("library", ignoreCase = true)
    val isEsm = moduleMode.equals("esm", ignoreCase = true)
    val isMultiFile = (fileCount != null && fileCount > 1) || directoryCount != null || lockedCount != null
    if (!isLibrary && !isEsm && !isMultiFile) return null
    return buildList {
        if (isLibrary) add("公共库")
        if (isEsm) add("ESM")
        if (fileCount != null && (fileCount > 1 || directoryCount != null)) {
            val dirPart = directoryCount?.let { " / $it 个目录" }.orEmpty()
            add("$fileCount 个文件$dirPart")
        }
        if (lockedCount != null) add("锁定 $lockedCount 个库")
    }.joinToString(" · ").ifBlank { null }
}

internal fun resolveExtensionContextScope(context: ToolUIContext): ToolContextScope.Extension? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val result = context.content?.jsonObjectOrNull
    val args = context.arguments.jsonObjectOrNull
    val manifest = if (context.tool.toolName == SettingsAgentToolNames.EXTENSION_UPSERT) {
        args?.let { runCatching { parseExtensionUpsert(it).manifest }.getOrNull() }
            ?: if (result == null) return null else null
    } else {
        args?.get("manifest") as? JsonObject
    }
    val acceptsName = context.tool.toolName == SettingsAgentToolNames.EXTENSION_UPSERT ||
        context.tool.toolName == SettingsAgentToolNames.EXTENSION_GET ||
        context.tool.toolName == SettingsAgentToolNames.EXTENSION_FILES
    val explicitName = cleanCompactTargetName(result.stringValue("name"))
        ?: cleanCompactTargetName((result?.get("manifest") as? JsonObject).stringValue("name"))
        ?: cleanCompactTargetName(if (acceptsName) manifest.stringValue("name") ?: args.stringValue("name") else null)
    val rawId = result.stringValue("id") ?: args.stringValue("id") ?: manifest.stringValue("id")
    val normalizedId = rawId?.trim()?.takeIf { it.isNotEmpty() }
    val displayName = explicitName ?: cleanCompactTargetName(normalizedId) ?: return null
    return ToolContextScope.Extension(
        id = normalizedId,
        displayName = displayName,
        hasExplicitName = explicitName != null,
    )
}

internal fun compactExtensionTarget(context: ToolUIContext): String? =
    resolveExtensionContextScope(context)?.displayName

internal fun resolveAgentSkillContextScope(context: ToolUIContext): ToolContextScope.Skill? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val result = context.content?.jsonObjectOrNull
    val args = context.arguments.jsonObjectOrNull
    val name = cleanCompactTargetName(result.stringValue("name"))
        ?: cleanCompactTargetName((result?.get("skill") as? JsonObject).stringValue("name"))
        ?: args.stringValue("name")
    val relativePath = result.stringValue("relativePath") ?: args.stringValue("relativePath")
    return resolveSkillContextScope(rawName = name, rawRelativePath = relativePath)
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

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean =
        arguments.strField("name").isNullOrBlank()

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveAgentSkillContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Sparkles

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(R.string.ex_agent_view_skill)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String =
        stringResource(R.string.ex_agent_view_skill)

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? {
        if (isStreamingIncompleteEditArgs(context)) return null
        val target = compactSkillTarget(context) ?: return null
        return ToolTargetLabel(primary = target)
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

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val contentObj = context.content?.jsonObjectOrNull
        val target = compactSkillTarget(context)
        val query = compactRedactedQuery(context.arguments.strField("query"))
        val total = if (target == null) contentObj?.intField("total")?.takeIf { it >= 0 } else null
        val contentPage = contentObj?.get("content")?.jsonObjectOrNull
        val matchCount = if (query != null && context.tool.isExecuted) countTextPageMatches(contentPage) else null
        val length = if (matchCount == null) contentPage?.intField("length")?.takeIf { it >= 0 } else null
        return total != null || query != null || matchCount != null || length != null ||
            agentPageExcerpt(contentObj, "content") != null
    }

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(redactFreeTextSecrets(error))
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        val contentObj = context.content?.jsonObjectOrNull
        val target = compactSkillTarget(context)
        val query = compactRedactedQuery(context.arguments.strField("query"))
        val total = if (target == null) contentObj?.intField("total")?.takeIf { it >= 0 } else null
        val contentPage = contentObj?.get("content")?.jsonObjectOrNull
        val matchCount = if (query != null && context.tool.isExecuted) countTextPageMatches(contentPage) else null
        val length = if (matchCount == null) contentPage?.intField("length")?.takeIf { it >= 0 } else null
        val excerpt = remember(contentObj, query) {
            if (query == null) agentPageExcerpt(contentObj, "content") else null
        }
        if (excerpt != null) {
            ReadExcerpt(excerpt)
            return
        }
        if (total == null && query == null && matchCount == null && length == null) return
        if (query != null) {
            ToolQueryLine(query = query)
        }
        val metaText = listOfNotNull(
            total?.let { stringResource(R.string.ex_agent_total_skills, it) },
            when {
                matchCount != null -> stringResource(R.string.ex_agent_match_count, matchCount)
                length != null -> stringResource(R.string.ex_agent_character_count, length)
                else -> null
            },
        ).joinToString(" · ")
        if (metaText.isNotEmpty()) {
            Text(
                text = metaText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        hasGroupItemSummary(context) ||
            (!isStreamingIncompleteEditArgs(context) && compactSkillTarget(context) != null)

    @Composable
    override fun Summary(context: ToolUIContext) {
        groupItemTitle(context)?.let { ToolTargetLine(target = it) }
        GroupItemSummary(context)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { SkillGetReadBody(context) },
        )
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
        val categoryIds = remember(paths) {
            paths.map(::settingsTargetCategory).distinct()
        }
        if (paths.size == 1) {
            val onlyCategory = categoryIds.single()
            return if (onlyCategory == R.string.ex_agent_path_global) {
                stringResource(genericTitleRes)
            } else {
                stringResource(R.string.ex_agent_edit_target, stringResource(onlyCategory))
            }
        }
        val categories = remember(categoryIds, resources.configuration.locales) {
            categoryIds.map { resources.getString(it) }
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
        val changes = diffs.take(MAX_INLINE_PATCH_ITEMS).mapIndexed { index, diff ->
            compactPatchLine(context, diffs, index, diff, settings, resources)
        }
        val overflow = diffs.size - MAX_INLINE_PATCH_ITEMS
        return ToolCompactEditPreview(
            changes = changes,
            overflow = if (overflow > 0) stringResource(R.string.ex_agent_more_changes, overflow) else null,
        )
    }

    @Composable
    private fun compactPatchLine(
        context: ToolUIContext,
        diffs: List<SettingDiffItem>,
        index: Int,
        diff: SettingDiffItem,
        settings: Settings,
        resources: Resources,
    ): AnnotatedString {
        val title = patchTargetTitle(diff.path, compact = true)
        val operation = if (diff.op != "replace") patchOpLabel(diff.op) else null
        val textChange = remember(context.tool, index, diff) {
            context.tool.patchTextChange(index, diff)
        }
        val ambiguousRepeated = remember(diffs, index, textChange) {
            textChange == null && hasAmbiguousRepeatedEndpointSummary(diffs, index)
        }
        val isUnchanged = remember(diff, textChange, ambiguousRepeated) {
            !ambiguousRepeated && isEffectivelyUnchangedPatch(diff, textChange)
        }
        val unchanged = if (isUnchanged) stringResource(R.string.ex_agent_patch_unchanged) else null
        val emptyLabel = stringResource(R.string.tool_ui_list_files_empty)
        val addLabel = stringResource(R.string.add)
        val deleteLabel = stringResource(R.string.ex_agent_edit_op_delete)
        val preview = remember(diff, textChange, ambiguousRepeated, settings, resources.configuration.locales, emptyLabel) {
            if (diff.op != "replace" || isUnchanged || ambiguousRepeated) return@remember null
            if (textChange != null) {
                val before = textChange.before
                val after = textChange.after
                if (before == null || after == null) return@remember null
                compactPatchTextPreview(
                    path = diff.path,
                    before = before,
                    after = after,
                    emptyLabel = emptyLabel,
                )
            } else {
                compactPatchComparison(diff.path, diff.beforeSummary, diff.afterSummary) { value ->
                    formatPatchValue(resources, settings, diff.path, value)
                }?.let { CompactPatchPreview.Replaced(it.before, it.after) }
            }
        }
        val styles = rememberPatchDiffTextStyles()
        return buildAnnotatedString {
            if (operation != null) append("$operation · ")
            appendPatchTargetTitle(title, styles)
            if (unchanged != null) append(" · $unchanged")
            when (preview) {
                is CompactPatchPreview.Replaced -> {
                    append("   ")
                    appendPatchComparison(preview.before, preview.after, styles)
                }

                is CompactPatchPreview.Added -> {
                    append("   ")
                    if (!diff.op.equals("add", ignoreCase = true)) {
                        append(addLabel)
                        append(PATCH_VALUE_SEPARATOR)
                    }
                    withStyle(styles.newValue) { append(preview.value) }
                }

                is CompactPatchPreview.Removed -> {
                    append("   ")
                    if (!diff.op.equals("remove", ignoreCase = true)) {
                        append(deleteLabel)
                        append(PATCH_VALUE_SEPARATOR)
                    }
                    withStyle(styles.oldValue) { append(preview.value) }
                }

                null -> Unit
            }
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.content.errorText() != null ||
            !context.tool.isExecuted ||
            executedPatchDiffs(context.content?.jsonObjectOrNull, context.arguments.jsonObjectOrNull).isNotEmpty()

    @Composable
    override fun Summary(context: ToolUIContext) {
        if (context.tool.isExecuted && context.content.errorText() == null) {
            SettingsPatchCompletedSummary(context)
        } else {
            SettingsPatchRequest(context, maxItems = MAX_INLINE_PATCH_ITEMS, inline = true)
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val navController = LocalNavController.current
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = {
                if (context.tool.isExecuted && context.content.errorText() == null) {
                    SettingsPatchDetailBody(
                        context = context,
                        onNavigateToSnapshot = { snapshotId ->
                            onDismissRequest()
                            navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                        },
                    )
                } else {
                    SettingsPatchRequest(context, maxItems = Int.MAX_VALUE)
                }
            },
        )
    }
}

private fun resolveLorebookSearchBook(
    args: JsonObject?,
    settings: Settings?,
): ToolContextScope.LorebookBook? {
    val bookSelector = args?.strField("lorebook_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val resolvedBook = settings?.lorebooks?.let { books ->
        runCatching { books.resolveAgentLorebook(bookSelector) }.getOrNull()
    }
    if (resolvedBook != null) {
        val label = cleanCompactTargetName(resolvedBook.name) ?: return null
        return ToolContextScope.LorebookBook(bookKey = "id:${resolvedBook.id}", bookName = label)
    }
    val label = cleanCompactTargetName(bookSelector) ?: return null
    return ToolContextScope.LorebookBook(bookKey = "name:$label", bookName = label)
}

private fun resolveLorebookUpsertContext(
    arguments: JsonObject?,
    content: JsonObject?,
    settings: Settings?,
): Pair<ToolContextScope?, String?> {
    val bookSelector = content?.strField("lorebookId") ?: arguments?.strField("lorebook_id")
    val book = bookSelector?.trim()?.takeIf { it.isNotEmpty() }?.let { selector ->
        runCatching { settings?.lorebooks?.resolveAgentLorebook(selector) }.getOrNull()
    }
    val entrySelector = content?.strField("entryId") ?: arguments?.strField("entry_id")
    val entry = if (book != null && !entrySelector.isNullOrBlank()) {
        runCatching { book.entries.resolveAgentEntry(entrySelector) }.getOrNull()
    } else {
        null
    }
    val bookLabel = cleanCompactTargetName(content.stringValue("lorebookName"))
        ?: cleanCompactTargetName(book?.name)
        ?: cleanCompactTargetName(arguments.stringValue("lorebook_id"))
    val bookKey = book?.id?.let { "id:$it" }
        ?: content?.strField("lorebookId")?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
        ?: bookLabel?.let { "name:$it" }
    val entryLabel = cleanCompactTargetName(content.stringValue("entryName"))
        ?: cleanCompactTargetName(arguments.stringValue("name"))
        ?: cleanCompactTargetName(entry?.name)
        ?: cleanCompactTargetName(arguments.stringValue("entry_id"))
    if (entryLabel != null) {
        val entryKey = entry?.id?.let { "id:$it" }
            ?: content?.strField("entryId")?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
            ?: "name:$entryLabel"
        return ToolContextScope.LorebookEntry(
            bookKey = bookKey,
            entryKey = entryKey,
            entryName = entryLabel,
        ) to entryLabel
    }
    if (bookLabel != null && bookKey != null) {
        return ToolContextScope.LorebookBook(bookKey = bookKey, bookName = bookLabel) to bookLabel
    }
    return null to null
}

private fun resolveLorebookToggleScope(
    args: JsonObject?,
    result: JsonObject?,
    settings: Settings?,
    toggle: LorebookToggle,
): ToolContextScope? {
    val bookSelector = result?.strField("lorebookId") ?: args?.strField("lorebook_id")
    val book = bookSelector?.trim()?.takeIf { it.isNotEmpty() }?.let { selector ->
        runCatching { settings?.lorebooks?.resolveAgentLorebook(selector) }.getOrNull()
    }
    val bookKey = book?.id?.let { "id:$it" }
        ?: result?.strField("lorebookId")?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
        ?: toggle.bookName?.let { "name:$it" }
    val entryName = toggle.entryName
    if (entryName != null) {
        val entries = result?.get("updatedEntries") as? JsonArray
        val singleEntry = entries?.singleOrNull()?.jsonObjectOrNull
        val entrySelector = singleEntry?.strField("entryId") ?: args?.strField("entry_id")
        val resolvedEntry = if (book != null && !entrySelector.isNullOrBlank()) {
            runCatching { book.entries.resolveAgentEntry(entrySelector) }.getOrNull()
        } else {
            null
        }
        val entryKey = resolvedEntry?.id?.let { "id:$it" }
            ?: singleEntry?.strField("entryId")?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
            ?: "name:$entryName"
        return ToolContextScope.LorebookEntry(
            bookKey = bookKey,
            entryKey = entryKey,
            entryName = entryName,
        )
    }
    val bookName = toggle.bookName
    if (bookName != null && bookKey != null) {
        return ToolContextScope.LorebookBook(bookKey = bookKey, bookName = bookName)
    }
    return null
}

private class LorebookToolUI(
    override val toolName: String,
    @StringRes private val titleRes: Int,
) : ToolUIRenderer {
    override val genericTitleRes: Int = titleRes

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean =
        toolName != SettingsAgentToolNames.LOREBOOK_SEARCH

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? {
        if (isStreamingIncompleteEditArgs(context)) return null
        val args = context.arguments.jsonObjectOrNull
        val result = context.content?.jsonObjectOrNull
        return when (toolName) {
            SettingsAgentToolNames.LOREBOOK_SEARCH -> resolveLorebookSearchBook(args, settings)
            SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY -> resolveLorebookUpsertContext(args, result, settings).first
            SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> {
                val toggle = resolveLorebookToggle(args, result)
                resolveLorebookToggleScope(args, result, settings, toggle)
            }
            else -> null
        }
    }

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Layers01

    @Composable
    override fun title(context: ToolUIContext): String {
        val baseTitle = stringResource(titleRes)
        if (isStreamingIncompleteEditArgs(context)) {
            return baseTitle
        }
        val args = context.arguments.jsonObjectOrNull
        val result = context.content?.jsonObjectOrNull
        return when (toolName) {
            SettingsAgentToolNames.LOREBOOK_SEARCH -> baseTitle

            SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY -> {
                val action = when (result.strField("action")) {
                    "created" -> R.string.prompt_page_add_entry
                    "updated" -> R.string.prompt_page_edit_entry
                    else -> if (args?.strField("entry_id").isNullOrBlank()) {
                        R.string.prompt_page_add_entry
                    } else {
                        R.string.prompt_page_edit_entry
                    }
                }
                "${stringResource(R.string.ex_agent_path_lorebooks)} · ${stringResource(action)}"
            }

            SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> {
                val toggle = resolveLorebookToggle(args, result)
                listOfNotNull(
                    stringResource(toggle.action),
                    toggle.constantAction?.let { stringResource(it) },
                ).joinToString(" · ")
            }

            else -> baseTitle
        }
    }

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun groupHeaderTitle(contexts: List<ToolUIContext>): String? =
        if (toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) stringResource(titleRes) else null

    @Composable
    override fun groupItemTitle(context: ToolUIContext): ToolTargetLabel? {
        if (toolName != SettingsAgentToolNames.LOREBOOK_SEARCH || isStreamingIncompleteEditArgs(context)) {
            return null
        }
        val args = context.arguments.jsonObjectOrNull
        val settings = LocalSettings.current
        val bookName = remember(args, settings.lorebooks) {
            resolveLorebookSearchBook(args, settings)?.bookName
        }
        val query = compactRedactedQuery(args?.strField("query"))
        return when {
            bookName != null -> ToolTargetLabel(primary = bookName, secondary = query)
            query != null -> ToolTargetLabel(primary = query)
            else -> null
        }
    }

    override fun hasGroupItemSummary(context: ToolUIContext): Boolean =
        if (toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) {
            context.content.errorText() != null || context.content != null
        } else {
            hasSummary(context)
        }

    @Composable
    override fun GroupItemSummary(context: ToolUIContext) {
        if (toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) {
            LorebookToolBody(context, MAX_INLINE_PATCH_ITEMS, inline = true, showSearchTarget = false)
        } else {
            Summary(context)
        }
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

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        val args = context.arguments.jsonObjectOrNull
        if (toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) {
            return context.content != null ||
                (!isStreamingIncompleteEditArgs(context) &&
                    (!args?.strField("lorebook_id").isNullOrBlank() || !args?.strField("query").isNullOrBlank()))
        }
        if (!context.tool.isExecuted) return true
        val result = context.content?.jsonObjectOrNull ?: return false
        val entries = (result["updatedEntries"] as? JsonArray).orEmpty()
        return !result.strField("summary").isNullOrBlank() ||
            !result.strField("entryName").isNullOrBlank() ||
            !result.strField("lorebookName").isNullOrBlank() ||
            entries.isNotEmpty() ||
            resolveCompactLorebookUpsertTarget(args, result, settings = null) != null
    }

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
        LorebookToolBody(context, MAX_INLINE_PATCH_ITEMS, inline = true, showSearchTarget = true)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(this, context) {
            if (toolName == SettingsAgentToolNames.LOREBOOK_SEARCH) {
                LorebookSearchReadBody(context)
            } else {
                LorebookToolBody(context, Int.MAX_VALUE, inline = false, onNavigate = onDismissRequest)
            }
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
    inline: Boolean = false,
    showSearchTarget: Boolean = true,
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
            if (context.tool.toolName != SettingsAgentToolNames.LOREBOOK_SEARCH) {
                val navController = LocalNavController.current
                val settings = LocalSettings.current
                val snapshotId = result.strField("snapshotId")?.takeIf { it.isNotBlank() }
                val summaryText = result.strField("summary")?.takeIf { it.isNotBlank() }?.redactedLorebookText()
                val entries = (result["updatedEntries"] as? JsonArray).orEmpty()
                val bookName = safeAgentLabel(result.stringValue("lorebookName"))
                    ?.takeUnless { summaryText?.contains(it) == true }
                val entryName = (
                    safeAgentLabel(result.stringValue("entryName"))
                        ?: safeAgentLabel(entries.singleOrNull()?.jsonObjectOrNull.stringValue("entryName"))
                        ?: if (context.tool.toolName == SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY) {
                            resolveCompactLorebookUpsertTarget(
                                arguments = context.arguments.jsonObjectOrNull,
                                content = result,
                                settings = settings,
                            )
                        } else null
                    )?.takeUnless { summaryText?.contains(it) == true }
                val target = when {
                    entryName != null -> ToolTargetLabel(
                        primary = entryName,
                        secondary = bookName?.takeUnless { it == entryName },
                    )

                    bookName != null -> ToolTargetLabel(
                        primary = bookName,
                        secondary = entries.size.takeIf { summaryText == null && it > 1 }?.let {
                            stringResource(R.string.prompt_page_entries_count_format, it)
                        },
                    )

                    else -> null
                }
                if (target != null) {
                    ToolTargetLine(target = target, maxLines = if (inline) 2 else Int.MAX_VALUE)
                }
                summaryText?.let { LorebookToolLine(it) }
                if (entries.size > 1) {
                    entries.take(maxItems).forEach { entry ->
                        val name = entry.strField("entryName")?.takeIf { it.isNotBlank() }?.redactedLorebookText()
                        if (name != null && name != entryName && summaryText?.contains(name) != true) {
                            LorebookToolLine(name)
                        }
                    }
                    LorebookToolOverflow(entries.size, maxItems)
                }
                if (!inline && snapshotId != null) {
                    SnapshotJumpChip(
                        snapshotId = snapshotId,
                        label = stringResource(R.string.ex_agent_snapshot),
                        actionLabel = stringResource(R.string.ex_agent_open_restore),
                        onClick = {
                            onNavigate()
                            navController.navigate(Screen.SettingsAgent(highlightSnapshotId = snapshotId))
                        },
                    )
                }
            } else {
                val args = context.arguments.jsonObjectOrNull
                val settings = LocalSettings.current
                val scopedBookLabel = remember(args, settings.lorebooks) {
                    resolveLorebookSearchBook(args, settings)?.bookName
                }
                val query = args?.strField("query")?.trim()?.takeIf { it.isNotEmpty() }?.redactedLorebookText()
                val includeContent = args?.boolField("include_content") == true
                val books = (result["lorebooks"] as? JsonArray).orEmpty()
                val entriesArray = result["entries"] as? JsonArray
                val entries = entriesArray.orEmpty()
                val hitCount = countLorebookSearchMatches(entriesArray)
                if (inline && showSearchTarget && scopedBookLabel != null) {
                    ToolTargetLine(target = ToolTargetLabel(primary = scopedBookLabel))
                }
                // 条目名称或关键词命中时，正文命中数可能是零。
                val showMatchCount = hitCount > 0 || (includeContent && query != null && entries.isEmpty())
                if ((!inline || showSearchTarget) && query != null) {
                    ToolQueryLine(query = query)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (showMatchCount) {
                        Text(
                            text = stringResource(R.string.ex_agent_match_count, hitCount),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.ex_agent_lorebook_search_result, books.size, entries.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                entries.take(maxItems).forEach { entry ->
                    val unnamed = stringResource(R.string.prompt_page_unnamed_entry)
                    val name = entry.strField("name")?.takeIf { it.isNotBlank() } ?: unnamed
                    val entryBookName = entry.strField("lorebookName")?.takeUnless {
                        inline && scopedBookLabel != null && cleanCompactTargetName(it) == scopedBookLabel
                    }
                    LorebookToolLine(listOfNotNull(entryBookName, name).joinToString(" / "))
                }
                if (entries.isEmpty()) books.take(maxItems).forEach { book ->
                    val bookName = book.strField("lorebookName")
                    val redundantSingleBook = inline &&
                        books.size == 1 &&
                        scopedBookLabel != null &&
                        cleanCompactTargetName(bookName) == scopedBookLabel
                    if (bookName != null && !redundantSingleBook) {
                        LorebookToolLine(bookName)
                    }
                }
                LorebookToolOverflow(if (entries.isEmpty()) books.size else entries.size, maxItems)
            }
        } else {
            LorebookToolArguments(context, maxItems)
        }
    }
}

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
        bookLabel?.let {
            ToolTargetLine(target = ToolTargetLabel(primary = it))
        }
        query?.let {
            ToolQueryLine(query = it)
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

private val patchAssistantBindings = setOf("enabledExtensionIds", "lorebookIds", "modeInjectionIds", "quickMessageIds")

private fun patchBindingField(segments: List<PathSegment>): String? {
    if (segments.size != 4 || segments[0] != PathSegment.Key("assistants")) return null
    fun isIndex(key: String) = key.toIntOrNull()?.let { it >= 0 && key == it.toString() } == true
    val assistant = segments[1]
    if (assistant is PathSegment.Key && !isIndex(assistant.name)) return null
    val item = (segments[3] as? PathSegment.Key)?.name ?: return null
    if (item != "-" && !isIndex(item)) return null
    return (segments[2] as? PathSegment.Key)?.name?.takeIf { it in patchAssistantBindings }
}

private fun resolveStructuredPatchTarget(
    path: String,
    settings: Settings,
    string: (Int) -> String,
): ToolTargetLabel {
    val segments = runCatching { parseSettingsPath(path) }.getOrNull()
    val binding = segments?.let(::patchBindingField)
    val targetPath = if (binding != null) path.substringBeforeLast('/') else path
    val target = resolveSettingsReadTarget(targetPath, null, null, settings)
    if (target?.name != null) {
        val field = target.label?.let(string)
        val index = if (binding != null) path.substringAfterLast('/').toIntOrNull() else null
        val label = if (index != null) "$field #${index.toLong() + 1}" else field
        return ToolTargetLabel(primary = target.name, secondary = label)
    }
    val schema = settingsSchemaTitle(path, includeIds = true, string = string)
        ?: string(if (path.isEmpty()) R.string.ex_agent_path_global else R.string.ex_agent_change_settings)
    return ToolTargetLabel(primary = schema)
}

private data class PlannedPatchOp(
    val op: String,
    val path: String,
    val target: ToolTargetLabel,
    val redactedValuePreview: String?,
    val changesDestination: Boolean,
)

private data class CompletedPatchRow(
    val op: String,
    val target: ToolTargetLabel,
    val unchanged: Boolean,
    val preview: CompactPatchPreview?,
)

@Composable
internal fun rememberPatchDiffs(context: ToolUIContext): List<SettingDiffItem> =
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

@Composable
private fun SettingsPatchCompletedSummary(context: ToolUIContext) {
    val diffs = rememberPatchDiffs(context)
    if (diffs.isEmpty()) return
    val settings = LocalSettings.current
    val resources = LocalResources.current
    val emptyLabel = stringResource(R.string.tool_ui_list_files_empty)

    val rows = remember(context.tool, diffs, settings, resources.configuration.locales, emptyLabel) {
        diffs.mapIndexed { index, diff ->
            val target = resolveStructuredPatchTarget(diff.path, settings) { resources.getString(it) }
            val textChange = context.tool.patchTextChange(index, diff)
            val ambiguousRepeated = textChange == null && hasAmbiguousRepeatedEndpointSummary(diffs, index)
            val isUnchanged = !ambiguousRepeated && isEffectivelyUnchangedPatch(diff, textChange)
            val preview = if (diff.op != "replace" || isUnchanged || ambiguousRepeated) {
                null
            } else if (textChange != null) {
                val before = textChange.before
                val after = textChange.after
                if (before == null || after == null) {
                    null
                } else {
                    compactPatchTextPreview(
                        path = diff.path,
                        before = before,
                        after = after,
                        emptyLabel = emptyLabel,
                    )
                }
            } else {
                compactPatchComparison(diff.path, diff.beforeSummary, diff.afterSummary) { value ->
                    formatPatchValue(resources, settings, diff.path, value)
                }?.let { CompactPatchPreview.Replaced(it.before, it.after) }
            }
            CompletedPatchRow(
                op = diff.op,
                target = target,
                unchanged = isUnchanged,
                preview = preview,
            )
        }
    }

    if (rows.size == 1) {
        SettingsPatchCompletedRowContent(row = rows.single())
        return
    }

    var showAll by remember(context.tool.toolCallId) { mutableStateOf(false) }
    val visible = if (showAll) rows else rows.take(MAX_INLINE_PATCH_ITEMS)
    val overflow = (rows.size - MAX_INLINE_PATCH_ITEMS).coerceAtLeast(0)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            visible.fastForEachIndexed { index, row ->
                ToolSegmentedItemSurface(index = index, count = visible.size) {
                    SettingsPatchCompletedRowContent(row = row)
                }
            }
        }
        if (overflow > 0) {
            ToolExpandToggleRow(
                expanded = showAll,
                moreText = stringResource(R.string.ex_agent_more_changes, overflow),
                onToggle = { showAll = !showAll },
            )
        }
    }
}

@Composable
private fun SettingsPatchCompletedRowContent(row: CompletedPatchRow) {
    val styles = rememberPatchDiffTextStyles()
    val addLabel = stringResource(R.string.add)
    val deleteLabel = stringResource(R.string.ex_agent_edit_op_delete)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!row.op.equals("replace", ignoreCase = true)) {
                PatchOpBadge(op = row.op)
            }
            ToolTargetLine(
                target = row.target,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            if (row.unchanged) {
                PatchOpBadge(op = "unchanged", shape = CircleShape)
            }
        }
        row.preview?.let { preview ->
            val valueText = remember(row.op, preview, styles, addLabel, deleteLabel) {
                buildAnnotatedString {
                    when (preview) {
                        is CompactPatchPreview.Replaced -> appendPatchComparison(preview.before, preview.after, styles)
                        is CompactPatchPreview.Added -> {
                            if (!row.op.equals("add", ignoreCase = true)) {
                                append(addLabel)
                                append(PATCH_VALUE_SEPARATOR)
                            }
                            withStyle(styles.newValue) { append(preview.value) }
                        }

                        is CompactPatchPreview.Removed -> {
                            if (!row.op.equals("remove", ignoreCase = true)) {
                                append(deleteLabel)
                                append(PATCH_VALUE_SEPARATOR)
                            }
                            withStyle(styles.oldValue) { append(preview.value) }
                        }
                    }
                }
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SettingsPatchPendingRowContent(item: PlannedPatchOp) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!item.op.equals("replace", ignoreCase = true)) {
                PatchOpBadge(op = item.op)
            }
            ToolTargetLine(
                target = item.target,
                maxLines = if (item.changesDestination) Int.MAX_VALUE else 2,
                modifier = Modifier.weight(1f),
            )
        }
        val preview = item.redactedValuePreview?.trim()?.takeIf { it.isNotEmpty() }
        if (preview != null) {
            Text(
                text = preview.replace('\n', ' ').replace('\r', ' '),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = if (item.changesDestination) FontFamily.Monospace else null,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.primary,
                maxLines = if (item.changesDestination) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SettingsPatchRequest(
    context: ToolUIContext,
    maxItems: Int,
    inline: Boolean = false,
) {
    val error = context.content.errorText()
    if (error != null) {
        ToolErrorBanner(error)
        return
    }
    val settings = LocalSettings.current
    val resources = LocalResources.current
    val planned = remember(context.arguments, settings, resources.configuration.locales) {
        (context.arguments.jsonObjectOrNull?.get("operations") as? JsonArray).orEmpty().mapNotNull { item ->
            val obj = item.jsonObjectOrNull ?: return@mapNotNull null
            val op = obj.strField("op") ?: return@mapNotNull null
            val path = obj.strField("path") ?: return@mapNotNull null
            val value = obj["value"]?.takeUnless { op.equals("remove", ignoreCase = true) }
            val preview = value?.let { formatRedactedValuePreview(resources, settings, path, it) }
            val target = resolveStructuredPatchTarget(path, settings) { resources.getString(it) }
            PlannedPatchOp(op, path, target, preview, changesCredentialDestination(path, value))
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

    var showAll by remember(context.tool.toolCallId, inline) { mutableStateOf(!inline) }
    val visible = if (showAll || !inline) planned else planned.take(maxItems)
    val overflow = if (inline) (planned.size - maxItems).coerceAtLeast(0) else 0

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (planned.any { it.changesDestination }) {
            Text(
                text = stringResource(R.string.ex_agent_credential_destination),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (planned.size == 1 && inline) {
            SettingsPatchPendingRowContent(item = visible.single())
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                visible.fastForEachIndexed { index, item ->
                    ToolSegmentedItemSurface(index = index, count = visible.size) {
                        SettingsPatchPendingRowContent(item = item)
                    }
                }
            }
        }

        if (overflow > 0) {
            ToolExpandToggleRow(
                expanded = showAll,
                moreText = stringResource(R.string.ex_agent_more_pending_changes, overflow),
                onToggle = { showAll = !showAll },
            )
        }
    }
}

private object SettingsRollbackToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_ROLLBACK

    override val genericTitleRes: Int = R.string.ex_agent_restore_snapshot

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.DatabaseRestore

    @Composable
    override fun title(context: ToolUIContext): String {
        val restored = context.content?.jsonObjectOrNull?.let { obj ->
            !obj.strField("snapshotId").isNullOrBlank() || !obj.strField("restoredSnapshotId").isNullOrBlank()
        } == true
        return stringResource(
            if (restored) R.string.ex_agent_snapshot_restored else R.string.ex_agent_restore_snapshot,
        )
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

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

private object ExtensionBindToolUI : ToolUIRenderer {
    override val toolName = SettingsAgentToolNames.EXTENSION_BIND
    override val genericTitleRes = R.string.ex_agent_path_enabled_extension_ids
    override fun icon(context: ToolUIContext) = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext) = when (context.arguments.jsonObjectOrNull?.boolField("bound")) {
        true -> "为当前对话启用脚本"
        false -> "为当前对话停用脚本"
        null -> "设置当前对话脚本"
    }

    override fun hasSummary(context: ToolUIContext) = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        friendlyExtensionErrorText(context.content)?.let {
            ToolErrorBanner(it)
            return
        }
        compactExtensionTarget(context)?.let { ToolTargetLine(target = ToolTargetLabel(primary = it)) }
        val args = context.arguments.jsonObjectOrNull
        if (args?.boolField("bound") == true) {
            val permissions = args["permissions"]?.jsonObjectOrNull
            ExtensionImageAndBackgroundGrants(
                permissions?.previewExtensionDomains("allowedImageDomains")?.takeIf { it.isNotEmpty() },
                permissions?.boolField("allowBackgroundHttp")?.takeIf { it },
            )
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(this, context) { Summary(context) }
    }
}

private object ExtensionUpsertToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_UPSERT

    override val genericTitleRes: Int = R.string.ex_agent_write_extension

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveExtensionContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        ExtensionUpsertBody(context = context, inline = true)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ExtensionUpsertBody(context: ToolUIContext, inline: Boolean) {
        val isDenied = context.tool.approvalState is ToolApprovalState.Denied
        val error = if (isDenied) null else friendlyExtensionErrorText(context.content)
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        val request = remember(context.arguments) {
            runCatching { parseExtensionUpsert(requireNotNull(context.arguments.jsonObjectOrNull)) }
        }
        val parsed = request.getOrNull()
        if (!context.tool.isExecuted && parsed == null) {
            if (!isDenied) {
                val message = if (request.exceptionOrNull()?.message == "Top-level extension fields conflict with manifest") {
                    "顶层扩展字段与 manifest 冲突，请修正后重新提交。"
                } else {
                    "扩展写入参数无效，请检查后重新提交。"
                }
                ToolErrorBanner(message)
            }
            return
        }
        val info = remember(parsed, context.content) { extractExtensionMeta(parsed, context.content?.jsonObjectOrNull) }
        val titleTarget = remember(context.arguments, context.content) { compactExtensionTarget(context) }
        val appContext = LocalContext.current.applicationContext
        val repo = remember(appContext) { ExtensionRepository.forContext(appContext) }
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
            value = existing != null && withContext(Dispatchers.IO) {
                try {
                    repo.storage.listEntries(existing.manifest.id).isNotEmpty()
                } catch (_: java.io.IOException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
        }
        val manifestArgs = parsed?.manifest ?: JsonObject(emptyMap())
        val source = parsed?.source
        val replacingSource = existing != null && source != null && source != existing.scriptSource
        val effective = remember(parsed, existing, replacingSource) {
            parsed?.let {
                runCatching { effectiveExtensionManifest(it.id, it.manifest, existing, replacingSource) }.getOrNull()
            }
        }
        if (!context.tool.isExecuted && loaded && effective == null) {
            ToolErrorBanner("扩展清单无效，请检查后重新提交。")
            return
        }
        val result = context.content?.jsonObjectOrNull
        val isLibrary = if (context.tool.isExecuted) result?.strField("kind") == "library" else effective?.kind == ExtensionKind.LIBRARY
        val isEsm = if (context.tool.isExecuted) result?.strField("moduleMode") == "esm" else effective?.moduleMode == ExtensionModuleMode.ESM
        val enabled = !isLibrary && (info.enabled ?: existing?.enabled ?: true)
        val domains = effective?.permissions?.allowedDomains ?: info.allowedDomains
        val imageDomains = effective?.permissions?.allowedImageDomains ?: info.allowedImageDomains
        val backgroundHttp = effective?.permissions?.allowBackgroundHttp ?: info.allowBackgroundHttp
        val effectiveKv = effective?.permissions?.kv == true
        val effectivePrompt = effective?.capabilities?.contains(ExtensionCapability.PROMPT) == true
        val permissionSeparator = stringResource(R.string.ex_agent_permission_separator)
        val existingRisks = existing?.manifest?.let { manifest ->
            buildList {
                if (manifest.permissions.kv || hasStoredValues) add(stringResource(R.string.ex_agent_kv_storage))
                if (ExtensionCapability.PROMPT in manifest.capabilities) add(stringResource(R.string.ex_agent_prompt))
                if (manifest.permissions.allowedDomains.isNotEmpty()) add(stringResource(R.string.ex_agent_network_access))
                if (manifest.permissions.allowedImageDomains.isNotEmpty()) add("卡片图片域名")
                if (manifest.permissions.allowBackgroundHttp) add("回复后 HTTP")
            }
        }.orEmpty()
        val structureBlocked = !context.tool.isExecuted && loaded && effective != null &&
            extensionStructureError(existing, effective, replacingSource) != null
        val revisionInvalid = !context.tool.isExecuted && loaded && runCatching {
            if (existing != null) existing.checkAgentMutationRevision(
                parsed?.revision,
                required = source == null || effective?.addsGrantsComparedTo(existing.manifest) == true,
            ) else require(parsed?.revision == null && source != null)
        }.isFailure
        val missingDeclaration = !context.tool.isExecuted &&
            missingExtensionPermissionDeclaration(existing, manifestArgs, source, parsed?.enabled)
        val showReplaceRiskNotice = !context.tool.isExecuted && !missingDeclaration &&
            existingRisks.isNotEmpty() && replacingSource
        val showKvPill = effectiveKv && !(showReplaceRiskNotice && existing.manifest.permissions.kv)
        val grantedPermissions = buildList {
            if (effectivePrompt) add(stringResource(R.string.ex_agent_prompt_injection))
        }
        val idChip = info.id?.takeUnless { it == titleTarget }
        val showActionPill = !context.tool.isExecuted && loaded
        val showEnabledPill = !isLibrary && (loaded || info.enabled != null)
        val versionBadge = info.version?.takeIf { titleTarget == null }
        val hasStatusRow = idChip != null || versionBadge != null || isLibrary || isEsm ||
            showActionPill || showEnabledPill || showKvPill
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            titleTarget?.let { target ->
                ToolTargetLine(
                    target = ToolTargetLabel(
                        primary = target,
                        secondary = info.version?.let { "v$it" },
                    ),
                )
            }
            if (hasStatusRow) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    idChip?.let { MonospaceChip(text = it) }
                    if (isLibrary) {
                        StatusPill(
                            text = "公共库",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (isEsm) {
                        StatusPill(
                            text = "ESM",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    versionBadge?.let {
                        StatusPill(
                            text = "v$it",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (showActionPill) {
                        StatusPill(
                            text = if (existing == null) stringResource(R.string.ex_agent_create_extension) else stringResource(R.string.ex_agent_update_extension),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (showEnabledPill) {
                        StatusPill(
                            text = when {
                                info.enabled != null -> if (enabled) stringResource(R.string.ex_agent_enable) else stringResource(R.string.ex_agent_disable)
                                existing == null -> stringResource(R.string.ex_agent_enabled_by_default)
                                enabled -> stringResource(R.string.ex_agent_keep_enabled)
                                else -> stringResource(R.string.ex_agent_keep_disabled)
                            },
                            containerColor = if (enabled) {
                                MaterialTheme.semanticColors.success.container
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (enabled) {
                                MaterialTheme.semanticColors.success.foreground
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (showKvPill) {
                        StatusPill(
                            text = if (existing?.manifest?.permissions?.kv == true) stringResource(R.string.ex_agent_kv_permission) else stringResource(R.string.ex_agent_grant_kv_permission),
                            containerColor = MaterialTheme.semanticColors.warning.container,
                            contentColor = MaterialTheme.semanticColors.warning.foreground,
                        )
                    }
                }
            }
            if (structureBlocked) {
                ToolErrorBanner("不能更改已安装扩展的类型。依赖或多文件项目结构请用 extension_files 修改。")
            } else if (revisionInvalid) {
                ToolErrorBanner("扩展版本已变更或缺少所需 revision，请先重新读取扩展。")
            }
            if (missingDeclaration) {
                Text(stringResource(R.string.ex_agent_undeclared_permissions), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.semanticColors.error.foreground)
            } else if (showReplaceRiskNotice) {
                Text(
                    text = stringResource(R.string.ex_agent_replace_extension_permissions, existingRisks.joinToString(permissionSeparator)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.semanticColors.warning.foreground,
                )
            } else if (!context.tool.isExecuted && grantedPermissions.isNotEmpty()) {
                Text(stringResource(R.string.ex_agent_effective_permissions, grantedPermissions.joinToString(permissionSeparator)), style = MaterialTheme.typography.labelSmall)
            }
            if (effective != null && (effective.capabilities.isNotEmpty() || "capabilities" in manifestArgs)) {
                val labels = detailCapabilityChoices.filter { it.first in effective.capabilities }
                    .map { stringResource(it.second) }
                Text(stringResource(R.string.ex_agent_capabilities, labels.joinToString("、").ifEmpty { "无" }), style = MaterialTheme.typography.labelSmall)
            }
            if (!effectiveKv && manifestArgs["permissions"]?.jsonObjectOrNull?.boolField("kv") == false) {
                Text("KV 存储关闭", style = MaterialTheme.typography.labelSmall)
            }
            if (domains.isEmpty() && existing?.manifest?.permissions?.allowedDomains?.isNotEmpty() == true) {
                Text("移除全部网络域名", style = MaterialTheme.typography.labelSmall)
            }
            ExtensionImageAndBackgroundGrants(
                imageDomains?.takeIf { it.isNotEmpty() || existing?.manifest?.permissions?.allowedImageDomains?.isNotEmpty() == true },
                backgroundHttp?.takeIf { it || existing?.manifest?.permissions?.allowBackgroundHttp == true },
            )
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
            structuredContent = { ExtensionUpsertBody(context = context, inline = false) },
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

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? {
        val result = context.content?.jsonObjectOrNull
        val selector = context.arguments.strField("assistant_id")?.takeIf { it.isNotBlank() }
        val resolvedAssistant = selector?.let {
            runCatching { settings?.assistants?.resolveAgentAssistant(it) }.getOrNull()
        }
        val name = cleanCompactTargetName(result?.strField("assistantName"))
            ?: cleanCompactTargetName(resolvedAssistant?.name)
            ?: cleanCompactTargetName(selector)
            ?: return null
        val key = result?.strField("assistantId")?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
            ?: resolvedAssistant?.id?.let { "id:$it" }
            ?: "name:$name"
        return ToolContextScope.SettingsEntity(
            collection = "assistants",
            entityKey = key,
            displayName = name,
        )
    }

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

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
            inline = true,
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
                    inline = false,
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
    inline: Boolean,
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
            ?: cleanCompactTargetName(context.arguments.jsonObjectOrNull.stringValue("assistant_id"))
        val snapshotId = result?.strField("snapshotId")?.takeIf { it.isNotBlank() }
        val statusText = assistantDeleteOutcome(result)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            assistantName?.let {
                ToolTargetLine(target = ToolTargetLabel(primary = it))
            }
            if (statusText != null) {
                StatusPill(
                    text = statusText,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (!inline && snapshotId != null) {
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
    val targetName = target?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() }
        ?: selector?.redactedLorebookText()
    val isCurrentAssistant = target != null && context.assistant?.id == target.id
    val isLastAssistant = target != null && settings.assistants.size <= 1
    val impact by produceState<Pair<Int, Int>?>(null, target?.id) {
        value = if (target == null) null else withContext(Dispatchers.IO) {
            val conversations = runCatching {
                conversationRepository.countConversationsOfAssistant(target.id)
            }.getOrDefault(0)
            val memories = runCatching {
                memoryRepository.getFiles(target.id.toString()).size
            }.getOrDefault(0)
            conversations to memories
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        targetName?.let {
            ToolTargetLine(target = ToolTargetLabel(primary = it))
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val chipLabel = target?.id?.toString()?.take(8)
                ?: selector?.redactedLorebookText()?.takeUnless { it == targetName }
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

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        if (context.tool.isExecuted) {
            resolveExtensionContextScope(context)
        } else {
            val rawId = context.arguments.strField("id")?.trim()?.takeIf { it.isNotEmpty() }
            val displayName = cleanCompactTargetName(rawId)
            if (displayName != null) {
                ToolContextScope.Extension(id = rawId, displayName = displayName, hasExplicitName = false)
            } else {
                null
            }
        }

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        listOfNotNull(stringResource(genericTitleRes), compactExtensionTarget(context)).joinToString(" · ")

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.content.errorText() != null ||
            !context.tool.isExecuted ||
            context.content?.jsonObjectOrNull?.boolField("success") == true ||
            (contextScope(context, settings = null) as? ToolContextScope.Extension)?.displayName != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        ExtensionDeleteBody(context = context, inline = true)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ExtensionDeleteBody(context: ToolUIContext, inline: Boolean) {
        val isDenied = context.tool.approvalState is ToolApprovalState.Denied
        val error = if (isDenied) null else friendlyExtensionErrorText(context.content)
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        if (isStreamingIncompleteEditArgs(context)) return
        if (context.tool.isPending) {
            val appContext = LocalContext.current.applicationContext
            val repo = remember(appContext) { ExtensionRepository.forContext(appContext) }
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
            if (loaded) {
                val args = context.arguments.jsonObjectOrNull
                val existing = installed.firstOrNull { it.manifest.id == args?.strField("id") }
                if (existing == null) {
                    ToolErrorBanner("扩展已不存在，请重新读取扩展列表。")
                    return
                }
                if (runCatching { existing.checkAgentMutationRevision(args?.text("revision")) }.isFailure) {
                    ToolErrorBanner("扩展版本已变更或缺少所需 revision，请先重新读取扩展。")
                    return
                }
            }
        }
        val scope = remember(context.arguments, context.content, context.tool.isExecuted) {
            contextScope(context, settings = null) as? ToolContextScope.Extension
        }
        val displayName = scope?.displayName
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        val showStatus = !context.tool.isExecuted || context.content?.jsonObjectOrNull?.boolField("success") == true
        val idChip = id?.takeIf {
            (!context.tool.isExecuted || !inline) &&
                (displayName == null || (context.tool.isPending && cleanCompactTargetName(it) != displayName))
        }
        if (displayName == null && idChip == null && !showStatus) return
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            displayName?.let {
                ToolTargetLine(target = ToolTargetLabel(primary = it))
            }
            if (idChip != null || showStatus) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    idChip?.let { MonospaceChip(text = redactFreeTextSecrets(it)) }
                    if (showStatus) StatusPill(
                        text = if (context.tool.isExecuted) stringResource(R.string.ex_agent_extension_deleted) else stringResource(R.string.ex_agent_extension_delete_storage),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        SettingsAgentToolPreview(
            renderer = this,
            context = context,
            structuredContent = { ExtensionDeleteBody(context = context, inline = false) },
        )
    }
}

private object SkillWriteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_WRITE

    override val genericTitleRes: Int = R.string.ex_agent_write_skill

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean =
        arguments.strField("name").isNullOrBlank()

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveAgentSkillContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.content.errorText() != null ||
            !context.tool.isExecuted ||
            compactSkillTarget(context) != null ||
            context.content?.jsonObjectOrNull?.boolField("overridesBuiltin") == true

    @Composable
    override fun Summary(context: ToolUIContext) {
        SkillWriteBody(context = context, inline = true)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SkillWriteBody(context: ToolUIContext, inline: Boolean) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val target = remember(context.arguments, context.content) { compactSkillTarget(context) }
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
        val pathChip = name?.takeIf { !inline || context.tool.isPending }?.let { "$it / $relativePath" }
        val pendingLength = contentLength?.takeIf { !context.tool.isExecuted }
        if (target == null && pathChip == null && pendingLength == null && !overridesBuiltin && !existing.second) return

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (pathChip == null && target != null) {
                ToolTargetLine(target = ToolTargetLabel(primary = target))
            }
            if (pathChip != null || pendingLength != null || overridesBuiltin || existing.second) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    pathChip?.let {
                        MonospaceChip(text = redactFreeTextSecrets(it))
                    }
                    pendingLength?.let { length ->
                        Text(
                            text = stringResource(R.string.ex_agent_character_count, length),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (overridesBuiltin) {
                        StatusPill(
                            text = stringResource(R.string.ex_agent_override_builtin_skill),
                            containerColor = MaterialTheme.semanticColors.warning.container,
                            contentColor = MaterialTheme.semanticColors.warning.foreground,
                        )
                    }
                    if (existing.second) {
                        StatusPill(
                            text = stringResource(R.string.ex_agent_overwrite_user_skill),
                            containerColor = MaterialTheme.semanticColors.warning.container,
                            contentColor = MaterialTheme.semanticColors.warning.foreground,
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
            structuredContent = { SkillWriteBody(context = context, inline = false) },
        )
    }
}

private object SkillDeleteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_DELETE

    override val genericTitleRes: Int = R.string.ex_agent_delete_skill

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean =
        arguments.strField("name").isNullOrBlank()

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveAgentSkillContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val path = context.content.strField("relativePath") ?: context.arguments.strField("relativePath")
        val action = if (path.isNullOrBlank()) genericTitleRes else R.string.skill_detail_page_delete_file
        return stringResource(action)
    }

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.errorText() != null) return true
        val relativePath = context.arguments.strField("relativePath")?.takeIf { it.isNotBlank() }
        return context.tool.isPending ||
            compactSkillTarget(context) != null ||
            (relativePath == null && (!context.tool.isExecuted || context.content?.jsonObjectOrNull?.boolField("success") == true))
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        SkillDeleteBody(context = context, inline = true)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SkillDeleteBody(context: ToolUIContext, inline: Boolean) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val target = remember(context.arguments, context.content) { compactSkillTarget(context) }
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        val relativePath = context.arguments.strField("relativePath")?.takeIf { it.isNotBlank() }
        val targetChip = name?.takeIf { !inline || context.tool.isPending }
            ?.let { if (relativePath != null) "$it / $relativePath" else it }
        val showEntireSkillPill = relativePath == null &&
            (!context.tool.isExecuted || context.content?.jsonObjectOrNull?.boolField("success") == true)
        if (target == null && targetChip == null && !showEntireSkillPill) return

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (targetChip == null && target != null) {
                ToolTargetLine(target = ToolTargetLabel(primary = target))
            }
            if (targetChip != null || showEntireSkillPill) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    targetChip?.let {
                        MonospaceChip(text = redactFreeTextSecrets(it))
                    }
                    if (showEntireSkillPill) {
                        StatusPill(
                            text = if (context.tool.isExecuted) stringResource(R.string.ex_agent_skill_deleted) else stringResource(R.string.ex_agent_delete_entire_skill),
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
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
            structuredContent = { SkillDeleteBody(context = context, inline = false) },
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
        ToolDetailHeader(renderer, context, title = renderer.title(context))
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
internal fun PatchOpBadge(
    op: String,
    shape: Shape = RoundedCornerShape(6.dp),
) {
    val colors = MaterialTheme.semanticColors
    val (bg, fg) = when (op.lowercase()) {
        "add" -> colors.success.container to colors.success.foreground
        "remove" -> colors.error.container to colors.error.foreground
        "replace" -> colors.warning.container to colors.warning.foreground
        "merge" -> colors.info.container to colors.info.foreground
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
    val version: String?,
    val enabled: Boolean?,
    val allowedDomains: List<String>,
    val allowedImageDomains: List<String>?,
    val allowBackgroundHttp: Boolean?,
)

private fun extractExtensionMeta(request: ExtensionUpsertArguments?, content: JsonObject?): ExtensionPreviewMeta {
    val manifest = request?.manifest
    val id = content?.strField("id") ?: request?.id
    val version = content?.strField("version") ?: manifest?.strField("version")
    val enabled = content?.boolField("enabled") ?: request?.enabled
    val permissionsObj = manifest?.get("permissions")?.jsonObjectOrNull
    val allowedDomains = (permissionsObj?.get("allowedDomains") as? JsonArray)
        .orEmpty()
        .mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.takeIf(String::isNotBlank) }

    return ExtensionPreviewMeta(
        id = id?.takeIf(String::isNotBlank),
        version = version?.takeIf(String::isNotBlank),
        enabled = enabled,
        allowedDomains = allowedDomains,
        allowedImageDomains = permissionsObj?.previewExtensionDomains("allowedImageDomains"),
        allowBackgroundHttp = permissionsObj?.boolField("allowBackgroundHttp"),
    )
}

private fun patchKeys(path: String): List<String> = runCatching {
    parseSettingsPath(path).filterIsInstance<PathSegment.Key>().map { it.name }
}.getOrDefault(emptyList())

internal fun changesCredentialDestination(path: String, value: JsonElement?): Boolean {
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

internal fun redactPatchValue(path: String, value: JsonElement): JsonElement {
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

internal fun formatRedactedValuePreview(resources: Resources, settings: Settings, path: String, value: JsonElement): String {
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

internal fun redactPreviewJson(value: JsonElement): JsonElement {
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
        toolName == SettingsAgentToolNames.AUTOMATION_UPSERT ||
        toolName == SettingsAgentToolNames.SKILL_EDIT ||
        toolName == SettingsAgentToolNames.EXTENSION_EDIT ||
        toolName == SettingsAgentToolNames.EXTENSION_FILES ||
        toolName == SettingsAgentToolNames.EXTENSION_UPSERT ||
        toolName == SettingsAgentToolNames.EXTENSION_BIND ||
        toolName == SettingsAgentToolNames.EXTENSION_DELETE ||
        toolName == SettingsAgentToolNames.SETTINGS_GET ||
        toolName == SettingsAgentToolNames.EXTENSION_GET ||
        toolName == SettingsAgentToolNames.SKILL_GET ||
        toolName == SettingsAgentToolNames.LOREBOOK_SEARCH ||
        toolName == "workspace_read_file" ||
        toolName == "workspace_write_file" ||
        toolName == "workspace_edit_file" ||
        toolName == "workspace_shell"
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

private fun JsonObject.longField(key: String): Long? =
    get(key)?.jsonPrimitiveOrNull?.longOrNull

private fun JsonObject.boolField(key: String): Boolean? =
    get(key)?.jsonPrimitiveOrNull?.booleanOrNull

private fun JsonElement?.errorText(): String? =
    strField("error")?.takeIf { it.isNotBlank() }
