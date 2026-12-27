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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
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

private const val MAX_IMPORT_FILE_BYTES = 2 * 1024 * 1024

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
    var showUrlImportSheet by remember { mutableStateOf(false) }
    var createSessionId by remember { mutableIntStateOf(0) }
    var showUpgradeDialog by remember { mutableStateOf(false) }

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
                val installed = repository.importFromBytes(displayName, bytes)
                toaster.show(
                    if (installed.enabled) context.getString(R.string.ex_ext_imported, installed.manifest.name)
                    else context.getString(R.string.ex_ext_imported_disabled, installed.manifest.name)
                )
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

    val openCreate = {
        if (!isBusy) {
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
                            onCreate = openCreate,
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
                            onCreate = openCreate,
                            onImportFile = launchImport,
                            onImportLink = openUrlImport,
                        )
                    }
                }
            }
        } else {
            val installedSample = remember(extensions) {
                extensions.firstOrNull { it.manifest.id == SampleRpgExtension.manifest.id }
            }
            val canUpgradeSample = installedSample != null &&
                installedSample.manifest.version != SampleRpgExtension.manifest.version
            val enabledCount = remember(extensions) {
                extensions.count { it.enabled }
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
                            text = stringResource(R.string.ex_ext_enabled_count, enabledCount, extensions.size),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                itemsIndexed(
                    items = extensions,
                    key = { _, ext -> "ext:${ext.manifest.id}" },
                ) { index, extension ->
                    InstalledExtensionCard(
                        extension = extension,
                        index = index,
                        count = extensions.size,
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
        }
    }

    if (showCreateDialog) {
        val existingIds = remember(extensions) {
            extensions.mapTo(mutableSetOf()) { it.manifest.id }
        }
        key(createSessionId) {
            val activeSessionId = createSessionId
            CreateExtensionDialog(
                existingIds = existingIds,
                busy = isBusy,
                onDismiss = dismissCreate,
                onCreate = { manifest, starterCode, onError ->
                    if (isBusy) return@CreateExtensionDialog
                    isBusy = true
                    scope.launch {
                        try {
                            val created = repository.createExtension(manifest, starterCode)
                            toaster.show(context.getString(R.string.ex_ext_created, created.manifest.name))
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
    onCreate: () -> Unit,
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
                shape = MenuDefaults.itemShape(index = 0, count = 3).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onCreate()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ex_ext_import_file)) },
                leadingIcon = { Icon(HugeIcons.FileImport, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 1, count = 3).shape,
                enabled = enabled,
                onClick = {
                    onDismiss()
                    onImportFile()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ex_ext_import_link)) },
                leadingIcon = { Icon(HugeIcons.Link01, contentDescription = null) },
                shape = MenuDefaults.itemShape(index = 2, count = 3).shape,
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
    onCreate: () -> Unit,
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
                onCreate = onCreate,
                onImportFile = onImportFile,
                onImportLink = onImportLink,
            )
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
    val hasPermissions = manifest.permissions.kv || allowedDomains.isNotEmpty()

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

            if (hasPermissions) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 54.dp)
                        .alpha(contentAlpha),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                }
            }
        }
    }
}

@Composable
private fun CreateExtensionDialog(
    existingIds: Set<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (ExtensionManifest, String, onError: (String) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    var rawId by remember { mutableStateOf("") }
    var rawName by remember { mutableStateOf("") }
    var rawDescription by remember { mutableStateOf("") }
    val initialCapabilities = remember { setOf(ExtensionCapability.COMMANDS) }
    var selectedCapabilities by remember { mutableStateOf(initialCapabilities) }
    var enableKv by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }
    var requestToken by remember { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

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
            val (manifest, starterCode) = buildStarterExtension(
                context = context,
                id = trimmedId,
                name = trimmedName,
                description = rawDescription.trim(),
                capabilities = selectedCapabilities,
                enableKv = enableKv,
            )
            onCreate(manifest, starterCode) { error ->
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
            selectedCapabilities != initialCapabilities || enableKv,
    ) {
        EditorPage(
            title = stringResource(R.string.ex_ext_new_title),
            subtitle = stringResource(R.string.ex_ext_new_title_hint),
            onCancel = handleDismiss,
            cancelEnabled = !busy,
            onConfirm = handleConfirm,
            confirmEnabled = canSubmit,
            confirmText = stringResource(R.string.ex_ext_create_edit),
            cancelText = stringResource(R.string.ex_ext_cancel),
            scrollState = scrollState,
        ) {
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
                        label = { Text(stringResource(R.string.ex_ext_id)) },
                        placeholder = { Text("my-helper", fontFamily = FontFamily.Monospace) },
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
                        placeholder = { Text(stringResource(R.string.ex_ext_name_example)) },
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

private fun buildStarterExtension(
    context: Context,
    id: String,
    name: String,
    description: String,
    capabilities: Set<ExtensionCapability>,
    enableKv: Boolean,
): Pair<ExtensionManifest, String> {
    val commands = if (ExtensionCapability.COMMANDS in capabilities) {
        listOf(
            ExtensionCommandSpec(
                name = "hello",
                description = context.getString(R.string.ex_ext_starter_command_description),
                usage = context.getString(R.string.ex_ext_starter_command_usage),
            )
        )
    } else {
        emptyList()
    }

    val tools = if (ExtensionCapability.TOOLS in capabilities) {
        listOf(
            ExtensionToolSpec(
                name = "echo_text",
                description = "Echo the input text back with extension metadata.",
                parameters = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string") })
                },
                required = listOf("text"),
            )
        )
    } else {
        emptyList()
    }

    val manifest = ExtensionManifest(
        id = id,
        name = name,
        version = "1.0.0",
        description = description,
        capabilities = capabilities,
        permissions = ExtensionPermissions(kv = enableKv),
        tools = tools,
        commands = commands,
    )

    val sections = mutableListOf<String>()
    sections += buildString {
        appendLine("// $name ($id)")
        if (enableKv) {
            append("// KV 存储已启用：可使用 RikkaExt.kv.get / set / remove / keys")
        } else {
            append("// 可使用 RikkaExt.log(msg) 输出运行日志")
        }
    }

    if (ExtensionCapability.RENDER in capabilities) {
        sections += """
            function renderMessage({ text, depth, role }) {
                return text;
            }
        """.trimIndent()
    }

    if (ExtensionCapability.COMMANDS in capabilities) {
        sections += """
            function runCommand(name, args) {
                if (name === 'hello') {
                    const input = String(args || '').trim();
                    RikkaExt.log('执行 /hello' + (input ? ': ' + input : ''));
                    return input ? '你好，' + input + '！' : '你好！来自 ' + RikkaExt.extension.name;
                }
                throw new Error('未知命令: ' + name);
            }
        """.trimIndent()
    }

    if (ExtensionCapability.CARD_ACTIONS in capabilities) {
        sections += """
            function onCardAction(action, payload) {
                RikkaExt.log('收到卡片动作: ' + action);
                return { ok: true, action, payload };
            }
        """.trimIndent()
    }

    if (ExtensionCapability.AFTER_RESPONSE in capabilities) {
        sections += """
            function onAfterResponse({ text, assistantName, messageCount }) {
                RikkaExt.log('收到回复（' + String(text || '').length + ' 字）');
            }
        """.trimIndent()
    }

    if (ExtensionCapability.PROMPT in capabilities) {
        sections += """
            function buildPrompt({ assistantName, messageCount }) {
                return null;
            }
        """.trimIndent()
    }

    if (ExtensionCapability.TOOLS in capabilities) {
        sections += """
            function runTool(toolName, args) {
                if (toolName === 'echo_text') {
                    return { extension: RikkaExt.extension.id, text: String(args.text ?? '') };
                }
                return { error: 'Unknown tool: ' + toolName };
            }
        """.trimIndent()
    }

    return manifest to sections.joinToString("\n\n") + "\n"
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

    if (reportedSize != null && reportedSize > MAX_IMPORT_FILE_BYTES) {
        throw IllegalArgumentException(context.getString(R.string.ex_ext_file_too_large))
    }

    val bytes = resolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_IMPORT_FILE_BYTES) {
                throw IllegalArgumentException(context.getString(R.string.ex_ext_file_too_large))
            }
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    } ?: throw IOException(context.getString(R.string.ex_ext_file_unreadable))

    val rawName = displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "extension"
    val mimeType = resolver.getType(uri).orEmpty().lowercase()
    val resolvedName = when {
        rawName.endsWith(".zip", ignoreCase = true) || rawName.endsWith(".js", ignoreCase = true) -> rawName
        mimeType == "application/zip" || mimeType == "application/x-zip-compressed" -> "$rawName.zip"
        mimeType == "application/javascript" || mimeType == "text/javascript" -> "$rawName.js"
        '.' !in rawName && bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte() -> "$rawName.zip"
        else -> rawName
    }

    return resolvedName to bytes
}
