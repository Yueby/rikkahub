package me.rerere.rikkahub.enhancement.extensions

import android.content.ClipData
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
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
import java.util.UUID

private enum class ExtensionDetailTab(
    val label: Int,
    val icon: ImageVector,
) {
    BASIC_INFO(R.string.ex_ext_basic_info, HugeIcons.GridView),
    CODE(R.string.ex_ext_code, HugeIcons.Code),
    KV(R.string.ex_ext_kv_data, HugeIcons.Database02),
    LOGS(R.string.ex_ext_logs, HugeIcons.ComputerTerminal01),
}

private val detailCapabilityChoices = listOf(
    ExtensionCapability.RENDER to R.string.ex_ext_render_cards,
    ExtensionCapability.TOOLS to R.string.ex_ext_ai_tools,
    ExtensionCapability.PROMPT to R.string.ex_ext_dynamic_prompts,
    ExtensionCapability.AFTER_RESPONSE to R.string.ex_ext_after_response,
    ExtensionCapability.CARD_ACTIONS to R.string.ex_ext_card_actions,
    ExtensionCapability.COMMANDS to R.string.ex_ext_slash_commands,
)

private class BasicInfoConflictException :
    IllegalStateException("基本信息已被外部更新，请还原后重新编辑")

@Serializable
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
            if (latest != original && latest != submitted) throw BasicInfoConflictException()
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
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    val repository = remember(context) { ExtensionRepository.forContext(context) }
    val extensions by repository.extensionsFlow.collectAsStateWithLifecycle()
    val renderRevision by ExtensionMessageRenderer.revisionFlow.collectAsStateWithLifecycle()
    val logRevision by ExtensionLogStore.revisionFlow.collectAsStateWithLifecycle()

    var hasLoaded by remember(repository) { mutableStateOf(extensions.isNotEmpty()) }
    var isBusy by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable(extensionId) { mutableStateOf(ExtensionDetailTab.BASIC_INFO) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showExportSheet by rememberSaveable(extensionId) { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showUpgradeDialog by remember { mutableStateOf(false) }
    var clearKvTarget by remember(extensionId) { mutableStateOf<String?>(null) }
    var debugPrompt by remember(extensionId) { mutableStateOf<String?>(null) }

    val sessionId = rememberSaveable(extensionId) { UUID.randomUUID().toString() }
    val editor = viewModel<ScriptExtensionEditor>(key = "$extensionId:$sessionId") {
        ScriptExtensionEditor(context.noBackupFilesDir, extensionId, sessionId)
    }
    LifecycleResumeEffect(editor) {
        onPauseOrDispose { editor.onPause() }
    }
    val exportController = rememberScriptExtensionExportController(
        extensionId = extensionId,
        repository = repository,
        editor = editor,
        externalBusy = isBusy,
    )
    val effectiveBusy = isBusy || exportController.isBusy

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

    LaunchedEffect(editor, extension?.installedAt) {
        if (extension != null) editor.load(extension)
    }
    val edits = editor.edits
    if (extension == null || edits == null || edits.installedAt != extension.installedAt) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.ex_ext_edit_title)) },
                    navigationIcon = { BackButton() },
                    colors = CustomColors.topBarColors,
                )
            },
            containerColor = CustomColors.topBarColors.containerColor,
        ) { innerPadding ->
            if (hasLoaded && extension == null) {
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
                                .size(96.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = MaterialShapes.Cookie9Sided.toShape(),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Code,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.ex_ext_not_found_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = stringResource(R.string.ex_ext_not_found_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        FilledTonalButton(onClick = { navController.popBackStack() }) {
                            Text(stringResource(R.string.ex_ext_back))
                        }
                    }
                }
            }
        }
        return
    }

    val manifest = extension.manifest

    var draftBasicInfo by edits.basic
    var baselineBasicInfo by edits.basicBaseline
    var basicInfoError by remember(manifest.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(manifest, draftBasicInfo == baselineBasicInfo) {
        val incoming = BasicInfoDraft.fromManifest(manifest)
        if (draftBasicInfo == baselineBasicInfo) {
            draftBasicInfo = incoming
            baselineBasicInfo = incoming
        }
    }

    var draftSource by edits.source
    var lastSavedSource by edits.sourceBaseline
    var codeError by remember(manifest.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(extension.scriptSource, draftSource == lastSavedSource) {
        if (draftSource == lastSavedSource) {
            draftSource = extension.scriptSource
            lastSavedSource = extension.scriptSource
        }
    }

    var kvEntries by remember(extensionId) { mutableStateOf<Map<String, JsonElement>>(emptyMap()) }
    var sessionStorageCount by remember(extensionId) { mutableIntStateOf(0) }
    var manualKvRefreshTick by remember(extensionId) { mutableIntStateOf(0) }

    LaunchedEffect(extensionId, renderRevision, manualKvRefreshTick) {
        try {
            kvEntries = repository.storage.listEntries(extensionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            kvEntries = emptyMap()
        }
        sessionStorageCount = repository.storage.countSessionStorages(extensionId)
    }

    val logs = remember(extensionId, logRevision) {
        ExtensionLogStore.logsFor(extensionId)
    }

    val checkUpdateFromUrl = {
        if (!effectiveBusy) {
            isBusy = true
            scope.launch {
                try {
                    val result = repository.checkAndUpdateFromUrl(extensionId)
                    val messageRes = when (result) {
                        UpdateExtensionResult.UPDATED -> R.string.ex_ext_updated
                        UpdateExtensionResult.UP_TO_DATE -> R.string.ex_ext_up_to_date
                    }
                    toaster.show(context.getString(messageRes))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = e.message ?: context.getString(R.string.ex_ext_unknown_error)
                    toaster.show(context.getString(R.string.ex_ext_check_update_failed, reason))
                } finally {
                    isBusy = false
                }
            }
        }
    }

    LaunchedEffect(effectiveBusy) {
        if (effectiveBusy) {
            moreMenuExpanded = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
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
                                    toaster.show(context.getString(R.string.ex_ext_status_update_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
                                }
                            }
                        },
                        enabled = !effectiveBusy,
                        modifier = Modifier.padding(end = 4.dp),
                    )

                    Box {
                        IconButton(
                            onClick = { moreMenuExpanded = true },
                            enabled = !effectiveBusy,
                        ) {
                            Icon(
                                imageVector = HugeIcons.MoreVertical,
                                contentDescription = stringResource(R.string.more_options),
                            )
                        }
                        DropdownMenuPopup(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                        ) {
                            val hasUpdateUrl = manifest.updateUrl.isNotBlank()
                            val primaryCount = if (hasUpdateUrl) 3 else 2
                            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ex_ext_export)) },
                                    leadingIcon = { Icon(HugeIcons.FileExport, contentDescription = null) },
                                    shape = MenuDefaults.itemShape(index = 0, count = primaryCount).shape,
                                    enabled = !effectiveBusy,
                                    onClick = {
                                        moreMenuExpanded = false
                                        showExportSheet = true
                                    },
                                )
                                if (hasUpdateUrl) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.ex_ext_check_update)) },
                                        leadingIcon = { Icon(HugeIcons.Refresh, contentDescription = null) },
                                        shape = MenuDefaults.itemShape(index = 1, count = primaryCount).shape,
                                        enabled = !effectiveBusy,
                                        onClick = {
                                            moreMenuExpanded = false
                                            checkUpdateFromUrl()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ex_ext_copy_debug_package)) },
                                    leadingIcon = { Icon(HugeIcons.Copy01, contentDescription = null) },
                                    shape = MenuDefaults.itemShape(index = primaryCount - 1, count = primaryCount).shape,
                                    enabled = !effectiveBusy,
                                    onClick = {
                                        moreMenuExpanded = false
                                        debugPrompt = buildExtensionDebugPrompt(extension, ExtensionLogStore.logsFor(extensionId))
                                    },
                                )
                            }
                            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
                            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                                val errorColor = MaterialTheme.colorScheme.error
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ex_ext_delete_this)) },
                                    leadingIcon = { Icon(HugeIcons.Delete01, contentDescription = null) },
                                    shape = MenuDefaults.itemShape(index = 0, count = 1).shape,
                                    colors = MenuDefaults.itemColors(
                                        textColor = errorColor,
                                        leadingIconColor = errorColor,
                                    ),
                                    enabled = !effectiveBusy,
                                    onClick = {
                                        moreMenuExpanded = false
                                        showDeleteDialog = true
                                    },
                                )
                            }
                        }
                    }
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
                    text = stringResource(tab.label),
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
                    busy = effectiveBusy,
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
                        if (effectiveBusy) return@ExtensionBasicInfoTab
                        val trimmedName = draftBasicInfo.name.trim()
                        val trimmedVersion = draftBasicInfo.version.trim()
                        val parsedDomains = parseAllowedDomains(draftBasicInfo.allowedDomainsText)
                        val invalidDomain = parsedDomains.firstOrNull { !isValidAllowedDomain(it) }

                        when {
                            trimmedName.isEmpty() -> {
                                basicInfoError = context.getString(R.string.ex_ext_name_required)
                                return@ExtensionBasicInfoTab
                            }
                            trimmedVersion.isEmpty() -> {
                                basicInfoError = context.getString(R.string.ex_ext_version_required)
                                return@ExtensionBasicInfoTab
                            }
                            invalidDomain != null -> {
                                basicInfoError = context.getString(R.string.ex_ext_domain_invalid, invalidDomain)
                                return@ExtensionBasicInfoTab
                            }
                        }

                        val submitted = draftBasicInfo
                        val baseline = baselineBasicInfo
                        scope.launch {
                            isBusy = true
                            try {
                                val updated = repository.upsertExtension(manifest.id) { existing ->
                                    val current = requireNotNull(existing) { context.getString(R.string.ex_ext_not_found) }
                                    val updatedManifest = submitted.mergeInto(current.manifest, baseline)
                                    updatedManifest to current.scriptSource
                                }
                                val synced = BasicInfoDraft.fromManifest(updated.manifest)
                                draftBasicInfo = synced
                                baselineBasicInfo = synced
                                basicInfoError = null
                                toaster.show(context.getString(R.string.ex_ext_basic_info_saved))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: BasicInfoConflictException) {
                                basicInfoError = context.getString(R.string.ex_ext_basic_info_conflict)
                            } catch (error: Exception) {
                                basicInfoError = error.message ?: context.getString(R.string.ex_ext_save_failed)
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    onUpgradeSample = { showUpgradeDialog = true },
                    modifier = Modifier.weight(1f),
                )

                ExtensionDetailTab.CODE -> ExtensionCodeTab(
                    draftSource = draftSource,
                    savedSource = extension.scriptSource,
                    errorMessage = codeError,
                    busy = effectiveBusy,
                    onDraftChange = {
                        draftSource = it
                        if (codeError != null) codeError = null
                    },
                    onRestore = {
                        draftSource = extension.scriptSource
                        lastSavedSource = extension.scriptSource
                        codeError = null
                    },
                    onSave = {
                        if (effectiveBusy) return@ExtensionCodeTab
                        val submitted = draftSource
                        val baseline = lastSavedSource
                        scope.launch {
                            isBusy = true
                            try {
                                val updated = repository.updateSource(manifest.id, submitted, baseline)
                                if (draftSource == submitted) draftSource = updated.scriptSource
                                lastSavedSource = updated.scriptSource
                                codeError = null
                                toaster.show(context.getString(R.string.ex_ext_script_saved))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: IllegalArgumentException) {
                                codeError = error.message ?: context.getString(R.string.ex_ext_syntax_failed)
                            } catch (error: Exception) {
                                codeError = error.message ?: context.getString(R.string.ex_ext_save_failed)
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
                    sessionStorageCount = sessionStorageCount,
                    busy = effectiveBusy,
                    onRefresh = { manualKvRefreshTick++ },
                    onRequestClearAll = { clearKvTarget = "kv" },
                    onRequestClearSession = { clearKvTarget = "sessionKv" },
                    onDeleteKey = { key ->
                        if (effectiveBusy) return@ExtensionKvTab
                        scope.launch {
                            isBusy = true
                            try {
                                repository.storage.removeKey(extensionId, key)
                                manualKvRefreshTick++
                                toaster.show(context.getString(R.string.ex_ext_kv_key_deleted, key))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                toaster.show(context.getString(R.string.ex_ext_delete_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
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
                        toaster.show(context.getString(R.string.ex_ext_logs_cleared))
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
            if (!effectiveBusy) {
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
                        toaster.show(context.getString(R.string.ex_ext_sample_updated))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        toaster.show(context.getString(R.string.ex_ext_update_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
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
        title = stringResource(R.string.ex_ext_delete_title),
        confirmText = stringResource(R.string.ex_ext_delete),
        dismissText = stringResource(R.string.ex_ext_cancel),
        onConfirm = {
            showDeleteDialog = false
            if (effectiveBusy) return@RikkaConfirmDialog
            scope.launch {
                isBusy = true
                try {
                    repository.delete(manifest.id)
                    toaster.show(context.getString(R.string.ex_ext_deleted, manifest.name))
                    navController.popBackStack()
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    toaster.show(context.getString(R.string.ex_ext_delete_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
                } finally {
                    isBusy = false
                }
            }
        },
        onDismiss = { showDeleteDialog = false },
    ) {
        Text(
            text = stringResource(R.string.ex_ext_delete_detail_confirm, manifest.name),
        )
    }

    val kvTarget = clearKvTarget
    RikkaConfirmDialog(
        show = kvTarget != null,
        title = stringResource(
            if (kvTarget == "sessionKv") {
                R.string.ex_ext_clear_session_kv_title
            } else {
                R.string.ex_ext_clear_kv_title
            },
        ),
        confirmText = stringResource(R.string.ex_ext_clear),
        dismissText = stringResource(R.string.ex_ext_cancel),
        onConfirm = {
            clearKvTarget = null
            scope.launch {
                isBusy = true
                try {
                    if (kvTarget == "sessionKv") {
                        repository.storage.clearSessionStorage(extensionId)
                    } else {
                        repository.storage.clearGlobalStorage(extensionId)
                    }
                    manualKvRefreshTick++
                    toaster.show(context.getString(R.string.ex_ext_kv_cleared))
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    toaster.show(context.getString(R.string.ex_ext_clear_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
                } finally {
                    isBusy = false
                }
            }
        },
        onDismiss = { clearKvTarget = null },
    ) {
        Text(
            text = if (kvTarget == "sessionKv") {
                stringResource(R.string.ex_ext_clear_session_kv_confirm, manifest.name, sessionStorageCount)
            } else {
                stringResource(R.string.ex_ext_clear_kv_confirm, manifest.name, kvEntries.size)
            },
        )
    }

    debugPrompt?.let { prompt ->
        val label = stringResource(R.string.ex_ext_debug_package)
        RikkaConfirmDialog(
            show = true,
            title = label,
            confirmText = stringResource(R.string.confirm),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                debugPrompt = null
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, prompt)))
                    toaster.show(context.getString(R.string.ex_ext_debug_package_copied))
                }
            },
            onDismiss = { debugPrompt = null },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }
        }
    }

    if (showExportSheet) {
        ScriptExtensionExportSheet(
            extension = extension,
            hasUnsavedBasicInfo = draftBasicInfo != baselineBasicInfo,
            hasUnsavedCode = draftSource != extension.scriptSource,
            controller = exportController,
            onDismiss = { showExportSheet = false },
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
                                    text = stringResource(R.string.ex_ext_sample_new_version),
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                )
                                Text(
                                    text = stringResource(R.string.ex_ext_sample_version_change, manifest.version, SampleRpgExtension.manifest.version),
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
                            Text(stringResource(R.string.ex_ext_update_sample_to, SampleRpgExtension.manifest.version))
                        }
                    }
                }
            }
        }

        item(key = "basic_info_group") {
            CardGroup(title = { Text(stringResource(R.string.ex_ext_basic_info)) }) {
                formItem {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { onDraftChange(draft.copy(name = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_name)) },
                        placeholder = { Text(stringResource(R.string.ex_ext_name_hint)) },
                        maxLines = 2,
                        isError = draft.name.isBlank(),
                        shape = RoundedCornerShape(14.dp),
                    )

                    OutlinedTextField(
                        value = draft.description,
                        onValueChange = { onDraftChange(draft.copy(description = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_description)) },
                        placeholder = { Text(stringResource(R.string.ex_ext_detail_description_hint)) },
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
                            label = { Text(stringResource(R.string.ex_ext_version)) },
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
                            label = { Text(stringResource(R.string.ex_ext_author)) },
                            placeholder = { Text(stringResource(R.string.ex_ext_optional)) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                    }
                }

                item(
                    headlineContent = { Text(stringResource(R.string.ex_ext_id)) },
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
            CardGroup(title = { Text(stringResource(R.string.ex_ext_declared_capabilities)) }) {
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
                                label = { Text(stringResource(label), maxLines = 1) },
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
            CardGroup(title = { Text(stringResource(R.string.ex_ext_permissions)) }) {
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
                    headlineContent = { Text(stringResource(R.string.ex_ext_kv_storage)) },
                    supportingContent = { Text(stringResource(R.string.ex_ext_kv_access_hint)) },
                )

                formItem(
                    headlineContent = { Text(stringResource(R.string.ex_ext_allowed_domains)) },
                    supportingContent = { Text(stringResource(R.string.ex_ext_domains_separator_hint)) },
                ) {
                    OutlinedTextField(
                        value = draft.allowedDomainsText,
                        onValueChange = { onDraftChange(draft.copy(allowedDomainsText = it)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.ex_ext_domains_hint)) },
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
                            text = if (isDirty) stringResource(R.string.ex_ext_unsaved) else stringResource(R.string.ex_ext_saved),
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
                        Text(stringResource(R.string.ex_ext_reset), maxLines = 1)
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
                        Text(stringResource(R.string.ex_ext_save_basic_info), maxLines = 1)
                    }
                }
            }
        }

        if (manifest.tools.isNotEmpty()) {
            item(key = "overview_tools_group") {
                CardGroup(title = { Text(stringResource(R.string.ex_ext_registered_tools_count, manifest.tools.size)) }) {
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
                                Text(tool.description.ifBlank { stringResource(R.string.ex_ext_no_description) })
                            },
                        )
                    }
                }
            }
        }

        if (manifest.commands.isNotEmpty()) {
            item(key = "overview_commands_group") {
                CardGroup(title = { Text(stringResource(R.string.ex_ext_registered_commands_count, manifest.commands.size)) }) {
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
                                Text(cmd.description.ifBlank { stringResource(R.string.ex_ext_local_slash_command) })
                            },
                        )
                    }
                }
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
                        text = if (isModified) stringResource(R.string.ex_ext_modified_unsaved) else stringResource(R.string.ex_ext_saved),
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
                    Text(stringResource(R.string.ex_ext_reset), maxLines = 1)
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
                    Text(stringResource(R.string.ex_ext_validate_save), maxLines = 1)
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
                    text = stringResource(R.string.ex_ext_code_hint),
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
    sessionStorageCount: Int,
    busy: Boolean,
    onRefresh: () -> Unit,
    onRequestClearAll: () -> Unit,
    onRequestClearSession: () -> Unit,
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
                text = "kv · " + stringResource(R.string.ex_ext_kv_count, entryList.size),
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
                    Text(stringResource(R.string.ex_ext_refresh), maxLines = 1)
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
                    Text(stringResource(R.string.ex_ext_clear_all), maxLines = 1)
                }
            }
        }

        if (sessionStorageCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.ex_ext_session_kv_label, sessionStorageCount),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                TextButton(
                    onClick = onRequestClearSession,
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.ex_ext_clear))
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
                        text = stringResource(R.string.ex_ext_kv_permission_disabled),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (entryList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                ExtensionEmptyState(
                    message = stringResource(R.string.ex_ext_kv_empty),
                    description = stringResource(R.string.ex_ext_kv_empty_hint),
                    icon = HugeIcons.Database02,
                )
            }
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
                                        contentDescription = stringResource(R.string.ex_ext_delete_key),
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
                text = stringResource(R.string.ex_ext_log_count, logs.size),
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
                Text(stringResource(R.string.ex_ext_clear_logs), maxLines = 1)
            }
        }

        if (logs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                ExtensionEmptyState(
                    message = stringResource(R.string.ex_ext_logs_empty),
                    description = stringResource(R.string.ex_ext_logs_empty_hint),
                    icon = HugeIcons.ComputerTerminal01,
                )
            }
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

private fun redactDebugCredentials(text: String): String = redactFreeTextSecrets(text)

internal fun buildExtensionDebugPrompt(extension: InstalledExtension, logs: List<ExtensionLogEntry>): String =
    buildString {
        val manifest = extension.manifest
        appendLine("隐私提醒：常见凭据已脱敏。分享前请检查脚本和日志中是否仍有敏感信息。")
        appendLine("请根据扩展清单、脚本和近期日志定位问题，并给出修复建议。")
        appendLine()
        appendLine("## 扩展清单摘要")
        appendLine("标识：${manifest.id}")
        appendLine("名称：${redactDebugCredentials(manifest.name).take(200)}")
        appendLine("版本：${redactDebugCredentials(manifest.version).take(100)}")
        appendLine("能力：${manifest.capabilities.joinToString()}")
        appendLine("KV 权限：${manifest.permissions.kv}")
        appendLine("HTTP 允许域名（最多 10 项）：${manifest.permissions.allowedDomains.take(10).joinToString()}")
        appendLine()
        appendLine("## 当前已保存的脚本")
        appendLine(redactDebugCredentials(extension.scriptSource))
        appendLine()
        appendLine("## 最近日志（最新在前）")
        if (logs.isEmpty()) appendLine("暂无日志")
        for (entry in logs) {
            appendLine("${java.time.Instant.ofEpochMilli(entry.timestampMs)} [${entry.level}] ${redactDebugCredentials(entry.hook)}: ${redactDebugCredentials(entry.message)}")
        }
    }

private fun formatKvPreview(element: JsonElement): String = when (element) {
    is JsonPrimitive -> if (element.isString) element.content else element.toString()
    else -> kvPreviewJson.encodeToString(JsonElement.serializer(), element)
}
