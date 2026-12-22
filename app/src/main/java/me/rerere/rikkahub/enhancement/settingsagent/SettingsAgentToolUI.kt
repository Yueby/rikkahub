package me.rerere.rikkahub.enhancement.settingsagent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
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
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.Screen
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
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SlidersHorizontal
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.FormItem

private const val MAX_INLINE_PATCH_ITEMS = 4
private val REDACTED_PRIMITIVE = JsonPrimitive("__REDACTED__")

object SettingsAgentToolUI {
    val all: List<ToolUIRenderer> = listOf(
        SettingsOverviewToolUI,
        SettingsSchemaToolUI,
        SettingsGetToolUI,
        ExtensionGetToolUI,
        SkillGetToolUI,
        SettingsPatchToolUI,
        SettingsRollbackToolUI,
        ExtensionUpsertToolUI,
        ExtensionDeleteToolUI,
        SkillWriteToolUI,
        SkillDeleteToolUI,
    )
}

// ---------- Read Tools ----------

private object SettingsOverviewToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_OVERVIEW

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.GridView

    @Composable
    override fun title(context: ToolUIContext): String = "读取应用设置概览"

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
            sectionsCount?.let { add("配置项 $it") }
            extCount?.let { add("扩展 $it") }
            skillCount?.let { add("技能 $it") }
            snapshotCount?.let { add("快照 $it") }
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

private object SettingsSchemaToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_SCHEMA

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Layers01

    @Composable
    override fun title(context: ToolUIContext): String {
        val path = context.arguments.strField("path")?.takeIf { it.isNotBlank() }
        return if (path != null) "查询设置结构 $path" else "查询设置结构"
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

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Settings03

    @Composable
    override fun title(context: ToolUIContext): String {
        val path = context.arguments.strField("path")?.takeIf { it.isNotBlank() }
        return if (path != null) "读取应用设置 $path" else "读取应用设置"
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        !context.arguments.strField("path").isNullOrBlank() || context.content.errorText() != null

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val path = context.arguments.strField("path")?.takeIf { it.isNotBlank() }
        val total = context.content?.jsonObjectOrNull?.intField("total")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (path != null) {
                MonospaceChip(text = path)
            }
            if (total != null) {
                StatusPill(
                    text = "共 $total 项",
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

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String {
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        return if (id != null) "查看扩展脚本 $id" else "查看扩展脚本"
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        !context.arguments.strField("id").isNullOrBlank() || context.content != null

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        val total = context.content?.jsonObjectOrNull?.intField("total")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (id != null) {
                MonospaceChip(text = id)
            } else if (total != null) {
                StatusPill(
                    text = "共 $total 个扩展",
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

private object SkillGetToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SKILL_GET

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Sparkles

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        return if (name != null) "查看技能 $name" else "查看技能"
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        !context.arguments.strField("name").isNullOrBlank() || context.content != null

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Summary(context: ToolUIContext) {
        val error = context.content.errorText()
        if (error != null) {
            ToolErrorBanner(error)
            return
        }
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        val relPath = context.arguments.strField("relativePath")?.takeIf { it.isNotBlank() }
        val total = context.content?.jsonObjectOrNull?.intField("total")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (name != null) {
                MonospaceChip(text = if (relPath != null) "$name / $relPath" else name)
            } else if (total != null) {
                StatusPill(
                    text = "共 $total 个技能",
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

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.SlidersHorizontal

    @Composable
    override fun title(context: ToolUIContext): String {
        val opCount = (context.arguments.jsonObjectOrNull?.get("operations") as? JsonArray)?.size ?: 0
        return if (opCount > 0) "修改应用设置（$opCount 项）" else "修改应用设置"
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

private data class PlannedPatchOp(
    val op: String,
    val path: String,
    val redactedValuePreview: String?,
    val changesDestination: Boolean,
)

private data class ExecutedPatchDiff(
    val op: String,
    val path: String,
    val beforeSummary: String,
    val afterSummary: String,
)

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

    if (context.tool.isExecuted) {
        val contentObj = context.content?.jsonObjectOrNull
        val diffs = remember(contentObj) {
            (contentObj?.get("diff") as? JsonArray).orEmpty().mapNotNull { item ->
                val obj = item.jsonObjectOrNull ?: return@mapNotNull null
                val path = obj.strField("path") ?: return@mapNotNull null
                val op = obj.strField("op") ?: "replace"
                val before = obj.strField("beforeSummary").orEmpty()
                val after = obj.strField("afterSummary").orEmpty()
                ExecutedPatchDiff(op = op, path = path, beforeSummary = before, afterSummary = after)
            }
        }
        val snapshotId = contentObj?.strField("snapshotId")?.takeIf { it.isNotBlank() }
        val note = contentObj?.strField("note")?.takeIf { it.isNotBlank() }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (diffs.isNotEmpty()) {
                val visible = diffs.take(maxItems)
                val overflow = (diffs.size - visible.size).coerceAtLeast(0)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    visible.fastForEach { diff ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PatchOpBadge(diff.op)
                                Text(
                                    text = diff.path,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(
                                text = "${diff.beforeSummary} → ${diff.afterSummary}",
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
                    if (overflow > 0) {
                        Text(
                            text = "+$overflow 项变更",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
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
                        label = "快照",
                        actionLabel = "前往还原",
                        onClick = { onNavigateToSnapshot(snapshotId) },
                    )
                }
            }

            if (note != null) {
                val localizedNote = if (note.contains("Existing persisted conversations", ignoreCase = true)) {
                    "已保存的历史会话仍保留原有配置，新会话将继承更新后的默认设置。"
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
        val planned = remember(context.arguments) {
            (context.arguments.jsonObjectOrNull?.get("operations") as? JsonArray).orEmpty().mapNotNull { item ->
                val obj = item.jsonObjectOrNull ?: return@mapNotNull null
                val op = obj.strField("op") ?: return@mapNotNull null
                val path = obj.strField("path") ?: return@mapNotNull null
                val value = obj["value"]?.takeIf { op != "remove" }
                val preview = value?.let { formatRedactedValuePreview(path, it) }
                PlannedPatchOp(op, path, preview, changesCredentialDestination(path, value))
            }
        }

        if (planned.isEmpty()) {
            Text(
                text = "正在生成配置变更预览…",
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
                    text = "修改接口地址时将保留原有密钥，请核对目标域名",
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
                            text = item.path,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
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
                    text = "+$overflow 项待执行变更",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private object SettingsRollbackToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.SETTINGS_ROLLBACK

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.DatabaseRestore

    @Composable
    override fun title(context: ToolUIContext): String = "还原配置快照"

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
                label = if (context.tool.isExecuted) "已还原至" else "目标快照",
                actionLabel = "前往还原",
                onClick = { onNavigateToSnapshot(targetId) },
            )
        }
        if (meta != null && meta.summary.isNotBlank()) {
            Text(
                text = meta.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (!context.tool.isExecuted) {
            Text(
                text = "还原前会自动备份当前配置。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private object ExtensionUpsertToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_UPSERT

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Code

    @Composable
    override fun title(context: ToolUIContext): String {
        val label = extractExtensionMeta(context).let { it.name ?: it.id }
        return if (label != null) "写入扩展脚本 $label" else "写入扩展脚本"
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
        val existingRisks = existing?.manifest?.let { manifest ->
            buildList {
                if (manifest.permissions.kv || hasStoredValues) add("KV 存储")
                if (ExtensionCapability.PROMPT in manifest.capabilities) add("提示词")
                if (manifest.permissions.allowedDomains.isNotEmpty()) add("网络访问")
            }
        }.orEmpty()
        val grantedPermissions = buildList {
            if (effectiveKv) add("KV 存储")
            if (effectivePrompt) add("提示词注入")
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
                        text = if (existing == null) "创建扩展" else "更新扩展",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (loaded || info.enabled != null) {
                    StatusPill(
                        text = when {
                            info.enabled != null -> if (enabled) "启用" else "停用"
                            existing == null -> "默认启用"
                            enabled -> "保持当前启用状态"
                            else -> "保持停用"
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
                        text = if (existing?.manifest?.permissions?.kv == true) "KV 存储权限" else "授予 KV 存储权限",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
            if (!context.tool.isExecuted && missingExtensionPermissionDeclaration(existing, manifestArgs, source)) {
                Text("未显式声明权限（执行时将被拦截）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            } else if (!context.tool.isExecuted && existingRisks.isNotEmpty() && replacingSource) {
                Text("将替换具有${existingRisks.joinToString("、")}权限的扩展代码", style = MaterialTheme.typography.labelSmall)
            } else if (!context.tool.isExecuted && grantedPermissions.isNotEmpty()) {
                Text("有效权限：${grantedPermissions.joinToString("、")}", style = MaterialTheme.typography.labelSmall)
            }
            effective?.capabilities?.takeIf { it.isNotEmpty() }?.let { capabilities ->
                Text("能力：${capabilities.joinToString(", ") { it.name.lowercase() }}", style = MaterialTheme.typography.labelSmall)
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
                            text = "网络域名权限：${domains.joinToString(", ")}",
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

private object ExtensionDeleteToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_DELETE

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        return if (id != null) "删除扩展脚本 $id" else "删除扩展脚本"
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
        val id = context.arguments.strField("id")?.takeIf { it.isNotBlank() }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                id?.let { MonospaceChip(text = it) }
                StatusPill(
                    text = if (context.tool.isExecuted) "已删除扩展及 KV 存储" else "将同时清除该扩展的 KV 存储",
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

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        return if (name != null) "写入技能 $name" else "写入技能"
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
                    text = "$contentLength 字符",
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (overridesBuiltin) {
                StatusPill(
                    text = "覆盖内置同名技能",
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            if (existing.second) {
                StatusPill(
                    text = "覆盖已有用户技能",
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

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Delete01

    @Composable
    override fun title(context: ToolUIContext): String {
        val name = context.arguments.strField("name")?.takeIf { it.isNotBlank() }
        return if (name != null) "删除技能 $name" else "删除技能"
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
            if (relativePath == null) {
                StatusPill(
                    text = if (context.tool.isExecuted) "已删除整个技能" else "删除整个用户技能",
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

private data class SettingsSnapshotRef(
    val id: String,
    val isRollback: Boolean,
)

private fun extractMessageSettingsSnapshots(message: UIMessage): List<SettingsSnapshotRef> {
    if (message.role != MessageRole.ASSISTANT) return emptyList()
    val seen = LinkedHashMap<String, SettingsSnapshotRef>()
    message.parts.forEach { part ->
        if (part !is UIMessagePart.Tool || !part.isExecuted) return@forEach
        val isRollback = when (part.toolName) {
            SettingsAgentToolNames.SETTINGS_PATCH -> false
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
        snapshots.size > 1 -> "已备份 ${snapshots.size} 个配置快照"
        primarySnapshot.isRollback -> "已还原配置快照"
        else -> "已备份配置快照"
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
                            text = "快照 #${primarySnapshot.id.take(8)}",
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
                            text = "查看 / 还原",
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
private fun SnapshotJumpChip(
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
    val redactedArguments = remember(context.tool.toolName, context.arguments) {
        redactToolArguments(context.tool.toolName, context.arguments)
    }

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

        if (structuredContent != null) {
            structuredContent()
        }

        FormItem(
            label = { Text("调用参数（敏感字段已脱敏）") },
        ) {
            HighlightCodeBlock(
                code = JsonInstantPretty.encodeToString(redactedArguments),
                language = "json",
                style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
            )
        }

        if (context.tool.output.isNotEmpty()) {
            FormItem(
                label = { Text("执行结果") },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    context.tool.output.fastForEach { part ->
                        if (part is UIMessagePart.Text) {
                            val formatted = remember(part.text) {
                                runCatching {
                                    JsonInstantPretty.encodeToString(
                                        redactJson(JsonInstant.parseToJsonElement(part.text))
                                    )
                                }.getOrElse { part.text }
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

@Composable
private fun PatchOpBadge(op: String) {
    val extend = MaterialTheme.extendColors
    val (label, bg, fg) = when (op.lowercase()) {
        "add" -> Triple("add", extend.green1, extend.green7)
        "remove" -> Triple("remove", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        "replace" -> Triple("replace", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        "merge" -> Triple("merge", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        else -> Triple(op, MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
            ),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun MonospaceChip(text: String) {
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
private fun StatusPill(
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
private fun ToolErrorBanner(message: String) {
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

private fun formatRedactedValuePreview(path: String, value: JsonElement): String {
    val safe = redactPatchValue(path, value)
    return when (safe) {
        is JsonArray -> "Array (${safe.size} 项)"
        is JsonObject -> "Object (${safe.size} 个字段)"
        else -> safe.toString().take(120)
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
