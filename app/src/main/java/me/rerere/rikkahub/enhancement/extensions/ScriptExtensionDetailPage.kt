package me.rerere.rikkahub.enhancement.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.components.RikkaConfirmDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ExtensionDetailTab(
    val label: String,
    val icon: ImageVector,
) {
    BASIC_INFO("基本信息", HugeIcons.GridView),
    CODE("代码", HugeIcons.Code),
    KV("KV 数据", HugeIcons.Database02),
    LOGS("日志", HugeIcons.ComputerTerminal01),
}

private val detailCapabilityChoices = listOf(
    ExtensionCapability.RENDER to "渲染卡片",
    ExtensionCapability.TOOLS to "AI 工具",
    ExtensionCapability.PROMPT to "动态提示词",
    ExtensionCapability.AFTER_RESPONSE to "回复后处理",
    ExtensionCapability.CARD_ACTIONS to "卡片操作",
    ExtensionCapability.COMMANDS to "斜杠命令",
)

internal data class BasicInfoDraft(
    val name: String,
    val description: String,
    val version: String,
    val author: String,
    val capabilities: Set<ExtensionCapability>,
    val allowKv: Boolean,
    val allowedDomainsText: String,
) {
    fun mergeInto(current: ExtensionManifest, baseline: BasicInfoDraft): ExtensionManifest {
        fun <T> merge(draft: T, original: T, latest: T, submitted: T = draft): T {
            if (draft == original) return latest
            check(latest == original || latest == submitted) { "基本信息已被外部更新，请还原后重新编辑" }
            return submitted
        }

        return current.copy(
            name = merge(name, baseline.name, current.name, name.trim()),
            version = merge(version, baseline.version, current.version, version.trim()),
            description = merge(description, baseline.description, current.description, description.trim()),
            author = merge(author, baseline.author, current.author, author.trim()),
            capabilities = merge(capabilities, baseline.capabilities, current.capabilities),
            permissions = current.permissions.copy(
                kv = merge(allowKv, baseline.allowKv, current.permissions.kv),
                allowedDomains = if (allowedDomainsText == baseline.allowedDomainsText) {
                    current.permissions.allowedDomains
                } else {
                    merge(
                        parseAllowedDomains(allowedDomainsText),
                        parseAllowedDomains(baseline.allowedDomainsText),
                        current.permissions.allowedDomains,
                    )
                },
            ),
        )
    }

    companion object {
        fun fromManifest(manifest: ExtensionManifest) = BasicInfoDraft(
            name = manifest.name,
            description = manifest.description,
            version = manifest.version,
            author = manifest.author,
            capabilities = manifest.capabilities,
            allowKv = manifest.permissions.kv,
            allowedDomainsText = manifest.permissions.allowedDomains.joinToString(", "),
        )
    }
}

private val domainSplitRegex = Regex("""[\s,，]+""")
private val domainLabelRegex = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

private fun parseAllowedDomains(raw: String): List<String> =
    raw.split(domainSplitRegex)
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .distinct()

private fun isValidAllowedDomain(domain: String): Boolean =
    domain.length <= 253 && domain.split('.').all(domainLabelRegex::matches)

private val kvPreviewJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

@Composable
fun ScriptExtensionDetailPage(extensionId: String) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val repository = remember(context) { ExtensionRepository.forContext(context) }
    val extensions by repository.extensionsFlow.collectAsStateWithLifecycle()
    val renderRevision by ExtensionMessageRenderer.revisionFlow.collectAsStateWithLifecycle()
    val logRevision by ExtensionLogStore.revisionFlow.collectAsStateWithLifecycle()

    var hasLoaded by remember(repository) { mutableStateOf(extensions.isNotEmpty()) }
    var isBusy by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable(extensionId) { mutableStateOf(ExtensionDetailTab.BASIC_INFO) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showUpgradeDialog by remember { mutableStateOf(false) }
    var showClearKvDialog by remember { mutableStateOf(false) }

    LaunchedEffect(repository) {
        try {
            repository.listInstalled()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            hasLoaded = true
        }
    }

    val extension = remember(extensions, extensionId) {
        extensions.firstOrNull { it.manifest.id == extensionId }
    }

    if (extension == null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("编辑扩展") },
                    navigationIcon = { BackButton() },
                    colors = CustomColors.topBarColors,
                )
            },
            containerColor = CustomColors.topBarColors.containerColor,
        ) { innerPadding ->
            if (hasLoaded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = MaterialShapes.Cookie9Sided.toShape(),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Code,
                                contentDescription = null,
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "未找到该扩展",
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "该扩展不存在或已删除",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(onClick = { navController.popBackStack() }) {
                            Text("返回")
                        }
                    }
                }
            }
        }
        return
    }

    val manifest = extension.manifest

    // Hoist draft basic info and code across tab switches so unsaved edits are preserved.
    var draftBasicInfo by remember(manifest.id) { mutableStateOf(BasicInfoDraft.fromManifest(manifest)) }
    var baselineBasicInfo by remember(manifest.id) { mutableStateOf(BasicInfoDraft.fromManifest(manifest)) }
    var basicInfoError by remember(manifest.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(manifest, draftBasicInfo == baselineBasicInfo) {
        val incoming = BasicInfoDraft.fromManifest(manifest)
        if (draftBasicInfo == baselineBasicInfo) {
            draftBasicInfo = incoming
            baselineBasicInfo = incoming
        }
    }

    var draftSource by remember(manifest.id) { mutableStateOf(extension.scriptSource) }
    var lastSavedSource by remember(manifest.id) { mutableStateOf(extension.scriptSource) }
    var codeError by remember(manifest.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(extension.scriptSource) {
        if (draftSource == lastSavedSource) {
            draftSource = extension.scriptSource
        }
        lastSavedSource = extension.scriptSource
    }

    var kvEntries by remember(extensionId) { mutableStateOf<Map<String, JsonElement>>(emptyMap()) }
    var manualKvRefreshTick by remember(extensionId) { mutableIntStateOf(0) }

    LaunchedEffect(extensionId, renderRevision, manualKvRefreshTick) {
        try {
            kvEntries = repository.storage.listEntries(extensionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            kvEntries = emptyMap()
        }
    }

    val logs = remember(extensionId, logRevision) {
        ExtensionLogStore.logsFor(extensionId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
                    Switch(
                        checked = extension.enabled,
                        onCheckedChange = { checked ->
                            scope.launch {
                                try {
                                    repository.setEnabled(manifest.id, checked)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (error: Exception) {
                                    toaster.show("更新状态失败：${error.message ?: "未知错误"}")
                                }
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            ConnectedChoiceButtons(
                options = ExtensionDetailTab.entries,
                selected = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                minHeight = 42.dp,
            ) { tab, selected ->
                ConnectedChoiceLabel(
                    text = tab.label,
                    selected = selected,
                    icon = tab.icon,
                )
            }

            when (selectedTab) {
                ExtensionDetailTab.BASIC_INFO -> ExtensionBasicInfoTab(
                    extension = extension,
                    draft = draftBasicInfo,
                    savedDraft = baselineBasicInfo,
                    errorMessage = basicInfoError,
                    busy = isBusy,
                    onDraftChange = {
                        draftBasicInfo = it
                        if (basicInfoError != null) basicInfoError = null
                    },
                    onRestore = {
                        val latest = BasicInfoDraft.fromManifest(manifest)
                        draftBasicInfo = latest
                        baselineBasicInfo = latest
                        basicInfoError = null
                    },
                    onSave = {
                        if (isBusy) return@ExtensionBasicInfoTab
                        val trimmedName = draftBasicInfo.name.trim()
                        val trimmedVersion = draftBasicInfo.version.trim()
                        val parsedDomains = parseAllowedDomains(draftBasicInfo.allowedDomainsText)
                        val invalidDomain = parsedDomains.firstOrNull { !isValidAllowedDomain(it) }

                        when {
                            trimmedName.isEmpty() -> {
                                basicInfoError = "名称不能为空"
                                return@ExtensionBasicInfoTab
                            }
                            trimmedVersion.isEmpty() -> {
                                basicInfoError = "版本不能为空"
                                return@ExtensionBasicInfoTab
                            }
                            invalidDomain != null -> {
                                basicInfoError = "域名格式无效：$invalidDomain（仅支持小写域名，如 api.example.com）"
                                return@ExtensionBasicInfoTab
                            }
                        }

                        val submitted = draftBasicInfo
                        val baseline = baselineBasicInfo
                        scope.launch {
                            isBusy = true
                            try {
                                val updated = repository.upsertExtension(manifest.id) { existing ->
                                    val current = requireNotNull(existing) { "扩展不存在" }
                                    val updatedManifest = submitted.mergeInto(current.manifest, baseline)
                                    updatedManifest to current.scriptSource
                                }
                                val synced = BasicInfoDraft.fromManifest(updated.manifest)
                                draftBasicInfo = synced
                                baselineBasicInfo = synced
                                basicInfoError = null
                                toaster.show("已保存基本信息")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                basicInfoError = error.message ?: "保存失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    onUpgradeSample = { showUpgradeDialog = true },
                    onRequestDelete = { showDeleteDialog = true },
                    modifier = Modifier.weight(1f),
                )

                ExtensionDetailTab.CODE -> ExtensionCodeTab(
                    draftSource = draftSource,
                    savedSource = extension.scriptSource,
                    errorMessage = codeError,
                    busy = isBusy,
                    onDraftChange = {
                        draftSource = it
                        if (codeError != null) codeError = null
                    },
                    onRestore = {
                        draftSource = extension.scriptSource
                        codeError = null
                    },
                    onSave = {
                        if (isBusy) return@ExtensionCodeTab
                        val submitted = draftSource
                        scope.launch {
                            isBusy = true
                            try {
                                val updated = repository.updateSource(manifest.id, submitted)
                                if (draftSource == submitted) draftSource = updated.scriptSource
                                lastSavedSource = updated.scriptSource
                                codeError = null
                                toaster.show("脚本已校验并保存")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: IllegalArgumentException) {
                                codeError = error.message ?: "脚本语法校验失败"
                            } catch (error: Exception) {
                                codeError = error.message ?: "保存失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )

                ExtensionDetailTab.KV -> ExtensionKvTab(
                    hasKvPermission = manifest.permissions.kv,
                    entries = kvEntries,
                    busy = isBusy,
                    onRefresh = { manualKvRefreshTick++ },
                    onRequestClearAll = { showClearKvDialog = true },
                    onDeleteKey = { key ->
                        if (isBusy) return@ExtensionKvTab
                        scope.launch {
                            isBusy = true
                            try {
                                repository.storage.removeKey(extensionId, key)
                                manualKvRefreshTick++
                                toaster.show("已删除键「$key」")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                toaster.show("删除失败：${error.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )

                ExtensionDetailTab.LOGS -> ExtensionLogsTab(
                    logs = logs,
                    onClear = {
                        ExtensionLogStore.clear(extensionId)
                        toaster.show("已清空运行日志")
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    ConfirmSampleExtensionUpgrade(
        show = showUpgradeDialog,
        onConfirm = {
            showUpgradeDialog = false
            if (!isBusy) {
                scope.launch {
                    isBusy = true
                    try {
                        val upgraded = repository.refreshSampleExtension()
                        draftSource = upgraded.scriptSource
                        lastSavedSource = upgraded.scriptSource
                        codeError = null
                        val upgradedBasicInfo = BasicInfoDraft.fromManifest(upgraded.manifest)
                        draftBasicInfo = upgradedBasicInfo
                        baselineBasicInfo = upgradedBasicInfo
                        basicInfoError = null
                        toaster.show("已升级示例扩展")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        toaster.show("升级失败：${error.message ?: "未知错误"}")
                    } finally {
                        isBusy = false
                    }
                }
            }
        },
        onDismiss = { showUpgradeDialog = false },
    )

    RikkaConfirmDialog(
        show = showDeleteDialog,
        title = "删除扩展脚本",
        confirmText = "删除",
        dismissText = "取消",
        onConfirm = {
            showDeleteDialog = false
            scope.launch {
                isBusy = true
                try {
                    repository.delete(manifest.id)
                    toaster.show("已删除「${manifest.name}」")
                    navController.popBackStack()
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    toaster.show("删除失败：${error.message ?: "未知错误"}")
                } finally {
                    isBusy = false
                }
            }
        },
        onDismiss = { showDeleteDialog = false },
    ) {
        Text(
            text = "确定要删除「${manifest.name}」吗？删除后该扩展保存的 KV 本地存储数据与运行日志也会一并清除，且无法恢复。",
        )
    }

    RikkaConfirmDialog(
        show = showClearKvDialog,
        title = "清空 KV 数据",
        confirmText = "清空",
        dismissText = "取消",
        onConfirm = {
            showClearKvDialog = false
            scope.launch {
                isBusy = true
                try {
                    repository.storage.clearExtension(extensionId)
                    manualKvRefreshTick++
                    toaster.show("已清空全部 KV 数据")
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    toaster.show("清空失败：${error.message ?: "未知错误"}")
                } finally {
                    isBusy = false
                }
            }
        },
        onDismiss = { showClearKvDialog = false },
    ) {
        Text(
            text = "确定要清空「${manifest.name}」保存的全部 ${kvEntries.size} 条 KV 数据吗？此操作无法撤销。",
        )
    }
}

@Composable
private fun ExtensionBasicInfoTab(
    extension: InstalledExtension,
    draft: BasicInfoDraft,
    savedDraft: BasicInfoDraft,
    errorMessage: String?,
    busy: Boolean,
    onDraftChange: (BasicInfoDraft) -> Unit,
    onRestore: () -> Unit,
    onSave: () -> Unit,
    onUpgradeSample: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = extension.manifest
    val isDirty = draft != savedDraft
    val canUpgradeSample = manifest.id == SampleRpgExtension.manifest.id &&
        manifest.version != SampleRpgExtension.manifest.version

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (canUpgradeSample) {
            item(key = "basic_sample_upgrade") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(
                                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.12f),
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Sparkles,
                                    contentDescription = null,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "内置示例扩展有新版本",
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                )
                                Text(
                                    text = "当前 v${manifest.version} → 最新 v${SampleRpgExtension.manifest.version}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                        Button(
                            onClick = onUpgradeSample,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("升级内置示例至 v${SampleRpgExtension.manifest.version}")
                        }
                    }
                }
            }
        }

        item(key = "basic_info_group") {
            CardGroup(title = { Text("基本信息") }) {
                formItem {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { onDraftChange(draft.copy(name = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("名称") },
                        placeholder = { Text("输入扩展名称") },
                        maxLines = 2,
                        isError = draft.name.isBlank(),
                        shape = RoundedCornerShape(14.dp),
                    )

                    OutlinedTextField(
                        value = draft.description,
                        onValueChange = { onDraftChange(draft.copy(description = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("简介") },
                        placeholder = { Text("简短说明扩展功能") },
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = draft.version,
                            onValueChange = { onDraftChange(draft.copy(version = it)) },
                            enabled = !busy,
                            modifier = Modifier.weight(0.42f),
                            label = { Text("版本") },
                            placeholder = { Text("1.0.0") },
                            singleLine = true,
                            isError = draft.version.isBlank(),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFeatureSettings = "tnum",
                            ),
                            shape = RoundedCornerShape(14.dp),
                        )

                        OutlinedTextField(
                            value = draft.author,
                            onValueChange = { onDraftChange(draft.copy(author = it)) },
                            enabled = !busy,
                            modifier = Modifier.weight(0.58f),
                            label = { Text("作者") },
                            placeholder = { Text("可选") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                    }
                }

                item(
                    headlineContent = { Text("扩展 ID") },
                    supportingContent = {
                        SelectionContainer {
                            Text(
                                text = manifest.id,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    },
                    trailingContent = if (!extension.enabled) {
                        { ExtensionDisabledBadge() }
                    } else null,
                )
            }
        }

        item(key = "basic_capabilities_group") {
            CardGroup(title = { Text("声明能力") }) {
                formItem {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        detailCapabilityChoices.forEach { (capability, label) ->
                            val selected = capability in draft.capabilities
                            FilterChip(
                                selected = selected,
                                enabled = !busy,
                                onClick = {
                                    val updated = if (selected) {
                                        draft.capabilities - capability
                                    } else {
                                        draft.capabilities + capability
                                    }
                                    onDraftChange(draft.copy(capabilities = updated))
                                },
                                label = { Text(label, maxLines = 1) },
                                leadingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = HugeIcons.Tick01,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else null,
                            )
                        }
                    }
                }
            }
        }

        item(key = "basic_permissions_group") {
            CardGroup(title = { Text("权限设置") }) {
                switchItem(
                    checked = draft.allowKv,
                    onCheckedChange = { onDraftChange(draft.copy(allowKv = it)) },
                    enabled = !busy,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Database02,
                            containerColor = if (draft.allowKv) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (draft.allowKv) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    },
                    headlineContent = { Text("KV 存储") },
                    supportingContent = { Text("允许读写本地持久化数据") },
                )

                formItem(
                    headlineContent = { Text("允许访问的网络域名") },
                    supportingContent = { Text("多个域名可用逗号、空格或换行分隔") },
                ) {
                    OutlinedTextField(
                        value = draft.allowedDomainsText,
                        onValueChange = { onDraftChange(draft.copy(allowedDomainsText = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("留空表示完全离线，如 api.example.com") },
                        minLines = 1,
                        maxLines = 3,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        shape = RoundedCornerShape(14.dp),
                    )
                }
            }
        }

        if (errorMessage != null) {
            item(key = "basic_info_error") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Alert02,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(18.dp),
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item(key = "basic_info_actions") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = CustomColors.listItemColors.containerColor,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = if (isDirty) {
                                        MaterialTheme.extendColors.orange8
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    shape = CircleShape,
                                ),
                        )
                        Text(
                            text = if (isDirty) "有未保存修改" else "已保存",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isDirty) {
                                MaterialTheme.extendColors.orange8
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    TextButton(
                        onClick = onRestore,
                        enabled = isDirty && !busy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowTurnBackward,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("还原", maxLines = 1)
                    }

                    Button(
                        onClick = onSave,
                        enabled = isDirty && !busy,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.FloppyDisk,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("保存基本信息", maxLines = 1)
                    }
                }
            }
        }

        if (manifest.tools.isNotEmpty()) {
            item(key = "overview_tools_group") {
                CardGroup(title = { Text("注册工具 (${manifest.tools.size})") }) {
                    manifest.tools.forEach { tool ->
                        item(
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.Wrench01,
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = tool.name,
                                    fontFamily = FontFamily.Monospace,
                                )
                            },
                            supportingContent = {
                                Text(tool.description.ifBlank { "无描述" })
                            },
                        )
                    }
                }
            }
        }

        if (manifest.commands.isNotEmpty()) {
            item(key = "overview_commands_group") {
                CardGroup(title = { Text("注册斜杠命令 (${manifest.commands.size})") }) {
                    manifest.commands.forEach { cmd ->
                        val commandLabel = buildString {
                            append('/')
                            append(cmd.name)
                            if (cmd.usage.isNotBlank()) {
                                append(' ')
                                append(cmd.usage)
                            }
                        }
                        item(
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.ComputerTerminal01,
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = commandLabel,
                                    fontFamily = FontFamily.Monospace,
                                )
                            },
                            supportingContent = {
                                Text(cmd.description.ifBlank { "本地斜杠命令" })
                            },
                        )
                    }
                }
            }
        }

        item(key = "overview_delete_action") {
            FilledTonalButton(
                onClick = onRequestDelete,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Icon(
                    imageVector = HugeIcons.Delete01,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("删除此扩展")
            }
        }
    }
}

@Composable
private fun ExtensionCodeTab(
    draftSource: String,
    savedSource: String,
    errorMessage: String?,
    busy: Boolean,
    onDraftChange: (String) -> Unit,
    onRestore: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isModified = draftSource != savedSource

    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = CustomColors.listItemColors.containerColor,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(
                                color = if (isModified) {
                                    MaterialTheme.extendColors.orange8
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                shape = CircleShape,
                            ),
                    )
                    Text(
                        text = if (isModified) "已修改 · 未保存" else "已保存",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isModified) {
                            MaterialTheme.extendColors.orange8
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                TextButton(
                    onClick = onRestore,
                    enabled = isModified && !busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowTurnBackward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("还原", maxLines = 1)
                }

                Button(
                    onClick = onSave,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.FloppyDisk,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("校验并保存", maxLines = 1)
                }
            }
        }

        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert02,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(18.dp),
                    )
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        OutlinedTextField(
            value = draftSource,
            enabled = !busy,
            onValueChange = onDraftChange,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            ),
            placeholder = {
                Text(
                    text = "// 在此编写扩展脚本代码",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                    ),
                )
            },
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            ),
        )
    }
}

@Composable
private fun ExtensionKvTab(
    hasKvPermission: Boolean,
    entries: Map<String, JsonElement>,
    busy: Boolean,
    onRefresh: () -> Unit,
    onRequestClearAll: () -> Unit,
    onDeleteKey: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entryList = remember(entries) { entries.entries.toList() }

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "共 ${entryList.size} 条键值",
                style = MaterialTheme.typography.titleSmallEmphasized.copy(
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = onRefresh,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("刷新", maxLines = 1)
                }
                TextButton(
                    onClick = onRequestClearAll,
                    enabled = entryList.isNotEmpty() && !busy,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Delete01,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("清空全部", maxLines = 1)
                }
            }
        }

        if (!hasKvPermission) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Database02,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = "未开启 KV 存储权限",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (entryList.isEmpty()) {
            DetailTabEmptyState(
                icon = HugeIcons.Database02,
                title = "暂无 KV 数据",
                subtitle = "调用 RikkaExt.kv.set() 写入的数据将显示在此",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = entryList,
                    key = { _, entry -> "kv:${entry.key}" },
                ) { index, (key, value) ->
                    val formattedValue = remember(value) { formatKvPreview(value) }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(),
                        shape = cardGroupItemShape(index = index, count = entryList.size),
                        color = CustomColors.listItemColors.containerColor,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = key,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onDeleteKey(key) },
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Delete01,
                                        contentDescription = "删除键",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = 8.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = formattedValue,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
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

@Composable
private fun ExtensionLogsTab(
    logs: List<ExtensionLogEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "最近 ${logs.size} 条（最多保留 50 条）",
                style = MaterialTheme.typography.titleSmallEmphasized.copy(
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.primary,
            )
            TextButton(
                onClick = onClear,
                enabled = logs.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Clean,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("清空日志", maxLines = 1)
            }
        }

        if (logs.isEmpty()) {
            DetailTabEmptyState(
                icon = HugeIcons.ComputerTerminal01,
                title = "暂无运行日志",
                subtitle = "调用 RikkaExt.log() 或运行报错时将记录在此",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = logs,
                    key = { index, entry -> "log:${index}_${entry.timestampMs}" },
                ) { index, entry ->
                    val isError = entry.level == ExtensionLogLevel.ERROR
                    val formattedTime = remember(entry.timestampMs) {
                        timeFormatter.format(Date(entry.timestampMs))
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(),
                        shape = cardGroupItemShape(index = index, count = logs.size),
                        color = CustomColors.listItemColors.containerColor,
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
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (isError) {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    },
                                    contentColor = if (isError) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                ) {
                                    Text(
                                        text = if (isError) "ERROR" else "INFO",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }

                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ) {
                                    Text(
                                        text = entry.hook,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }

                                Spacer(Modifier.weight(1f))

                                Text(
                                    text = formattedTime,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            SelectionContainer {
                                Text(
                                    text = entry.message,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = if (isError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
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
private fun DetailTabEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun formatKvPreview(element: JsonElement): String = when (element) {
    is JsonPrimitive -> if (element.isString) element.content else element.toString()
    else -> kvPreviewJson.encodeToString(JsonElement.serializer(), element)
}
