package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.GlobalRefresh
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import java.io.ByteArrayOutputStream
import java.io.IOException

private val importMimeTypes = arrayOf(
    "application/zip",
    "application/javascript",
    "text/javascript",
    "text/plain",
    "*/*",
)

private val createCapabilityChoices = listOf(
    ExtensionCapability.RENDER to R.string.ex_ext_render_cards,
    ExtensionCapability.COMMANDS to R.string.ex_ext_slash_commands,
    ExtensionCapability.CARD_ACTIONS to R.string.ex_ext_card_actions,
    ExtensionCapability.AFTER_RESPONSE to R.string.ex_ext_after_response,
    ExtensionCapability.PROMPT to R.string.ex_ext_dynamic_prompts,
    ExtensionCapability.TOOLS to R.string.ex_ext_ai_tools,
)

@Composable
fun ScriptExtensionsPage() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val repository = remember(context) { ExtensionRepository.forContext(context) }
    val extensions by repository.extensionsFlow.collectAsStateWithLifecycle()
    var isBusy by remember { mutableStateOf(false) }
    var addMenuExpanded by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var createInitialKind by remember { mutableStateOf(ExtensionKind.SCRIPT) }
    var showUrlImportSheet by remember { mutableStateOf(false) }
    var createSessionId by remember { mutableIntStateOf(0) }
    var showUpgradeDialog by remember { mutableStateOf(false) }
    var pendingFileImport by remember { mutableStateOf<InstalledExtension?>(null) }
    var fileImportReviewError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(repository) {
        try {
            repository.listInstalled()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        if (isBusy) return@rememberLauncherForActivityResult
        scope.launch {
            isBusy = true
            try {
                val (displayName, bytes) = withContext(Dispatchers.IO) {
                    readExtensionDocument(context, uri)
                }
                val preview = repository.previewImport(displayName, bytes)
                pendingFileImport = preview
                fileImportReviewError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toaster.show(context.getString(R.string.ex_ext_import_failed, e.message ?: context.getString(R.string.ex_ext_invalid_file)))
            } finally {
                isBusy = false
            }
        }
    }

    val launchImport = {
        if (!isBusy) {
            importLauncher.launch(importMimeTypes)
        }
    }

    val openCreate = { kind: ExtensionKind ->
        if (!isBusy) {
            createInitialKind = kind
            createSessionId++
            showCreateDialog = true
        }
    }

    val dismissCreate = {
        createSessionId++
        showCreateDialog = false
    }

    val upgradeSample = {
        if (!isBusy) {
            scope.launch {
                isBusy = true
                try {
                    val upgraded = repository.refreshSampleExtension()
                    toaster.show(context.getString(R.string.ex_ext_upgraded, upgraded.manifest.name, upgraded.manifest.version))
                } catch (e: Exception) {
                    toaster.show(context.getString(R.string.ex_ext_sample_upgrade_failed, e.message ?: context.getString(R.string.ex_ext_unknown_error)))
                } finally {
                    isBusy = false
                }
            }
        }
    }

    val openUrlImport = {
        if (!isBusy) {
            showUrlImportSheet = true
        }
    }

    LaunchedEffect(isBusy) {
        if (isBusy) {
            addMenuExpanded = false
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_ext_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    Box {
                        IconButton(
                            onClick = { addMenuExpanded = true },
                            enabled = !isBusy,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Add01,
                                contentDescription = stringResource(R.string.ex_ext_add),
                            )
                        }
                        AddExtensionMenu(
                            expanded = addMenuExpanded,
                            enabled = !isBusy,
                            onDismiss = { addMenuExpanded = false },
                            onCreateScript = { openCreate(ExtensionKind.SCRIPT) },
                            onCreateLibrary = { openCreate(ExtensionKind.LIBRARY) },
                            onImportFile = launchImport,
                            onImportLink = openUrlImport,
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        if (extensions.isEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = innerPadding + PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            ) {
                item(key = "empty_state") {
                    Box(
                        modifier = Modifier.fillParentMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ScriptExtensionsEmptyState(
                            enabled = !isBusy,
                            onCreateScript = { openCreate(ExtensionKind.SCRIPT) },
                            onCreateLibrary = { openCreate(ExtensionKind.LIBRARY) },
                            onImportFile = launchImport,
                            onImportLink = openUrlImport,
                        )
                    }
                }
            }
        } else {
            val scripts = remember(extensions) {
                extensions.filter { it.manifest.kind == ExtensionKind.SCRIPT }
            }
            val libraries = remember(extensions) {
                extensions.filter { it.manifest.kind == ExtensionKind.LIBRARY }
            }
            val dependentCounts = remember(scripts, libraries) {
                libraries.associate { lib ->
                    lib.manifest.id to scripts.count { lib.manifest.id in it.lockedLibraries }
                }
            }
            val installedSample = remember(scripts) {
                scripts.firstOrNull { it.manifest.id == SampleRpgExtension.manifest.id }
            }
            val canUpgradeSample = installedSample != null &&
                installedSample.manifest.version != SampleRpgExtension.manifest.version
            val enabledCount = remember(scripts) {
                scripts.count { it.enabled }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = innerPadding + PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (canUpgradeSample) {
                    item(key = "sample_upgrade_banner") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.12f),
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Sparkles,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.ex_ext_sample_update_available),
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                    )
                                    Text(
                                        text = stringResource(R.string.ex_ext_version_change, installedSample.manifest.version, SampleRpgExtension.manifest.version),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
                                Button(
                                    onClick = { showUpgradeDialog = true },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.ex_ext_update_to, SampleRpgExtension.manifest.version),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                if (scripts.isNotEmpty()) {
                    item(key = "installed_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.ex_ext_installed),
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.ex_ext_enabled_count, enabledCount, scripts.size),
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    itemsIndexed(
                        items = scripts,
                        key = { _, ext -> "ext:${ext.manifest.id}" },
                    ) { index, extension ->
                        InstalledExtensionCard(
                            extension = extension,
                            index = index,
                            count = scripts.size,
                            busy = isBusy,
                            modifier = Modifier.animateItem(),
                            onOpenDetail = {
                                navController.navigate(Screen.ScriptExtensionDetail(extension.manifest.id))
                            },
                            onToggleEnabled = { enabled ->
                                scope.launch {
                                    try {
                                        repository.setEnabled(extension.manifest.id, enabled)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (error: Exception) {
                                        toaster.show(context.getString(R.string.ex_ext_status_update_failed, error.message ?: context.getString(R.string.ex_ext_unknown_error)))
                                    }
                                }
                            },
                        )
                    }
                }

                if (libraries.isNotEmpty()) {
                    item(key = "libraries_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 4.dp,
                                    end = 4.dp,
                                    top = if (scripts.isNotEmpty()) 18.dp else 8.dp,
                                    bottom = 6.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "公共库",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "${libraries.size} 个 · 供脚本通过 @lib 引用",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    itemsIndexed(
                        items = libraries,
                        key = { _, lib -> "lib:${lib.manifest.id}" },
                    ) { index, library ->
                        InstalledLibraryCard(
                            library = library,
                            dependentCount = dependentCounts[library.manifest.id] ?: 0,
                            index = index,
                            count = libraries.size,
                            busy = isBusy,
                            modifier = Modifier.animateItem(),
                            onOpenDetail = {
                                navController.navigate(Screen.ScriptExtensionDetail(library.manifest.id))
                            },
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        val existingIds = remember(extensions) {
            extensions.mapTo(mutableSetOf()) { it.manifest.id }
        }
        key(createSessionId) {
            val activeSessionId = createSessionId
            CreateExtensionDialog(
                initialKind = createInitialKind,
                existingIds = existingIds,
                busy = isBusy,
                onDismiss = dismissCreate,
                onCreate = { spec, onError ->
                    if (isBusy) return@CreateExtensionDialog
                    isBusy = true
                    scope.launch {
                        try {
                            val created = repository.createProject(spec.manifest, spec.entrySource) {
                                for ((path, content) in spec.extraFiles) {
                                    createFile(path, content)
                                }
                                for (dir in spec.extraDirectories) {
                                    createDirectory(dir)
                                }
                            }
                            toaster.show(
                                if (created.manifest.kind == ExtensionKind.LIBRARY) {
                                    "已创建公共库「${created.manifest.name}」"
                                } else {
                                    context.getString(R.string.ex_ext_created, created.manifest.name)
                                },
                            )
                            if (showCreateDialog && createSessionId == activeSessionId) {
                                dismissCreate()
                                navController.navigate(Screen.ScriptExtensionDetail(created.manifest.id))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (error: Exception) {
                            val message = error.message ?: context.getString(R.string.ex_ext_create_failed)
                            if (showCreateDialog && createSessionId == activeSessionId) {
                                onError(message)
                            } else {
                                toaster.show(message)
                            }
                        } finally {
                            isBusy = false
                        }
                    }
                },
            )
        }
    }

    val filePreview = pendingFileImport
    if (filePreview != null) {
        val summary = remember(filePreview) { buildExtensionReviewSummary(filePreview) }
        val duplicate = remember(extensions, filePreview.manifest.id) {
            extensions.firstOrNull { it.manifest.id == filePreview.manifest.id }
        }
        ExtensionImportReviewSheet(
            summary = summary,
            duplicateExisting = duplicate,
            busy = isBusy,
            errorMessage = fileImportReviewError,
            onDismiss = {
                if (!isBusy) {
                    pendingFileImport = null
                    fileImportReviewError = null
                }
            },
            onConfirm = { confirmedDigest ->
                if (isBusy) return@ExtensionImportReviewSheet
                isBusy = true
                fileImportReviewError = null
                scope.launch {
                    try {
                        val installed = repository.installReviewed(filePreview, confirmedDigest)
                        pendingFileImport = null
                        fileImportReviewError = null
                        toaster.show(
                            when {
                                installed.manifest.kind == ExtensionKind.LIBRARY ->
                                    "已导入公共库「${installed.manifest.name}」"
                                installed.enabled ->
                                    context.getString(R.string.ex_ext_imported, installed.manifest.name)
                                else ->
                                    context.getString(R.string.ex_ext_imported_disabled, installed.manifest.name)
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        fileImportReviewError = e.message ?: context.getString(R.string.ex_ext_invalid_file)
                    } finally {
                        isBusy = false
                    }
                }
            },
        )
    }

    ExtensionUrlImportSheet(
        show = showUrlImportSheet,
        onDismiss = { showUrlImportSheet = false },
    )

    ConfirmSampleExtensionUpgrade(
        show = showUpgradeDialog,
        onConfirm = {
            showUpgradeDialog = false
            upgradeSample()
        },
        onDismiss = { showUpgradeDialog = false },
    )
}

@Composable
private fun AddExtensionMenu(
    expanded: Boolean,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onCreateScript: () -> Unit,
    onCreateLibrary: () -> Unit,
    onImportFile: () -> Unit,
    onImportLink: () -> Unit,
) {
    DropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 1)) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ex_ext_new_script)) },
                leadingIcon = { Icon(HugeIcons.Add01, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 0, count = 4).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onCreateScript()
                },
            )
            DropdownMenuItem(
                text = { Text("新建公共库") },
                leadingIcon = { Icon(HugeIcons.Package, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 1, count = 4).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onCreateLibrary()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ex_ext_import_file)) },
                leadingIcon = { Icon(HugeIcons.FileImport, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 2, count = 4).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onImportFile()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ex_ext_import_link)) },
                leadingIcon = { Icon(HugeIcons.Link01, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 3, count = 4).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onImportLink()
                },
            )
        }
    }
}

@Composable
internal fun ConfirmSampleExtensionUpgrade(show: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    RikkaConfirmDialog(
        show = show,
        title = stringResource(R.string.ex_ext_update_sample),
        confirmText = stringResource(R.string.ex_ext_update),
        dismissText = stringResource(R.string.ex_ext_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        destructive = true,
    ) {
        Text(stringResource(R.string.ex_ext_update_sample_confirm, SampleRpgExtension.manifest.version))
    }
}

@Composable
private fun ScriptExtensionsEmptyState(
    enabled: Boolean,
    onCreateScript: () -> Unit,
    onCreateLibrary: () -> Unit,
    onImportFile: () -> Unit,
    onImportLink: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!enabled) {
            menuExpanded = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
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
                text = stringResource(R.string.ex_ext_empty),
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.ex_ext_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        Box {
            Button(
                onClick = { menuExpanded = true },
                enabled = enabled,
            ) {
                Icon(
                    imageVector = HugeIcons.Add01,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ex_ext_add))
            }

            AddExtensionMenu(
                expanded = menuExpanded,
                enabled = enabled,
                onDismiss = { menuExpanded = false },
                onCreateScript = onCreateScript,
                onCreateLibrary = onCreateLibrary,
                onImportFile = onImportFile,
                onImportLink = onImportLink,
            )
        }
    }
}

@Composable
private fun InstalledLibraryCard(
    library: InstalledExtension,
    dependentCount: Int,
    index: Int,
    count: Int,
    busy: Boolean,
    onOpenDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = library.manifest
    Surface(
        onClick = onOpenDetail,
        enabled = !busy,
        modifier = modifier.fillMaxWidth(),
        shape = cardGroupItemShape(index = index, count = count),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CardGroupIcon(
                    icon = HugeIcons.Package,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = manifest.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = "v${manifest.version}",
                            modifier = Modifier.widthIn(max = 80.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Text(
                        text = manifest.description.ifBlank { "@lib/${manifest.id}" },
                        style = if (manifest.description.isNotBlank()) {
                            MaterialTheme.typography.bodySmall
                        } else {
                            MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = "公共库",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 54.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReviewTagPill("@lib/${manifest.id}", monospace = true)
                if (library.files.isNotEmpty()) {
                    ReviewTagPill("${library.files.size + 1} 个文件")
                }
                if (dependentCount > 0) {
                    ReviewTagPill("被 $dependentCount 个脚本使用")
                }
            }
        }
    }
}

@Composable
private fun InstalledExtensionCard(
    extension: InstalledExtension,
    index: Int,
    count: Int,
    busy: Boolean,
    onOpenDetail: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = extension.manifest
    val contentAlpha by animateFloatAsState(
        targetValue = if (extension.enabled) 1f else 0.62f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    val allowedDomains = manifest.permissions.allowedDomains
    val allowedImageDomains = manifest.permissions.allowedImageDomains
    val allowBackgroundHttp = manifest.permissions.allowBackgroundHttp
    val hasPermissions = manifest.permissions.kv ||
        allowedDomains.isNotEmpty() ||
        allowedImageDomains.isNotEmpty() ||
        allowBackgroundHttp
    val hasProjectMeta = manifest.moduleMode == ExtensionModuleMode.ESM ||
        extension.files.isNotEmpty() || extension.lockedLibraries.isNotEmpty()

    Surface(
        onClick = onOpenDetail,
        enabled = !busy,
        modifier = modifier.fillMaxWidth(),
        shape = cardGroupItemShape(index = index, count = count),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CardGroupIcon(
                    icon = HugeIcons.Code,
                    containerColor = if (extension.enabled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (extension.enabled) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(contentAlpha),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = manifest.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = "v${manifest.version}",
                            modifier = Modifier.widthIn(max = 80.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (manifest.description.isNotBlank()) {
                        Text(
                            text = manifest.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Switch(
                    checked = extension.enabled,
                    onCheckedChange = onToggleEnabled,
                    enabled = !busy,
                )
            }

            if (hasPermissions || hasProjectMeta) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 54.dp)
                        .alpha(contentAlpha),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (manifest.moduleMode == ExtensionModuleMode.ESM) {
                        ReviewTagPill("ESM")
                    }
                    if (extension.files.isNotEmpty()) {
                        ReviewTagPill("${extension.files.size + 1} 个文件")
                    }
                    if (extension.lockedLibraries.isNotEmpty()) {
                        ReviewTagPill("${extension.lockedLibraries.size} 个公共库")
                    }
                    if (manifest.permissions.kv) {
                        ExtensionPermissionPill(
                            icon = HugeIcons.Database02,
                            text = stringResource(R.string.ex_ext_kv_storage),
                            isNetwork = false,
                        )
                    }
                    if (allowedDomains.isNotEmpty()) {
                        val domainSummary = if (allowedDomains.size == 1) {
                            allowedDomains.first()
                        } else {
                            "${allowedDomains.first()} +${allowedDomains.size - 1}"
                        }
                        ExtensionPermissionPill(
                            icon = HugeIcons.Internet,
                            text = stringResource(R.string.ex_ext_network_domain, domainSummary),
                            isNetwork = true,
                        )
                    }
                    if (allowedImageDomains.isNotEmpty()) {
                        val imageSummary = if (allowedImageDomains.size == 1) {
                            allowedImageDomains.first()
                        } else {
                            "${allowedImageDomains.first()} +${allowedImageDomains.size - 1}"
                        }
                        ExtensionPermissionPill(
                            icon = HugeIcons.Image02,
                            text = "图片：$imageSummary",
                            isNetwork = false,
                        )
                    }
                    if (allowBackgroundHttp) {
                        ExtensionPermissionPill(
                            icon = HugeIcons.GlobalRefresh,
                            text = "后台联网",
                            isNetwork = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateExtensionDialog(
    initialKind: ExtensionKind,
    existingIds: Set<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (StarterProjectSpec, onError: (String) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    var kind by remember { mutableStateOf(initialKind) }
    var moduleMode by remember {
        mutableStateOf(
            if (initialKind == ExtensionKind.LIBRARY) ExtensionModuleMode.ESM else ExtensionModuleMode.CLASSIC,
        )
    }
    var includeSampleFiles by remember { mutableStateOf(true) }
    var rawId by remember { mutableStateOf("") }
    var rawName by remember { mutableStateOf("") }
    var rawDescription by remember { mutableStateOf("") }
    val initialCapabilities = remember { setOf(ExtensionCapability.COMMANDS) }
    var selectedCapabilities by remember { mutableStateOf(initialCapabilities) }
    var enableKv by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }
    var requestToken by remember { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

    val effectiveModuleMode = if (kind == ExtensionKind.LIBRARY) ExtensionModuleMode.ESM else moduleMode
    val trimmedId = rawId.trim()
    val trimmedName = rawName.trim()
    val isIdFormatValid = extensionIdPattern.matches(trimmedId)
    val isDuplicateId = trimmedId.isNotEmpty() && trimmedId in existingIds
    val showIdError = trimmedId.isNotEmpty() && (!isIdFormatValid || isDuplicateId)
    val canSubmit = !busy && isIdFormatValid && !isDuplicateId && trimmedName.isNotEmpty()

    val handleDismiss = {
        requestToken++
        onDismiss()
    }

    val handleConfirm = {
        if (canSubmit) {
            val token = ++requestToken
            submitError = null
            val spec = buildStarterProject(
                context = context,
                id = trimmedId,
                name = trimmedName,
                description = rawDescription.trim(),
                kind = kind,
                moduleMode = effectiveModuleMode,
                capabilities = if (kind == ExtensionKind.LIBRARY) emptySet() else selectedCapabilities,
                enableKv = kind == ExtensionKind.SCRIPT && enableKv,
                includeSampleFiles = effectiveModuleMode == ExtensionModuleMode.ESM && includeSampleFiles,
            )
            onCreate(spec) { error ->
                if (token == requestToken) {
                    submitError = error
                }
            }
        }
    }

    EditorSheet(
        page = 0,
        onDismiss = handleDismiss,
        dismissEnabled = !busy,
        hasUnsavedChanges = rawId.isNotEmpty() || rawName.isNotEmpty() || rawDescription.isNotEmpty() ||
            selectedCapabilities != initialCapabilities || enableKv || kind != initialKind,
    ) {
        EditorPage(
            title = if (kind == ExtensionKind.LIBRARY) "新建公共库" else stringResource(R.string.ex_ext_new_title),
            subtitle = if (kind == ExtensionKind.LIBRARY) {
                "创建可供多个 ESM 脚本锁定引用的工具库"
            } else {
                stringResource(R.string.ex_ext_new_title_hint)
            },
            onCancel = handleDismiss,
            cancelEnabled = !busy,
            onConfirm = handleConfirm,
            confirmEnabled = canSubmit,
            confirmText = stringResource(R.string.ex_ext_create_edit),
            cancelText = stringResource(R.string.ex_ext_cancel),
            scrollState = scrollState,
        ) {
            ConnectedChoiceButtons(
                options = ExtensionKind.entries,
                selected = kind,
                enabled = !busy,
                onSelect = { selected ->
                    kind = selected
                    if (selected == ExtensionKind.LIBRARY) {
                        moduleMode = ExtensionModuleMode.ESM
                    }
                    if (submitError != null) submitError = null
                },
            ) { itemKind, selected ->
                ConnectedChoiceLabel(
                    text = if (itemKind == ExtensionKind.LIBRARY) "公共库" else "扩展脚本",
                    selected = selected,
                    icon = if (itemKind == ExtensionKind.LIBRARY) HugeIcons.Package else HugeIcons.Code,
                )
            }

            if (kind == ExtensionKind.SCRIPT) {
                CardGroup(title = { Text("项目模式") }) {
                    formItem {
                        ConnectedChoiceButtons(
                            options = ExtensionModuleMode.entries,
                            selected = moduleMode,
                            enabled = !busy,
                            onSelect = {
                                moduleMode = it
                                if (submitError != null) submitError = null
                            },
                            minHeight = 42.dp,
                        ) { mode, selected ->
                            ConnectedChoiceLabel(
                                text = if (mode == ExtensionModuleMode.ESM) "ESM 多文件模块" else "Classic 单文件",
                                selected = selected,
                            )
                        }
                        Text(
                            text = if (moduleMode == ExtensionModuleMode.ESM) {
                                "支持文件夹拆分、导入 JSON/CSS/HTML 与 @lib 公共库；入口函数需使用 export 导出。"
                            } else {
                                "轻量单文件模式，沿用原有 Classic 脚本语义，后续也可随时显式切换为 ESM。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (moduleMode == ExtensionModuleMode.ESM) {
                        switchItem(
                            checked = includeSampleFiles,
                            onCheckedChange = { includeSampleFiles = it },
                            enabled = !busy,
                            headlineContent = { Text("附带示例子模块") },
                            supportingContent = { Text("自动创建 src/helper.js 并在入口演示相对路径 import") },
                        )
                    }
                }
            } else {
                CardGroup(title = { Text("公共库说明") }) {
                    item(
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Package,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = { Text("无权限、无钩子的 ES 模块库") },
                        supportingContent = {
                            Text("不能独立启用或绑定给助手；宿主脚本锁定后通过 @lib/<库ID> 导入入口公开函数。")
                        },
                    )
                    switchItem(
                        checked = includeSampleFiles,
                        onCheckedChange = { includeSampleFiles = it },
                        enabled = !busy,
                        headlineContent = { Text("附带子模块目录示例") },
                        supportingContent = { Text("创建 main.js 与 src/format.js，演示库内部拆分与入口再导出") },
                    )
                }
            }

            CardGroup(title = { Text(stringResource(R.string.ex_ext_basic_info)) }) {
                formItem {
                    OutlinedTextField(
                        value = rawId,
                        onValueChange = {
                            rawId = it.lowercase()
                            if (submitError != null) submitError = null
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (kind == ExtensionKind.LIBRARY) "公共库 ID" else stringResource(R.string.ex_ext_id)) },
                        placeholder = {
                            Text(
                                if (kind == ExtensionKind.LIBRARY) "text-utils" else "my-helper",
                                fontFamily = FontFamily.Monospace,
                            )
                        },
                        singleLine = true,
                        isError = showIdError,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        supportingText = {
                            val hint = when {
                                isDuplicateId -> stringResource(R.string.ex_ext_id_duplicate)
                                showIdError -> stringResource(R.string.ex_ext_id_invalid)
                                kind == ExtensionKind.LIBRARY -> "宿主将通过 @lib/${trimmedId.ifEmpty { "库ID" }} 导入"
                                else -> stringResource(R.string.ex_ext_id_hint)
                            }
                            Text(hint)
                        },
                        shape = MaterialTheme.shapes.medium,
                    )

                    OutlinedTextField(
                        value = rawName,
                        onValueChange = {
                            rawName = it
                            if (submitError != null) submitError = null
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_display_name)) },
                        placeholder = {
                            Text(
                                if (kind == ExtensionKind.LIBRARY) "例如：文本格式化工具库" else stringResource(R.string.ex_ext_name_example),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        shape = MaterialTheme.shapes.medium,
                    )

                    OutlinedTextField(
                        value = rawDescription,
                        onValueChange = {
                            rawDescription = it
                            if (submitError != null) submitError = null
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_description_optional)) },
                        placeholder = { Text(stringResource(R.string.ex_ext_description_hint)) },
                        minLines = 2,
                        shape = MaterialTheme.shapes.medium,
                    )
                }
            }

            if (kind == ExtensionKind.SCRIPT) {
                CardGroup(title = { Text(stringResource(R.string.ex_ext_capabilities)) }) {
                    formItem {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            createCapabilityChoices.forEach { (capability, label) ->
                                val selected = capability in selectedCapabilities
                                FilterChip(
                                    selected = selected,
                                    enabled = !busy,
                                    onClick = {
                                        selectedCapabilities = if (selected) {
                                            selectedCapabilities - capability
                                        } else {
                                            selectedCapabilities + capability
                                        }
                                        if (submitError != null) submitError = null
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

                CardGroup(title = { Text(stringResource(R.string.ex_ext_permissions)) }) {
                    switchItem(
                        checked = enableKv,
                        onCheckedChange = {
                            enableKv = it
                            if (submitError != null) submitError = null
                        },
                        enabled = !busy,
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Database02,
                                containerColor = if (enableKv) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (enableKv) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_ext_kv_permission)) },
                        supportingContent = { Text(stringResource(R.string.ex_ext_kv_permission_hint)) },
                    )
                }
            }

            if (submitError != null) {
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
                            text = submitError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionPermissionPill(
    icon: ImageVector,
    text: String,
    isNetwork: Boolean,
) {
    val containerColor = if (isNetwork) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isNetwork) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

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
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun readExtensionDocument(context: Context, uri: Uri): Pair<String, ByteArray> {
    val resolver = context.contentResolver
    var displayName: String? = null
    var reportedSize: Long? = null

    resolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null,
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                displayName = cursor.getString(nameIdx)
            }
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                reportedSize = cursor.getLong(sizeIdx)
            }
        }
    }

    val rawName = displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "extension"
    val mimeType = resolver.getType(uri).orEmpty().lowercase()
    val isLikelyJs = rawName.endsWith(".js", ignoreCase = true) ||
        (!rawName.endsWith(".zip", ignoreCase = true) &&
            (mimeType == "application/javascript" || mimeType == "text/javascript"))
    val preLimit = if (isLikelyJs) MAX_ENTRY_BYTES else MAX_ARCHIVE_BYTES

    if (reportedSize != null && reportedSize > preLimit) {
        throw IllegalArgumentException(
            if (isLikelyJs) "单文件脚本超过 ${MAX_ENTRY_BYTES / 1024} KB 上限" else "扩展包超过容量上限",
        )
    }

    val bytes = resolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > preLimit) {
                throw IllegalArgumentException(
                    if (isLikelyJs) "单文件脚本超过 ${MAX_ENTRY_BYTES / 1024} KB 上限" else "扩展包超过容量上限",
                )
            }
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    } ?: throw IOException(context.getString(R.string.ex_ext_file_unreadable))

    val resolvedName = when {
        rawName.endsWith(".zip", ignoreCase = true) || rawName.endsWith(".js", ignoreCase = true) -> rawName
        mimeType == "application/zip" || mimeType == "application/x-zip-compressed" -> "$rawName.zip"
        mimeType == "application/javascript" || mimeType == "text/javascript" -> "$rawName.js"
        '.' !in rawName && bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte() -> "$rawName.zip"
        else -> rawName
    }

    val finalLimit = when {
        resolvedName.endsWith(".zip", ignoreCase = true) -> MAX_ARCHIVE_BYTES
        resolvedName.endsWith(".js", ignoreCase = true) -> MAX_ENTRY_BYTES
        else -> throw IllegalArgumentException("请选择 .js 或 .zip 扩展")
    }
    if (bytes.size > finalLimit) {
        throw IllegalArgumentException(
            if (resolvedName.endsWith(".js", ignoreCase = true)) {
                "单文件脚本超过 ${MAX_ENTRY_BYTES / 1024} KB 上限"
            } else {
                "扩展包超过容量上限"
            },
        )
    }

    return resolvedName to bytes
}
