package me.rerere.rikkahub.enhancement.settingsagent

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.DatabaseRestore
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val MAX_VISIBLE_PATHS = 3
private const val SNAPSHOT_LIST_HEADER_COUNT = 3

private val SnapshotTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

private val LegacyPatchSummaryRegex = Regex("""^Before applying (\d+) settings operations?$""")
private val LegacyRollbackSummaryRegex = Regex("""^Before restoring snapshot ([0-9a-fA-F-]+)$""")
private val RollbackSummaryRegex = Regex("""^还原快照 #([0-9a-fA-F-]{8}) 前自动备份$""")

private data class SnapshotPathLabel(val resourceId: Int, val legacyLabel: String) {
    fun resolve(context: Context?): String = context?.getString(resourceId) ?: legacyLabel
}

private val SnapshotSectionLabels = mapOf(
    "providers" to SnapshotPathLabel(R.string.ex_agent_path_providers, "提供商"),
    "assistants" to SnapshotPathLabel(R.string.ex_agent_path_assistants, "助手"),
    "lorebooks" to SnapshotPathLabel(R.string.ex_agent_path_lorebooks, "世界书"),
    "modeInjections" to SnapshotPathLabel(R.string.ex_agent_path_mode_injections, "模式注入"),
    "mcpServers" to SnapshotPathLabel(R.string.ex_agent_path_mcp_servers, "MCP 服务"),
    "displaySetting" to SnapshotPathLabel(R.string.ex_agent_path_display_setting, "界面设置"),
    "enhancementSetting" to SnapshotPathLabel(R.string.ex_agent_path_enhancement_setting, "增强设置"),
    "quickMessages" to SnapshotPathLabel(R.string.ex_agent_path_quick_messages, "快捷消息"),
    "customThemes" to SnapshotPathLabel(R.string.ex_agent_path_custom_themes, "自定义主题"),
    "s3Config" to SnapshotPathLabel(R.string.ex_agent_path_s3_config, "S3 备份"),
    "webDavConfig" to SnapshotPathLabel(R.string.ex_agent_path_web_dav_config, "WebDAV 备份"),
    "searchServices" to SnapshotPathLabel(R.string.ex_agent_path_search_services, "搜索服务"),
    "ttsProviders" to SnapshotPathLabel(R.string.ex_agent_path_tts_providers, "语音合成"),
    "asrProviders" to SnapshotPathLabel(R.string.ex_agent_path_asr_providers, "语音识别"),
    "mediaGenerationProviders" to SnapshotPathLabel(R.string.ex_agent_path_media_generation_providers, "媒体生成"),
)

private val SnapshotFieldLabels = mapOf(
    "models" to SnapshotPathLabel(R.string.ex_agent_path_models, "模型列表"),
    "apiKey" to SnapshotPathLabel(R.string.ex_agent_path_api_key, "密钥"),
    "baseUrl" to SnapshotPathLabel(R.string.ex_agent_path_base_url, "接口地址"),
    "customHeaders" to SnapshotPathLabel(R.string.ex_agent_path_custom_headers, "请求头"),
    "name" to SnapshotPathLabel(R.string.ex_agent_path_name, "名称"),
    "systemPrompt" to SnapshotPathLabel(R.string.ex_agent_path_system_prompt, "系统提示词"),
    "enabledExtensionIds" to SnapshotPathLabel(R.string.ex_agent_path_enabled_extension_ids, "扩展脚本"),
    "lorebookIds" to SnapshotPathLabel(R.string.ex_agent_path_lorebook_ids, "世界书绑定"),
    "modeInjectionIds" to SnapshotPathLabel(R.string.ex_agent_path_mode_injection_ids, "模式绑定"),
    "entries" to SnapshotPathLabel(R.string.ex_agent_path_entries, "条目"),
    "content" to SnapshotPathLabel(R.string.ex_agent_path_content, "正文内容"),
    "keys" to SnapshotPathLabel(R.string.ex_agent_path_keys, "关键词"),
    "enabled" to SnapshotPathLabel(R.string.ex_agent_path_enabled, "开关"),
    "temperature" to SnapshotPathLabel(R.string.ex_agent_path_temperature, "温度"),
    "topP" to SnapshotPathLabel(R.string.ex_agent_path_top_p, "Top-P"),
    "contextMessageSize" to SnapshotPathLabel(R.string.ex_agent_path_context_message_size, "上下文条数"),
    "regexes" to SnapshotPathLabel(R.string.ex_agent_path_regexes, "正则替换"),
    "textHighlightRules" to SnapshotPathLabel(R.string.ex_agent_path_text_highlight_rules, "标点高亮"),
    "localTools" to SnapshotPathLabel(R.string.ex_agent_path_local_tools, "本地工具"),
    "mcpServers" to SnapshotPathLabel(R.string.ex_agent_path_mcp_servers, "MCP 服务"),
    "chatModelId" to SnapshotPathLabel(R.string.ex_agent_path_chat_model_id, "聊天模型"),
    "titleModelId" to SnapshotPathLabel(R.string.ex_agent_path_title_model_id, "标题模型"),
    "reasoningLevel" to SnapshotPathLabel(R.string.ex_agent_path_reasoning_level, "思考强度"),
)

internal fun formatSnapshotSectionName(path: String): String? {
    val first = path.trimStart('/').substringBefore('/').substringBefore('[').takeIf { it.isNotBlank() } ?: return null
    return SnapshotSectionLabels[first]?.legacyLabel ?: first
}

internal fun formatSnapshotSummary(summary: String): String = formatSnapshotSummary(null, summary)

internal fun formatSnapshotSummary(context: Context?, summary: String): String {
    val trimmed = summary.trim()
    LegacyPatchSummaryRegex.matchEntire(trimmed)?.let { m ->
        return context?.getString(R.string.ex_agent_snapshot_legacy_patch, m.groupValues[1])
            ?: "修改 ${m.groupValues[1]} 项配置"
    }
    LegacyRollbackSummaryRegex.matchEntire(trimmed)?.let { m ->
        val shortId = m.groupValues[1].take(8)
        return context?.getString(R.string.ex_agent_snapshot_legacy_rollback, shortId)
            ?: "还原快照 #$shortId 前自动备份"
    }
    if (context != null) {
        RollbackSummaryRegex.matchEntire(trimmed)?.let { match ->
            return context.getString(R.string.ex_agent_snapshot_legacy_rollback, match.groupValues[1])
        }
    }
    return trimmed
}

internal fun formatReadableSnapshotPath(path: String): String = formatReadableSnapshotPath(null, path)

private fun formatReadableSnapshotPath(context: Context?, path: String): String {
    val rawSegments = path.trimStart('/').split('/').filter { it.isNotBlank() }
    if (rawSegments.isEmpty()) return context?.getString(R.string.ex_agent_path_global) ?: "全局配置"
    val parts = mutableListOf<String>()
    var shortId: String? = null
    rawSegments.forEachIndexed { index, raw ->
        val seg = raw.replace("~1", "/").replace("~0", "~")
        val idMatch = Regex("""^(.*)\[id=([^\]]+)]$""").matchEntire(seg)
        if (idMatch != null) {
            val prefix = idMatch.groupValues[1]
            val idVal = idMatch.groupValues[2]
            if (prefix.isNotBlank()) {
                parts += (if (index == 0) SnapshotSectionLabels[prefix] else SnapshotFieldLabels[prefix])?.resolve(context) ?: prefix
            }
            if (shortId == null) shortId = idVal.take(6)
        } else if (seg == "-") {
            parts += context?.getString(R.string.ex_agent_path_new_item) ?: "新增项"
        } else if (seg.all(Char::isDigit)) {
            parts += "#${seg.toInt() + 1}"
        } else {
            parts += (if (index == 0) SnapshotSectionLabels[seg] else SnapshotFieldLabels[seg])?.resolve(context) ?: seg
        }
    }
    val head = parts.firstOrNull().orEmpty()
    val tail = parts.drop(1)
    return buildString {
        append(head)
        if (shortId != null) append(" #").append(shortId)
        if (tail.isNotEmpty()) append(" · ").append(tail.joinToString(" / "))
    }.ifBlank { path }
}

private fun formatSnapshotTime(epochMillis: Long): String =
    runCatching { SnapshotTimeFormatter.format(Instant.ofEpochMilli(epochMillis)) }
        .getOrElse { epochMillis.toString() }

@Composable
fun SettingsAgentPage(highlightSnapshotId: String? = null) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val settingsStore: SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()

    val policy = remember(context) { SettingsAgentPolicyStore.forContext(context) }
    val snapshotStore = remember(context) { SettingsSnapshotStore.forContext(context) }

    val allowSensitiveWrites by policy.allowSensitiveWritesFlow.collectAsStateWithLifecycle()
    val snapshots by snapshotStore.snapshotsFlow.collectAsStateWithLifecycle()
    val currentSettings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var loaded by remember(snapshotStore) { mutableStateOf(false) }
    LaunchedEffect(snapshotStore) {
        try {
            snapshotStore.ensureLoaded()
        } finally {
            loaded = true
        }
    }

    val normalizedHighlightId = highlightSnapshotId?.trim()?.takeIf { it.isNotEmpty() }
    val targetIndex = remember(snapshots, normalizedHighlightId) {
        if (normalizedHighlightId == null) -1 else snapshots.indexOfFirst { it.id == normalizedHighlightId }
    }
    var hasScrolledToHighlight by remember(normalizedHighlightId) { mutableStateOf(false) }
    LaunchedEffect(loaded, normalizedHighlightId, targetIndex) {
        if (loaded && normalizedHighlightId != null && targetIndex >= 0 && !hasScrolledToHighlight) {
            hasScrolledToHighlight = true
            listState.animateScrollToItem(index = SNAPSHOT_LIST_HEADER_COUNT + targetIndex)
        }
    }

    var isBusy by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<SettingsSnapshotMeta?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_agent_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    if (snapshots.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { showClearConfirm = true },
                            enabled = !isBusy,
                            modifier = Modifier.padding(end = 8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Clean,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.ex_agent_clear_history))
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "policy_section") {
                CardGroup(
                    title = { Text(stringResource(R.string.ex_agent_permissions_security)) },
                ) {
                    switchItem(
                        checked = allowSensitiveWrites,
                        onCheckedChange = { enabled ->
                            policy.setAllowSensitiveWrites(enabled)
                        },
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Key01,
                                containerColor = if (allowSensitiveWrites) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                                contentColor = if (allowSensitiveWrites) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_agent_allow_sensitive_changes)) },
                        supportingContent = {
                            Text(stringResource(R.string.ex_agent_allow_sensitive_changes_description))
                        },
                    )
                    item(
                        onClick = { navController.navigate(Screen.Assistant) },
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.LookTop,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_agent_enable_assistant_tools)) },
                        supportingContent = {
                            Text(stringResource(R.string.ex_agent_enable_assistant_tools_description))
                        },
                        trailingContent = {
                            Icon(
                                imageVector = HugeIcons.ArrowRight01,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }

            item(key = "section_spacer") {
                Spacer(Modifier.height(14.dp))
            }

            item(key = "snapshots_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.ex_agent_config_snapshots),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (snapshots.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.ex_agent_snapshot_count, snapshots.size),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (loaded && normalizedHighlightId != null && targetIndex < 0) {
                item(key = "missing_snapshot_info") {
                    MissingSnapshotInfoCard(
                        snapshotId = normalizedHighlightId,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }

            if (snapshots.isEmpty()) {
                item(key = "snapshots_empty") {
                    SnapshotsEmptyCard()
                }
            } else {
                itemsIndexed(
                    items = snapshots,
                    key = { _, meta -> "snapshot:${meta.id}" },
                ) { index, meta ->
                    SnapshotItemCard(
                        meta = meta,
                        index = index,
                        count = snapshots.size,
                        highlighted = meta.id == normalizedHighlightId,
                        busy = isBusy,
                        modifier = Modifier.animateItem(),
                        onRequestRestore = { restoreTarget = meta },
                        onDelete = {
                            if (!isBusy) {
                                scope.launch {
                                    isBusy = true
                                    try {
                                        val deleted = withContext(Dispatchers.IO) {
                                            snapshotStore.delete(meta.id)
                                        }
                                        if (deleted) {
                                            toaster.show(context.getString(R.string.ex_agent_snapshot_deleted), ToastType.Normal)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        toaster.show(context.getString(R.string.ex_agent_delete_failed, e.message ?: context.getString(R.string.ex_agent_unknown_error)), ToastType.Error)
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    restoreTarget?.let { target ->
        var restoredSettings by remember(target.id) { mutableStateOf<Settings?>(null) }
        LaunchedEffect(snapshotStore, target.id) {
            try {
                restoredSettings = withContext(Dispatchers.IO) {
                    requireNotNull(snapshotStore.readSnapshotSettings(target.id)) { context.getString(R.string.ex_agent_snapshot_gone) }.second.normalized()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restoreTarget = null
                toaster.show(context.getString(R.string.ex_agent_read_failed, e.message ?: context.getString(R.string.ex_agent_unknown_error)), ToastType.Error)
            }
        }
        val removed = restoredSettings?.let { removedAssistants(currentSettings, it) }.orEmpty()
        AlertDialog(
            onDismissRequest = { if (!isBusy) restoreTarget = null },
            icon = { Icon(HugeIcons.DatabaseRestore, contentDescription = null) },
            title = { Text(stringResource(R.string.ex_agent_restore_snapshot)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.ex_agent_restore_snapshot_description))
                    if (removed.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.ex_agent_restore_removes_assistants,
                                removed.joinToString("\n") { "• ${it.name.ifBlank { it.id.toString() }}" },
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = formatSnapshotTime(target.createdAt),
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = formatSnapshotSummary(context, target.summary),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && !currentSettings.init && restoredSettings != null && snapshots.any { it.id == target.id },
                    onClick = {
                        restoreTarget = null
                        scope.launch {
                            isBusy = true
                            try {
                                val result = snapshotStore.restore(target.id, settingsStore, removed.map { it.id }.toSet())
                                result.onSuccess {
                                    toaster.show(context.getString(R.string.ex_agent_settings_restored), ToastType.Success)
                                }.onFailure { error ->
                                    toaster.show(context.getString(R.string.ex_agent_restore_failed, error.message ?: context.getString(R.string.ex_agent_unknown_error)), ToastType.Error)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.ex_agent_confirm_restore))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { restoreTarget = null },
                ) {
                    Text(stringResource(R.string.ex_agent_cancel))
                }
            },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showClearConfirm = false },
            icon = { Icon(HugeIcons.Delete01, contentDescription = null) },
            title = { Text(stringResource(R.string.ex_agent_clear_change_history)) },
            text = {
                Text(stringResource(R.string.ex_agent_clear_history_confirmation, snapshots.size))
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            isBusy = true
                            try {
                                withContext(Dispatchers.IO) {
                                    snapshotStore.clear()
                                }
                                toaster.show(context.getString(R.string.ex_agent_history_cleared), ToastType.Success)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                toaster.show(context.getString(R.string.ex_agent_clear_failed, e.message ?: context.getString(R.string.ex_agent_unknown_error)), ToastType.Error)
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.ex_agent_clear))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { showClearConfirm = false },
                ) {
                    Text(stringResource(R.string.ex_agent_cancel))
                }
            },
        )
    }
}

@Composable
private fun MissingSnapshotInfoCard(
    snapshotId: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = HugeIcons.AlertCircle,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.ex_agent_snapshot_missing, snapshotId.take(8)),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SnapshotsEmptyCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .background(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.DatabaseRestore,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_agent_no_change_history),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.ex_agent_no_change_history_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnapshotItemCard(
    meta: SettingsSnapshotMeta,
    index: Int,
    count: Int,
    highlighted: Boolean,
    busy: Boolean,
    onRequestRestore: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val formattedTime = remember(meta.createdAt) { formatSnapshotTime(meta.createdAt) }
    val (sourceLabel, sourceContainer, sourceContent) = when (meta.source) {
        "pre_patch", "lorebook_upsert", "lorebook_toggle", "assistant_delete" -> Triple(
            stringResource(R.string.ex_agent_before_ai_change),
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        "pre_rollback" -> Triple(
            stringResource(R.string.ex_agent_before_restore),
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        else -> Triple(
            meta.source,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }

    val containerColor = if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer
            .copy(alpha = 0.45f)
            .compositeOver(CustomColors.listItemColors.containerColor)
    } else {
        CustomColors.listItemColors.containerColor
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = cardGroupItemShape(index = index, count = count),
        color = containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = sourceContainer,
                    contentColor = sourceContent,
                ) {
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                if (highlighted) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_agent_locate_snapshot),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            val displaySummary = formatSnapshotSummary(context, meta.summary)
            if (displaySummary.isNotBlank()) {
                Text(
                    text = displaySummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }

            if (meta.changedPaths.isNotEmpty()) {
                val readablePaths = meta.changedPaths.map { formatReadableSnapshotPath(context, it) }.distinct()
                val visiblePaths = readablePaths.take(MAX_VISIBLE_PATHS)
                val overflowCount = (readablePaths.size - visiblePaths.size).coerceAtLeast(0)

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    visiblePaths.forEach { label ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (highlighted) {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (overflowCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = "+$overflowCount",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (highlighted) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Text(
                            text = "#${meta.id.take(8)}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                } else {
                    Text(
                        text = "#${meta.id.take(8)}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onDelete,
                        enabled = !busy,
                    ) {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = stringResource(R.string.ex_agent_delete_snapshot),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (highlighted) {
                        Button(
                            onClick = onRequestRestore,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.ArrowTurnBackward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.ex_agent_restore_this_snapshot))
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onRequestRestore,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.ArrowTurnBackward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.ex_agent_restore))
                        }
                    }
                }
            }
        }
    }
}
