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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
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

private val displayCapabilityOrder = listOf(
    ExtensionCapability.RENDER,
    ExtensionCapability.TOOLS,
    ExtensionCapability.PROMPT,
    ExtensionCapability.AFTER_RESPONSE,
    ExtensionCapability.CARD_ACTIONS,
    ExtensionCapability.COMMANDS,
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
    var deleteTarget by remember { mutableStateOf<InstalledExtension?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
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
            showCreateDialog = true
        }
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

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_ext_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = openCreate,
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Add01,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.ex_ext_new))
                        }
                        FilledTonalButton(
                            onClick = launchImport,
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.FileImport,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.ex_ext_import))
                        }
                        ExtensionUrlImportButton(enabled = !isBusy, compact = true)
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
                            onImport = launchImport,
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
                        onRequestDelete = { deleteTarget = extension },
                    )
                }

                item(key = "footer_spacer") {
                    Spacer(Modifier.height(14.dp))
                }

                item(key = "footer_actions") {
                    CardGroup(
                        title = { Text(stringResource(R.string.ex_ext_add)) },
                    ) {
                        item(
                            onClick = openCreate,
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.Add01,
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ex_ext_new_script)) },
                            supportingContent = { Text(stringResource(R.string.ex_ext_new_script_hint)) },
                        )
                        if (canUpgradeSample) {
                            item(
                                onClick = { showUpgradeDialog = true },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.Sparkles,
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                },
                                headlineContent = {
                                    Text(stringResource(R.string.ex_ext_update_sample_to, SampleRpgExtension.manifest.version))
                                },
                                supportingContent = {
                                    Text(stringResource(R.string.ex_ext_current_version_hint, installedSample.manifest.version))
                                },
                            )
                        }
                        item(
                            onClick = launchImport,
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.FileImport,
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ex_ext_import_formats)) },
                            supportingContent = { Text(stringResource(R.string.ex_ext_import_size_hint)) },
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
        CreateExtensionDialog(
            existingIds = existingIds,
            busy = isBusy,
            onDismiss = { showCreateDialog = false },
            onCreate = { manifest, starterCode, onError ->
                if (isBusy) return@CreateExtensionDialog
                scope.launch {
                    isBusy = true
                    try {
                        val created = repository.createExtension(manifest, starterCode)
                        showCreateDialog = false
                        toaster.show(context.getString(R.string.ex_ext_created, created.manifest.name))
                        navController.navigate(Screen.ScriptExtensionDetail(created.manifest.id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        onError(error.message ?: context.getString(R.string.ex_ext_create_failed))
                    } finally {
                        isBusy = false
                    }
                }
            },
        )
    }

    ConfirmSampleExtensionUpgrade(
        show = showUpgradeDialog,
        onConfirm = {
            showUpgradeDialog = false
            upgradeSample()
        },
        onDismiss = { showUpgradeDialog = false },
    )

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.ex_ext_delete_title),
        confirmText = stringResource(R.string.ex_ext_delete),
        dismissText = stringResource(R.string.ex_ext_cancel),
        onConfirm = {
            val target = deleteTarget
            deleteTarget = null
            if (target != null) {
                scope.launch {
                    isBusy = true
                    try {
                        repository.delete(target.manifest.id)
                        toaster.show(context.getString(R.string.ex_ext_deleted, target.manifest.name))
                    } catch (e: Exception) {
                        toaster.show(context.getString(R.string.ex_ext_delete_failed, e.message ?: context.getString(R.string.ex_ext_unknown_error)))
                    } finally {
                        isBusy = false
                    }
                }
            }
        },
        onDismiss = { deleteTarget = null },
    ) {
        Text(
            text = stringResource(R.string.ex_ext_delete_confirm, deleteTarget?.manifest?.name.orEmpty()),
        )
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
    ) {
        Text(stringResource(R.string.ex_ext_update_sample_confirm, SampleRpgExtension.manifest.version))
    }
}

@Composable
private fun ScriptExtensionsEmptyState(
    enabled: Boolean,
    onCreate: () -> Unit,
    onImport: () -> Unit,
) {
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

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCreate,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = HugeIcons.Add01,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ex_ext_new_script))
            }

            FilledTonalButton(
                onClick = onImport,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = HugeIcons.FileImport,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ex_ext_import_file))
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
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = extension.manifest
    val contentAlpha by animateFloatAsState(
        targetValue = if (extension.enabled) 1f else 0.62f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    val capabilities = remember(manifest.capabilities) {
        displayCapabilityOrder.filter { it in manifest.capabilities }
    }
    val hasPermissions = manifest.permissions.kv || manifest.permissions.allowedDomains.isNotEmpty()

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
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = "v${manifest.version}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (manifest.author.isNotBlank()) {
                            Text(
                                text = manifest.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }

                Switch(
                    checked = extension.enabled,
                    onCheckedChange = onToggleEnabled,
                    enabled = !busy,
                )
            }

            if (manifest.description.isNotBlank()) {
                Text(
                    text = manifest.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alpha(contentAlpha),
                )
            }

            if (capabilities.isNotEmpty() || hasPermissions) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(contentAlpha),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    capabilities.forEach { capability ->
                        ExtensionCapabilityBadge(capability = capability)
                    }
                    if (manifest.permissions.kv) {
                        ExtensionPermissionPill(
                            icon = HugeIcons.Database02,
                            text = stringResource(R.string.ex_ext_kv_storage),
                            isNetwork = false,
                        )
                    }
                    manifest.permissions.allowedDomains.forEach { domain ->
                        ExtensionPermissionPill(
                            icon = HugeIcons.Internet,
                            text = stringResource(R.string.ex_ext_network_domain, domain),
                            isNetwork = true,
                        )
                    }
                }
            }

            if (manifest.tools.isNotEmpty() || manifest.commands.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(contentAlpha),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (manifest.tools.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = stringResource(R.string.ex_ext_registered_tools),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    manifest.tools.forEach { tool ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            contentColor = MaterialTheme.colorScheme.onSurface,
                                        ) {
                                            Text(
                                                text = tool.name,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                ),
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (manifest.commands.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = stringResource(R.string.ex_ext_slash_commands),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    manifest.commands.forEach { cmd ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ) {
                                            Text(
                                                text = "/${cmd.name}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                ),
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (!extension.enabled) {
                    ExtensionDisabledBadge()
                } else {
                    Text(
                        text = manifest.id,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onRequestDelete,
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.ex_ext_delete))
                    }

                    Row(
                        modifier = Modifier.padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ex_ext_edit),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary,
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
    var selectedCapabilities by remember {
        mutableStateOf(setOf(ExtensionCapability.COMMANDS))
    }
    var enableKv by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }

    val trimmedId = rawId.trim()
    val trimmedName = rawName.trim()
    val isIdFormatValid = extensionIdPattern.matches(trimmedId)
    val isDuplicateId = trimmedId.isNotEmpty() && trimmedId in existingIds
    val showIdError = trimmedId.isNotEmpty() && (!isIdFormatValid || isDuplicateId)
    val canSubmit = !busy && isIdFormatValid && !isDuplicateId && trimmedName.isNotEmpty()

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CardGroupIcon(
                        icon = HugeIcons.Code,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ex_ext_new_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.ex_ext_new_title_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = rawId,
                        onValueChange = {
                            rawId = it.lowercase()
                            if (submitError != null) submitError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_id)) },
                        placeholder = { Text("my-helper", fontFamily = FontFamily.Monospace) },
                        singleLine = true,
                        isError = showIdError,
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
                        shape = RoundedCornerShape(14.dp),
                    )

                    OutlinedTextField(
                        value = rawName,
                        onValueChange = {
                            rawName = it
                            if (submitError != null) submitError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_display_name)) },
                        placeholder = { Text(stringResource(R.string.ex_ext_name_example)) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                    )

                    OutlinedTextField(
                        value = rawDescription,
                        onValueChange = {
                            rawDescription = it
                            if (submitError != null) submitError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ex_ext_description_optional)) },
                        placeholder = { Text(stringResource(R.string.ex_ext_description_hint)) },
                        maxLines = 2,
                        shape = RoundedCornerShape(14.dp),
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.ex_ext_capabilities),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            createCapabilityChoices.forEach { (capability, label) ->
                                val selected = capability in selectedCapabilities
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        selectedCapabilities = if (selected) {
                                            selectedCapabilities - capability
                                        } else {
                                            selectedCapabilities + capability
                                        }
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

                    Surface(
                        onClick = { enableKv = !enableKv },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Database02,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.ex_ext_kv_permission),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.ex_ext_kv_permission_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = enableKv,
                                onCheckedChange = { enableKv = it },
                            )
                        }
                    }

                    if (submitError != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Alert02,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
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

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(stringResource(R.string.ex_ext_cancel), maxLines = 1)
                    }
                    Button(
                        onClick = {
                            val (manifest, starterCode) = buildStarterExtension(
                                context = context,
                                id = trimmedId,
                                name = trimmedName,
                                description = rawDescription.trim(),
                                capabilities = selectedCapabilities,
                                enableKv = enableKv,
                            )
                            onCreate(manifest, starterCode) { error ->
                                submitError = error
                            }
                        },
                        enabled = canSubmit,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(stringResource(R.string.ex_ext_create_edit), maxLines = 1)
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
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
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
