package me.rerere.rikkahub.enhancement.extensions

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.WebDesign01
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.theme.semanticColors

private val orderedCapabilities = listOf(
    ExtensionCapability.RENDER,
    ExtensionCapability.TOOLS,
    ExtensionCapability.PROMPT,
)

@Composable
fun ScriptExtensionsContent(
    extensions: List<InstalledExtension>,
    selectedIds: Set<String>,
    onToggle: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    colors: ListItemColors = ListItemDefaults.segmentedColors(),
    onManage: (() -> Unit)? = null,
) {
    val selectableExtensions = remember(extensions) {
        extensions.filter { it.manifest.kind == ExtensionKind.SCRIPT }
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        itemsIndexed(
            items = selectableExtensions,
            key = { _, ext -> "ext:${ext.manifest.id}" },
        ) { index, extension ->
            val manifest = extension.manifest
            val checked = manifest.id in selectedIds
            val capabilities = orderedCapabilities.filter { it in manifest.capabilities }

            SegmentedListItem(
                checked = checked,
                onCheckedChange = { onToggle(manifest.id, it) },
                shapes = ListItemDefaults.segmentedShapes(index = index, count = selectableExtensions.size),
                colors = colors,
                supportingContent = if (manifest.description.isNotBlank() || capabilities.isNotEmpty()) {
                    {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (manifest.description.isNotBlank()) {
                                Text(
                                    text = manifest.description,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (capabilities.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    capabilities.forEach { capability ->
                                        ExtensionCapabilityBadge(
                                            capability = capability,
                                            compact = true,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else null,
                trailingContent = {
                    Switch(checked = checked, onCheckedChange = null)
                },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = manifest.name,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!extension.enabled) {
                        ExtensionDisabledBadge()
                    }
                }
            }
        }

        if (onManage != null) {
            item(key = "manage_script_extensions") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onManage) {
                            Icon(
                                imageVector = HugeIcons.Settings03,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.ex_ext_manage))
                        }
                        ExtensionUrlImportButton()
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionUrlImportButton() {
    var showSheet by remember { mutableStateOf(false) }

    FilledTonalButton(onClick = { showSheet = true }) {
        Text(stringResource(R.string.ex_ext_import_link))
    }

    ExtensionUrlImportSheet(
        show = showSheet,
        onDismiss = { showSheet = false },
    )
}

@Composable
internal fun ExtensionUrlImportSheet(
    show: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { ExtensionRepository.forContext(context) }
    val installedExtensions by repository.extensionsFlow.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var loadingPreview by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingPreview by remember { mutableStateOf<InstalledExtension?>(null) }
    var reviewError by remember { mutableStateOf<String?>(null) }

    val handleDismiss = {
        if (!loadingPreview && !installing) {
            url = ""
            error = null
            pendingPreview = null
            reviewError = null
            onDismiss()
        }
    }

    if (show && pendingPreview == null) {
        EditorSheet(
            page = 0,
            onDismiss = handleDismiss,
            hasUnsavedChanges = url.isNotEmpty(),
            dismissEnabled = !loadingPreview,
        ) {
            EditorPage(
                title = stringResource(R.string.ex_ext_import_link_title),
                subtitle = "先下载并核对权限、摘要与公共库依赖，确认后才会安装",
                onCancel = handleDismiss,
                cancelEnabled = !loadingPreview,
                onConfirm = {
                    if (loadingPreview || url.isBlank()) return@EditorPage
                    loadingPreview = true
                    error = null
                    scope.launch {
                        try {
                            val preview = repository.previewFromUrl(url)
                            pendingPreview = preview
                            reviewError = null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: context.getString(R.string.ex_ext_import_link_failed)
                        } finally {
                            loadingPreview = false
                        }
                    }
                },
                confirmEnabled = !loadingPreview && url.isNotBlank(),
                confirmText = if (loadingPreview) "正在获取预览…" else "下一步",
            ) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = url,
                    onValueChange = {
                        url = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.ex_ext_import_link_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !loadingPreview,
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                )
            }
        }
    }

    val preview = pendingPreview
    if (show && preview != null) {
        val summary = remember(preview) { buildExtensionReviewSummary(preview) }
        val duplicate = remember(installedExtensions, preview.manifest.id) {
            installedExtensions.firstOrNull { it.manifest.id == preview.manifest.id }
        }
        ExtensionImportReviewSheet(
            summary = summary,
            duplicateExisting = duplicate,
            busy = installing,
            errorMessage = reviewError,
            onDismiss = {
                if (!installing) {
                    pendingPreview = null
                    reviewError = null
                }
            },
            onConfirm = { confirmedDigest ->
                if (installing) return@ExtensionImportReviewSheet
                installing = true
                reviewError = null
                scope.launch {
                    try {
                        val extension = repository.installReviewed(preview, confirmedDigest)
                        url = ""
                        pendingPreview = null
                        reviewError = null
                        onDismiss()
                        toaster.show(
                            when {
                                extension.manifest.kind == ExtensionKind.LIBRARY ->
                                    "已导入公共库「${extension.manifest.name}」"
                                extension.enabled ->
                                    context.getString(R.string.ex_ext_imported, extension.manifest.name)
                                else ->
                                    context.getString(R.string.ex_ext_imported_disabled, extension.manifest.name)
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reviewError = e.message ?: context.getString(R.string.ex_ext_import_link_failed)
                    } finally {
                        installing = false
                    }
                }
            },
        )
    }
}

@Composable
internal fun ExtensionCapabilityBadge(
    capability: ExtensionCapability,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val label: String
    val icon: ImageVector
    val containerColor: Color
    val contentColor: Color

    when (capability) {
        ExtensionCapability.RENDER -> {
            label = stringResource(R.string.ex_ext_render_cards)
            icon = HugeIcons.WebDesign01
            containerColor = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        }

        ExtensionCapability.TOOLS -> {
            label = stringResource(R.string.ex_ext_ai_tools)
            icon = HugeIcons.Wrench01
            containerColor = MaterialTheme.colorScheme.secondaryContainer
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        }

        ExtensionCapability.PROMPT -> {
            label = stringResource(R.string.ex_ext_dynamic_prompts)
            icon = HugeIcons.MagicWand01
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        }

        ExtensionCapability.AFTER_RESPONSE, ExtensionCapability.CARD_ACTIONS, ExtensionCapability.COMMANDS -> {
            label = when (capability) {
                ExtensionCapability.AFTER_RESPONSE -> stringResource(R.string.ex_ext_after_response)
                ExtensionCapability.CARD_ACTIONS -> stringResource(R.string.ex_ext_card_actions)
                else -> stringResource(R.string.ex_ext_slash_commands)
            }
            icon = HugeIcons.Wrench01
            containerColor = MaterialTheme.colorScheme.secondaryContainer
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        }
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 7.dp else 9.dp,
                vertical = if (compact) 2.dp else 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(if (compact) 12.dp else 13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ExtensionDisabledBadge(
    modifier: Modifier = Modifier,
) {
    val warning = MaterialTheme.semanticColors.warning
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = warning.container,
        contentColor = warning.foreground,
    ) {
        Text(
            text = stringResource(R.string.ex_ext_globally_disabled),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}
