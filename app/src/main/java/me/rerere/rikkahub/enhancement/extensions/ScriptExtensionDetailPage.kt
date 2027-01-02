package me.rerere.rikkahub.enhancement.extensions

import android.content.ClipData
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.GlobalRefresh
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.ActionMenuPopup
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.theme.semanticColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal enum class ExtensionDetailTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int,
) : PagerTab {
    BASIC_INFO(HugeIcons.GridView, R.string.ex_ext_basic_info),
    CODE(HugeIcons.Code, R.string.ex_ext_code),
    KV(HugeIcons.Database02, R.string.ex_ext_kv_data),
    LOGS(HugeIcons.ComputerTerminal01, R.string.ex_ext_logs);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

internal fun availableExtensionDetailTabs(isLibrary: Boolean): List<ExtensionDetailTab> =
    if (isLibrary) {
        listOf(ExtensionDetailTab.BASIC_INFO, ExtensionDetailTab.CODE)
    } else {
        ExtensionDetailTab.entries
    }

internal fun resolveExtensionDetailTab(
    tabs: List<ExtensionDetailTab>,
    page: Int,
): ExtensionDetailTab = tabs.getOrNull(page.coerceIn(0, tabs.lastIndex.coerceAtLeast(0)))
    ?: ExtensionDetailTab.BASIC_INFO

internal val detailCapabilityChoices = listOf(
    ExtensionCapability.RENDER to R.string.ex_ext_render_cards,
    ExtensionCapability.TOOLS to R.string.ex_ext_ai_tools,
    ExtensionCapability.PROMPT to R.string.ex_ext_dynamic_prompts,
    ExtensionCapability.AFTER_RESPONSE to R.string.ex_ext_after_response,
    ExtensionCapability.CARD_ACTIONS to R.string.ex_ext_card_actions,
    ExtensionCapability.COMMANDS to R.string.ex_ext_slash_commands,
)

private class BasicInfoConflictException :
    IllegalStateException("基本信息已被外部更新，请还原后重新编辑")

private data class PendingBasicInfoPermissionSave(
    val expectedRevision: String,
    val updatedManifest: ExtensionManifest,
    val addedDomains: List<String>,
    val addedImageDomains: List<String>,
    val addedBackgroundHttp: Boolean,
)

@Serializable
internal data class BasicInfoDraft(
    val name: String,
    val description: String,
    val version: String,
    val author: String,
    val capabilities: Set<ExtensionCapability>,
    val allowKv: Boolean,
    val allowedDomainsText: String,
    val allowedImageDomainsText: String = "",
    val allowBackgroundHttp: Boolean = false,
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
                allowedImageDomains = if (allowedImageDomainsText == baseline.allowedImageDomainsText) {
                    current.permissions.allowedImageDomains
                } else {
                    merge(
                        parseAllowedDomains(allowedImageDomainsText),
                        parseAllowedDomains(baseline.allowedImageDomainsText),
                        current.permissions.allowedImageDomains,
                    )
                },
                allowBackgroundHttp = merge(
                    allowBackgroundHttp,
                    baseline.allowBackgroundHttp,
                    current.permissions.allowBackgroundHttp,
                ),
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
            allowedImageDomainsText = manifest.permissions.allowedImageDomains.joinToString(", "),
            allowBackgroundHttp = manifest.permissions.allowBackgroundHttp,
        )
    }
}

private val domainSplitRegex = Regex("""[\s,，]+""")
private val domainLabelRegex = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val imageDomainValidationProbe = ExtensionManifest(
    id = "probe-id",
    name = "probe",
)

private fun parseAllowedDomains(raw: String): List<String> =
    raw.split(domainSplitRegex)
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .distinct()

private fun isValidAllowedDomain(domain: String): Boolean =
    domain.length <= 253 && domain.split('.').all(domainLabelRegex::matches)

internal fun isValidAllowedImageDomain(domain: String): Boolean =
    runCatching {
        validateManifest(
            imageDomainValidationProbe.copy(
                permissions = ExtensionPermissions(allowedImageDomains = listOf(domain)),
            ),
        )
    }.isSuccess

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
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showExportSheet by rememberSaveable(extensionId) { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deleteDependents by remember(extensionId) { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var showUpgradeDialog by remember { mutableStateOf(false) }
    var clearKvTarget by remember(extensionId) { mutableStateOf<String?>(null) }
    var debugPrompt by remember(extensionId) { mutableStateOf<String?>(null) }
    var pendingUrlUpdate by remember(extensionId) { mutableStateOf<Pair<InstalledExtension, InstalledExtension>?>(null) }
    var urlUpdateReviewError by remember(extensionId) { mutableStateOf<String?>(null) }
    var showLibraryPicker by remember(extensionId) { mutableStateOf(false) }
    var showLibrariesQuickSheet by remember(extensionId) { mutableStateOf(false) }
    var pendingLibraryLock by remember(extensionId) { mutableStateOf<Pair<InstalledExtension, LibrarySnapshotReview>?>(null) }
    var libraryLockError by remember(extensionId) { mutableStateOf<String?>(null) }
    var inspectLockedLibrary by remember(extensionId) { mutableStateOf<LockedLibrary?>(null) }
    var removeLibraryTarget by remember(extensionId) { mutableStateOf<LockedLibraryItemState?>(null) }
    var pendingPermissionSave by remember(extensionId) { mutableStateOf<PendingBasicInfoPermissionSave?>(null) }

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

    LaunchedEffect(repository, extensionId) {
        try {
            repository.listInstalled()
            try {
                repository.project(extensionId)
            } catch (_: IllegalArgumentException) {
            }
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

    LaunchedEffect(editor, extension?.installedAt, extension?.installationId) {
        if (extension != null) editor.load(extension)
    }
    val edits = editor.edits
    if (extension == null || edits == null || !edits.matchesInstallation(extension)) {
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
    val isLibrary = manifest.kind == ExtensionKind.LIBRARY
    val availableTabs = remember(isLibrary) { availableExtensionDetailTabs(isLibrary) }
    val pagerState = rememberPagerState(pageCount = { availableTabs.size })
    val codeTabIndex = remember(availableTabs) { availableTabs.indexOf(ExtensionDetailTab.CODE) }
    val isCodeTabActive = pagerState.currentPage == codeTabIndex
    val openCodeTab = {
        if (codeTabIndex >= 0) {
            scope.launch { pagerState.animateScrollToPage(codeTabIndex) }
        }
    }

    LaunchedEffect(availableTabs) {
        val clamped = pagerState.currentPage.coerceIn(0, availableTabs.lastIndex)
        if (clamped != pagerState.currentPage) {
            pagerState.scrollToPage(clamped)
        }
    }

    val installedLibraries = remember(extensions) {
        extensions.filter { it.manifest.kind == ExtensionKind.LIBRARY }
    }
    val lockedLibraryStates = remember(extension, installedLibraries) {
        if (isLibrary) emptyList() else resolveLockedLibraryStates(extension, installedLibraries)
    }
    val libraryUpdateCount = remember(lockedLibraryStates) {
        lockedLibraryStates.count { it.status == LockedLibraryStatus.UPDATE_AVAILABLE }
    }
    val libraryDependents = remember(extensions, manifest.id, isLibrary) {
        if (!isLibrary) {
            emptyList()
        } else {
            extensions.filter { it.manifest.kind == ExtensionKind.SCRIPT && manifest.id in it.lockedLibraries }
        }
    }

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

    var draftWorkspace by edits.workspace
    var baselineWorkspace by edits.workspaceBaseline
    var workspaceBaselineRevision by edits.baselineRevision
    var selectedFilePath by edits.selectedFilePath
    var currentDirectory by edits.currentDirectory
    var codeError by remember(manifest.id) { mutableStateOf<String?>(null) }
    var codeConflict by remember(manifest.id) { mutableStateOf(false) }

    LaunchedEffect(extension.revision, draftWorkspace == baselineWorkspace) {
        if (draftWorkspace == baselineWorkspace && workspaceBaselineRevision != extension.revision) {
            edits.syncWorkspaceWithSaved(extension)
            codeConflict = false
        }
    }

    var kvEntries by remember(extensionId) { mutableStateOf<Map<String, JsonElement>>(emptyMap()) }
    var sessionStorageCount by remember(extensionId) { mutableIntStateOf(0) }
    var manualKvRefreshTick by remember(extensionId) { mutableIntStateOf(0) }

    LaunchedEffect(extensionId, isLibrary, renderRevision, manualKvRefreshTick) {
        if (isLibrary) {
            kvEntries = emptyMap()
            sessionStorageCount = 0
            return@LaunchedEffect
        }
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
                    val baseline = repository.project(extensionId)
                    val preview = repository.previewFromUrl(baseline.manifest.updateUrl)
                    require(preview.manifest.id == baseline.manifest.id) {
                        "更新包的扩展 ID 与当前扩展不一致"
                    }
                    require(preview.manifest.kind == baseline.manifest.kind) {
                        "更新包的扩展类型与当前不一致"
                    }
                    if (preview.contentDigest == baseline.contentDigest) {
                        toaster.show(context.getString(R.string.ex_ext_up_to_date))
                    } else {
                        pendingUrlUpdate = baseline to preview
                        urlUpdateReviewError = null
                    }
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

    val openLibraryReview: (String, LockedLibrary?) -> Unit = { libraryId, locked ->
        if (!effectiveBusy) {
            isBusy = true
            scope.launch {
                try {
                    val latestHost = repository.project(manifest.id)
                    val targetLib = repository.project(libraryId)
                    pendingLibraryLock = latestHost to buildLibrarySnapshotReview(locked, targetLib)
                    libraryLockError = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toaster.show(e.message ?: "读取公共库失败")
                } finally {
                    isBusy = false
                }
            }
        }
    }

    val requestDeleteExtension = {
        if (!effectiveBusy) {
            if (isLibrary) {
                isBusy = true
                scope.launch {
                    try {
                        deleteDependents = repository.dependents(manifest.id)
                        showDeleteDialog = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        deleteDependents = libraryDependents
                        showDeleteDialog = true
                    } finally {
                        isBusy = false
                    }
                }
            } else {
                deleteDependents = emptyList()
                showDeleteDialog = true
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
                    if (!isLibrary) {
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
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(end = 4.dp),
                        ) {
                            Text(
                                text = "公共库",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }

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
                        ActionMenuPopup(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                            actions = buildList {
                                add(
                                    ItemAction(
                                        text = stringResource(R.string.ex_ext_export),
                                        icon = HugeIcons.FileExport,
                                        enabled = !effectiveBusy,
                                        onClick = { showExportSheet = true },
                                    ),
                                )
                                if (manifest.updateUrl.isNotBlank()) {
                                    add(
                                        ItemAction(
                                            text = stringResource(R.string.ex_ext_check_update),
                                            icon = HugeIcons.Refresh,
                                            enabled = !effectiveBusy,
                                            onClick = { checkUpdateFromUrl() },
                                        ),
                                    )
                                }
                                add(
                                    ItemAction(
                                        text = stringResource(R.string.ex_ext_copy_debug_package),
                                        icon = HugeIcons.Copy01,
                                        enabled = !effectiveBusy,
                                        onClick = {
                                            debugPrompt = buildExtensionDebugPrompt(
                                                extension,
                                                ExtensionLogStore.logsFor(extensionId),
                                            )
                                        },
                                    ),
                                )
                                add(
                                    ItemAction(
                                        text = if (isLibrary) "删除此公共库" else stringResource(R.string.ex_ext_delete_this),
                                        icon = HugeIcons.Delete01,
                                        destructive = true,
                                        enabled = !effectiveBusy,
                                        onClick = requestDeleteExtension,
                                    ),
                                )
                            },
                        )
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
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            PagerTabs(
                pagerState = pagerState,
                tabs = availableTabs,
                modifier = Modifier.padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (resolveExtensionDetailTab(availableTabs, page)) {
                    ExtensionDetailTab.BASIC_INFO -> ExtensionBasicInfoTab(
                        extension = extension,
                        draft = draftBasicInfo,
                        savedDraft = baselineBasicInfo,
                        workspaceDraft = draftWorkspace,
                        lockedLibraryStates = lockedLibraryStates,
                        libraryDependents = libraryDependents,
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
                            val parsedDomains = if (isLibrary) emptyList() else parseAllowedDomains(draftBasicInfo.allowedDomainsText)
                            val invalidDomain = parsedDomains.firstOrNull { !isValidAllowedDomain(it) }
                            val parsedImageDomains = if (isLibrary) emptyList() else parseAllowedDomains(draftBasicInfo.allowedImageDomainsText)
                            val invalidImageDomain = parsedImageDomains.firstOrNull { !isValidAllowedImageDomain(it) }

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
                                invalidImageDomain != null -> {
                                    basicInfoError = "可信图片域名格式无效：$invalidImageDomain"
                                    return@ExtensionBasicInfoTab
                                }
                            }

                            val submitted = draftBasicInfo
                            val baseline = baselineBasicInfo
                            scope.launch {
                                isBusy = true
                                try {
                                    val current = repository.project(manifest.id)
                                    val updatedManifest = submitted.mergeInto(current.manifest, baseline)
                                    val addedDomains = updatedManifest.permissions.allowedDomains -
                                        current.manifest.permissions.allowedDomains.toSet()
                                    val addedImageDomains = updatedManifest.permissions.allowedImageDomains -
                                        current.manifest.permissions.allowedImageDomains.toSet()
                                    val addedBackgroundHttp = updatedManifest.permissions.allowBackgroundHttp &&
                                        !current.manifest.permissions.allowBackgroundHttp

                                    if (addedDomains.isNotEmpty() || addedImageDomains.isNotEmpty() || addedBackgroundHttp) {
                                        pendingPermissionSave = PendingBasicInfoPermissionSave(
                                            expectedRevision = current.revision,
                                            updatedManifest = updatedManifest,
                                            addedDomains = addedDomains,
                                            addedImageDomains = addedImageDomains,
                                            addedBackgroundHttp = addedBackgroundHttp,
                                        )
                                        return@launch
                                    }

                                    val updated = repository.mutateProject(
                                        id = manifest.id,
                                        expectedRevision = current.revision,
                                        confirmedPermissions = updatedManifest.permissions,
                                        confirmedCapabilities = updatedManifest.capabilities,
                                    ) {
                                        this.manifest = updatedManifest
                                    }
                                    if (workspaceBaselineRevision == current.revision) {
                                        workspaceBaselineRevision = updated.revision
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
                                } catch (_: ExtensionRevisionMismatch) {
                                    basicInfoError = context.getString(R.string.ex_ext_basic_info_conflict)
                                } catch (error: Exception) {
                                    basicInfoError = error.message ?: context.getString(R.string.ex_ext_save_failed)
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        onOpenCodeTab = openCodeTab,
                        onCopyLibraryImport = {
                            val snippet = "import * as lib from '@lib/${manifest.id}';"
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("import", snippet)))
                                toaster.show("已复制 @lib/${manifest.id} 导入语句")
                            }
                        },
                        onRequestAddLibrary = { showLibraryPicker = true },
                        onRequestUpgradeLibrary = { state -> openLibraryReview(state.id, state.locked) },
                        onRequestInspectSnapshot = { locked -> inspectLockedLibrary = locked },
                        onRequestRemoveLibrary = { state -> removeLibraryTarget = state },
                        onUpgradeSample = { showUpgradeDialog = true },
                        modifier = Modifier.fillMaxSize(),
                    )

                    ExtensionDetailTab.CODE -> ExtensionProjectCodeTab(
                        extension = extension,
                        workspace = draftWorkspace,
                        baseline = baselineWorkspace,
                        selectedFilePath = selectedFilePath,
                        currentDirectory = currentDirectory,
                        errorMessage = codeError,
                        hasConflict = codeConflict,
                        busy = effectiveBusy,
                        libraryUpdateCount = libraryUpdateCount,
                        isActive = isCodeTabActive,
                        onWorkspaceChange = {
                            draftWorkspace = it
                            if (codeError != null) codeError = null
                        },
                        onSelectFile = { selectedFilePath = it },
                        onDirectoryChange = { currentDirectory = it },
                        onRestore = {
                            edits.syncWorkspaceWithSaved(extension)
                            codeError = null
                            codeConflict = false
                        },
                        onReloadLatest = {
                            if (effectiveBusy) return@ExtensionProjectCodeTab
                            scope.launch {
                                isBusy = true
                                try {
                                    val latest = repository.project(manifest.id)
                                    edits.syncWorkspaceWithSaved(latest)
                                    codeError = null
                                    codeConflict = false
                                    toaster.show("已重新载入最新项目内容")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (error: Exception) {
                                    codeError = error.message ?: "载入失败"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        onSave = {
                            if (effectiveBusy) return@ExtensionProjectCodeTab
                            val submitted = draftWorkspace
                            val baseSnapshot = baselineWorkspace
                            val expectedRev = workspaceBaselineRevision
                            scope.launch {
                                isBusy = true
                                try {
                                    val updated = repository.mutateProject(
                                        id = manifest.id,
                                        expectedRevision = expectedRev ?: throw ExtensionRevisionMismatch(),
                                    ) {
                                        submitted.applyTo(this, baseSnapshot)
                                    }
                                    if (draftWorkspace == submitted) {
                                        edits.syncWorkspaceWithSaved(updated)
                                    } else {
                                        baselineWorkspace = ProjectWorkspaceDraft.fromExtension(updated)
                                        workspaceBaselineRevision = updated.revision
                                    }
                                    codeError = null
                                    codeConflict = false
                                    toaster.show(context.getString(R.string.ex_ext_script_saved))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: ExtensionRevisionMismatch) {
                                    codeConflict = true
                                    codeError = "项目已被其他操作修改（版本冲突），请重新载入最新内容后再编辑。"
                                } catch (error: IllegalArgumentException) {
                                    codeConflict = false
                                    codeError = error.message ?: context.getString(R.string.ex_ext_syntax_failed)
                                } catch (error: Exception) {
                                    codeConflict = false
                                    codeError = error.message ?: context.getString(R.string.ex_ext_save_failed)
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        onOpenLibrariesSheet = { showLibrariesQuickSheet = true },
                        modifier = Modifier.fillMaxSize(),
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
                        modifier = Modifier.fillMaxSize(),
                    )

                    ExtensionDetailTab.LOGS -> ExtensionLogsTab(
                        logs = logs,
                        onClear = {
                            ExtensionLogStore.clear(extensionId)
                            toaster.show(context.getString(R.string.ex_ext_logs_cleared))
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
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
                        edits.syncWorkspaceWithSaved(upgraded)
                        codeError = null
                        codeConflict = false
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
        title = if (isLibrary) "删除公共库" else stringResource(R.string.ex_ext_delete_title),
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
        destructive = true,
    ) {
        if (isLibrary && deleteDependents.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "以下 ${deleteDependents.size} 个扩展脚本当前锁定了公共库「${manifest.name}」（@lib/${manifest.id}）：",
                )
                deleteDependents.forEach { dep ->
                    Text(
                        text = "• ${dep.manifest.name}（${dep.manifest.id}）",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                Text(
                    text = "删除源库不会破坏这些脚本中已锁定的快照，但它们之后将无法再从此源库检查或升级。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (isLibrary) {
            Text("确定要删除公共库「${manifest.name}」（@lib/${manifest.id}）吗？此操作无法撤销。")
        } else {
            Text(
                text = stringResource(R.string.ex_ext_delete_detail_confirm, manifest.name),
            )
        }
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
        destructive = true,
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
            hasUnsavedBasicInfo = edits.hasUnsavedBasicInfo,
            hasUnsavedCode = edits.hasUnsavedWorkspace,
            controller = exportController,
            onDismiss = { showExportSheet = false },
        )
    }

    pendingUrlUpdate?.let { (baseline, preview) ->
        val reviewSummary = remember(baseline, preview) {
            buildExtensionReviewSummary(preview = preview, current = baseline)
        }
        ExtensionImportReviewSheet(
            summary = reviewSummary,
            busy = effectiveBusy,
            errorMessage = urlUpdateReviewError,
            onDismiss = {
                if (!effectiveBusy) {
                    pendingUrlUpdate = null
                    urlUpdateReviewError = null
                }
            },
            onConfirm = { confirmedDigest ->
                if (effectiveBusy) return@ExtensionImportReviewSheet
                isBusy = true
                urlUpdateReviewError = null
                scope.launch {
                    try {
                        val updated = repository.updateReviewed(
                            id = baseline.manifest.id,
                            expectedRevision = baseline.revision,
                            preview = preview,
                            confirmedDigest = confirmedDigest,
                        )
                        if (!edits.hasUnsavedWorkspace) {
                            edits.syncWorkspaceWithSaved(updated)
                        }
                        if (!edits.hasUnsavedBasicInfo) {
                            val synced = BasicInfoDraft.fromManifest(updated.manifest)
                            draftBasicInfo = synced
                            baselineBasicInfo = synced
                        }
                        pendingUrlUpdate = null
                        urlUpdateReviewError = null
                        toaster.show(context.getString(R.string.ex_ext_updated))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        urlUpdateReviewError = e.message ?: context.getString(R.string.ex_ext_unknown_error)
                    } finally {
                        isBusy = false
                    }
                }
            },
        )
    }

    if (showLibrariesQuickSheet && !isLibrary) {
        HostLibrariesQuickSheet(
            host = extension,
            libraryStates = lockedLibraryStates,
            busy = effectiveBusy,
            onSwitchToEsmHint = openCodeTab,
            onRequestAddLibrary = { showLibraryPicker = true },
            onRequestUpgradeLibrary = { state -> openLibraryReview(state.id, state.locked) },
            onRequestInspectSnapshot = { locked -> inspectLockedLibrary = locked },
            onRequestRemoveLibrary = { state -> removeLibraryTarget = state },
            onDismiss = { showLibrariesQuickSheet = false },
        )
    }

    if (showLibraryPicker && !isLibrary) {
        LibraryPickerSheet(
            installedLibraries = installedLibraries,
            alreadyLockedIds = extension.lockedLibraries.keys,
            busy = effectiveBusy,
            onSelect = { lib ->
                showLibraryPicker = false
                openLibraryReview(lib.manifest.id, null)
            },
            onDismiss = { showLibraryPicker = false },
        )
    }

    pendingLibraryLock?.let { (hostSnapshot, review) ->
        LibraryLockReviewSheet(
            host = hostSnapshot,
            review = review,
            busy = effectiveBusy,
            errorMessage = libraryLockError,
            onDismiss = {
                if (!effectiveBusy) {
                    pendingLibraryLock = null
                    libraryLockError = null
                }
            },
            onConfirm = { reviewedDigest ->
                if (effectiveBusy) return@LibraryLockReviewSheet
                isBusy = true
                libraryLockError = null
                scope.launch {
                    try {
                        val updated = repository.mutateProject(
                            id = hostSnapshot.manifest.id,
                            expectedRevision = hostSnapshot.revision,
                        ) {
                            lockLibrary(review.libraryId, reviewedDigest)
                        }
                        if (workspaceBaselineRevision == hostSnapshot.revision) {
                            workspaceBaselineRevision = updated.revision
                        }
                        pendingLibraryLock = null
                        libraryLockError = null
                        toaster.show(
                            if (review.isUpgrade) {
                                "已升级公共库 @lib/${review.libraryId} 至 v${review.newVersion}"
                            } else {
                                "已锁定公共库 @lib/${review.libraryId}（v${review.newVersion}）"
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        libraryLockError = e.message ?: "锁定公共库失败"
                    } finally {
                        isBusy = false
                    }
                }
            },
        )
    }

    inspectLockedLibrary?.let { locked ->
        LibrarySnapshotInspectorSheet(
            locked = locked,
            onDismiss = { inspectLockedLibrary = null },
        )
    }

    pendingPermissionSave?.let { pending ->
        RikkaConfirmDialog(
            show = true,
            title = "确认新增权限",
            confirmText = "确认授权并保存",
            dismissText = stringResource(R.string.ex_ext_cancel),
            onConfirm = {
                pendingPermissionSave = null
                if (effectiveBusy) return@RikkaConfirmDialog
                scope.launch {
                    isBusy = true
                    try {
                        val updated = repository.mutateProject(
                            id = manifest.id,
                            expectedRevision = pending.expectedRevision,
                            confirmedPermissions = pending.updatedManifest.permissions,
                            confirmedCapabilities = pending.updatedManifest.capabilities,
                        ) {
                            this.manifest = pending.updatedManifest
                        }
                        if (workspaceBaselineRevision == pending.expectedRevision) {
                            workspaceBaselineRevision = updated.revision
                        }
                        val synced = BasicInfoDraft.fromManifest(updated.manifest)
                        draftBasicInfo = synced
                        baselineBasicInfo = synced
                        basicInfoError = null
                        toaster.show(context.getString(R.string.ex_ext_basic_info_saved))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: ExtensionRevisionMismatch) {
                        basicInfoError = context.getString(R.string.ex_ext_basic_info_conflict)
                    } catch (error: Exception) {
                        basicInfoError = error.message ?: context.getString(R.string.ex_ext_save_failed)
                    } finally {
                        isBusy = false
                    }
                }
            },
            onDismiss = { pendingPermissionSave = null },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("本次保存将为扩展「${manifest.name}」授予以下新增权限：")
                if (pending.addedDomains.isNotEmpty()) {
                    Text(
                        text = "• 允许访问网络域名：${pending.addedDomains.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                if (pending.addedImageDomains.isNotEmpty()) {
                    Text(
                        text = "• 可信图片域名：${pending.addedImageDomains.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                if (pending.addedBackgroundHttp) {
                    Text(
                        text = "• 回复后后台联网：允许每轮回复结束后自动请求白名单域名（最多 2 次）",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    removeLibraryTarget?.let { target ->
        RikkaConfirmDialog(
            show = true,
            title = "移除公共库依赖",
            confirmText = "移除",
            dismissText = stringResource(R.string.ex_ext_cancel),
            destructive = true,
            onConfirm = {
                removeLibraryTarget = null
                if (effectiveBusy) return@RikkaConfirmDialog
                scope.launch {
                    isBusy = true
                    try {
                        val current = repository.project(manifest.id)
                        val updated = repository.mutateProject(
                            id = current.manifest.id,
                            expectedRevision = current.revision,
                        ) {
                            removeLibrary(target.id)
                        }
                        if (workspaceBaselineRevision == current.revision) {
                            workspaceBaselineRevision = updated.revision
                        }
                        toaster.show("已移除依赖 @lib/${target.id}")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val detail = e.message?.takeIf { it.isNotBlank() }
                        toaster.show(
                            if (detail != null) {
                                "移除失败（请先移除代码中的 @lib/${target.id} 引用并保存）：$detail"
                            } else {
                                "移除失败，请先移除代码中的 @lib/${target.id} 引用并保存"
                            },
                        )
                    } finally {
                        isBusy = false
                    }
                }
            },
            onDismiss = { removeLibraryTarget = null },
        ) {
            Text(
                "确定要移除对「${target.locked.manifest.name}」（@lib/${target.id}）的锁定依赖吗？若代码中仍有对应 import 语句，请先在「代码」页修改并保存后再移除。",
            )
        }
    }
}

@Composable
private fun ExtensionBasicInfoTab(
    extension: InstalledExtension,
    draft: BasicInfoDraft,
    savedDraft: BasicInfoDraft,
    workspaceDraft: ProjectWorkspaceDraft,
    lockedLibraryStates: List<LockedLibraryItemState>,
    libraryDependents: List<InstalledExtension>,
    errorMessage: String?,
    busy: Boolean,
    onDraftChange: (BasicInfoDraft) -> Unit,
    onRestore: () -> Unit,
    onSave: () -> Unit,
    onOpenCodeTab: () -> Unit,
    onCopyLibraryImport: () -> Unit,
    onRequestAddLibrary: () -> Unit,
    onRequestUpgradeLibrary: (LockedLibraryItemState) -> Unit,
    onRequestInspectSnapshot: (LockedLibrary) -> Unit,
    onRequestRemoveLibrary: (LockedLibraryItemState) -> Unit,
    onUpgradeSample: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = extension.manifest
    val isLibrary = manifest.kind == ExtensionKind.LIBRARY
    val isDirty = draft != savedDraft
    val canUpgradeSample = !isLibrary && manifest.id == SampleRpgExtension.manifest.id &&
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
                        shape = MaterialTheme.shapes.medium,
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
                        shape = MaterialTheme.shapes.medium,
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
                            shape = MaterialTheme.shapes.medium,
                        )

                        OutlinedTextField(
                            value = draft.author,
                            onValueChange = { onDraftChange(draft.copy(author = it)) },
                            enabled = !busy,
                            modifier = Modifier.weight(0.58f),
                            label = { Text(stringResource(R.string.ex_ext_author)) },
                            placeholder = { Text(stringResource(R.string.ex_ext_optional)) },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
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
                    trailingContent = if (!isLibrary && !extension.enabled) {
                        { ExtensionDisabledBadge() }
                    } else null,
                )

                item(
                    onClick = if (!busy) onOpenCodeTab else null,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Folder01,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                    headlineContent = { Text("项目结构与运行模式") },
                    supportingContent = {
                        val modeLabel = if (workspaceDraft.moduleMode == ExtensionModuleMode.ESM) {
                            "ESM 多文件模块"
                        } else {
                            "Classic 单文件"
                        }
                        val dirPart = if (workspaceDraft.directories.isNotEmpty()) {
                            " · ${workspaceDraft.directories.size} 个空目录"
                        } else ""
                        Text("$modeLabel · 入口 ${workspaceDraft.entry} · ${workspaceDraft.files.size} 个文件$dirPart")
                    },
                )
            }
        }

        if (isLibrary) {
            item(key = "library_usage_card") {
                CardGroup(title = { Text("公共库导入方式") }) {
                    item(
                        onClick = if (!busy) onCopyLibraryImport else null,
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Package,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = {
                            Text(
                                text = "@lib/${manifest.id}",
                                fontFamily = FontFamily.Monospace,
                            )
                        },
                        supportingContent = {
                            Text("公共库无独立权限、无钩子且不能单独启用。点击复制导入语句；修改源库不会替换宿主已有快照。")
                        },
                        trailingContent = {
                            Icon(
                                imageVector = HugeIcons.Copy01,
                                contentDescription = "复制导入语句",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        } else {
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
                val parsedDomains = remember(draft.allowedDomainsText) {
                    parseAllowedDomains(draft.allowedDomainsText)
                }
                val invalidDomain = remember(parsedDomains) {
                    parsedDomains.firstOrNull { !isValidAllowedDomain(it) }
                }
                val parsedImageDomains = remember(draft.allowedImageDomainsText) {
                    parseAllowedDomains(draft.allowedImageDomainsText)
                }
                val invalidImageDomain = remember(parsedImageDomains) {
                    parsedImageDomains.firstOrNull { !isValidAllowedImageDomain(it) }
                }
                val hasAllowedDomains = parsedDomains.isNotEmpty()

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
                            isError = invalidDomain != null,
                            supportingText = invalidDomain?.let { bad ->
                                { Text(stringResource(R.string.ex_ext_domain_invalid, bad)) }
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            shape = MaterialTheme.shapes.medium,
                        )
                    }

                    formItem(
                        headlineContent = { Text("可信图片域名") },
                        supportingContent = {
                            Text("例如 cdn.example.com, *.hdslb.com；支持精确域名或 *. 通配子域，允许渲染 KV 中命中域名的外链图片")
                        },
                    ) {
                        OutlinedTextField(
                            value = draft.allowedImageDomainsText,
                            onValueChange = { onDraftChange(draft.copy(allowedImageDomainsText = it)) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("cdn.example.com, *.hdslb.com") },
                            minLines = 1,
                            maxLines = 3,
                            isError = invalidImageDomain != null,
                            supportingText = invalidImageDomain?.let { bad ->
                                { Text("无效图片域名「$bad」（仅支持小写公网域名或 *.example.com）") }
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            shape = MaterialTheme.shapes.medium,
                        )
                    }

                    switchItem(
                        checked = draft.allowBackgroundHttp,
                        onCheckedChange = { onDraftChange(draft.copy(allowBackgroundHttp = it)) },
                        enabled = !busy && (hasAllowedDomains || draft.allowBackgroundHttp),
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.GlobalRefresh,
                                containerColor = if (draft.allowBackgroundHttp) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (draft.allowBackgroundHttp) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text("回复后后台联网（onAfterResponse HTTP）") },
                        supportingContent = {
                            when {
                                draft.allowBackgroundHttp && !hasAllowedDomains -> Text(
                                    text = "已开启，但上方未配置允许访问的网络域名，后台请求不会生效",
                                    color = MaterialTheme.colorScheme.error,
                                )
                                !hasAllowedDomains -> Text(
                                    text = "允许扩展在每轮回复结束后自动请求上方白名单域名，每轮最多 2 次；请先配置允许访问的网络域名",
                                )
                                else -> Text(
                                    text = "允许扩展在每轮回复结束后自动请求上方白名单域名，每轮最多 2 次；需同时配置允许访问的网络域名",
                                )
                            }
                        },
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
                                        MaterialTheme.semanticColors.warning.foreground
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
                                MaterialTheme.semanticColors.warning.foreground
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

        if (isLibrary) {
            item(key = "library_dependents_group") {
                LibraryDependentsCardGroup(
                    library = extension,
                    dependents = libraryDependents,
                )
            }
        } else {
            item(key = "host_libraries_group") {
                HostLockedLibrariesCardGroup(
                    host = extension,
                    libraryStates = lockedLibraryStates,
                    busy = busy,
                    onSwitchToEsmHint = onOpenCodeTab,
                    onRequestAddLibrary = onRequestAddLibrary,
                    onRequestUpgradeLibrary = onRequestUpgradeLibrary,
                    onRequestInspectSnapshot = onRequestInspectSnapshot,
                    onRequestRemoveLibrary = onRequestRemoveLibrary,
                )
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
                    val colors = MaterialTheme.semanticColors
                    val levelColor = if (isError) colors.error else colors.info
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
                                    color = levelColor.container,
                                    contentColor = levelColor.foreground,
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
                                        levelColor.foreground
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
        appendLine("类型：${manifest.kind.name.lowercase()}")
        appendLine("模块模式：${manifest.moduleMode.name.lowercase()}")
        appendLine("入口：${manifest.entry}")
        appendLine("名称：${redactDebugCredentials(manifest.name).take(200)}")
        appendLine("版本：${redactDebugCredentials(manifest.version).take(100)}")
        appendLine("能力：${manifest.capabilities.joinToString()}")
        appendLine("KV 权限：${manifest.permissions.kv}")
        appendLine("HTTP 允许域名（最多 10 项）：${manifest.permissions.allowedDomains.take(10).joinToString()}")
        appendLine("可信图片域名（最多 10 项）：${manifest.permissions.allowedImageDomains.take(10).joinToString()}")
        appendLine("回复后后台联网：${manifest.permissions.allowBackgroundHttp}")
        if (extension.lockedLibraries.isNotEmpty()) {
            appendLine("已锁定公共库：")
            for ((id, lock) in extension.lockedLibraries.toSortedMap()) {
                appendLine("- @lib/$id v${lock.version} (${shortDigest(lock.digest)})")
            }
        }
        appendLine()
        val filePaths = extension.fileTree().filter { !it.isDirectory }.map { it.path }
        appendLine("## 当前已保存的项目文件（共 ${filePaths.size} 个）")
        for (path in filePaths) {
            appendLine("### $path")
            appendLine(redactDebugCredentials(extension.readFile(path).orEmpty()))
            appendLine()
        }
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
