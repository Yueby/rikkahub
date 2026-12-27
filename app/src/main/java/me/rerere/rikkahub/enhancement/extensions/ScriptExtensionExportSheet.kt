package me.rerere.rikkahub.enhancement.extensions

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Download04
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.FileZip
import me.rerere.hugeicons.stroke.JavaScript
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.toast.ToastType

internal enum class ScriptExtensionExportAction {
    SAVE,
    SHARE,
}

@Stable
internal class ScriptExtensionExportController(
    private val onRequestSave: (InstalledExtension, ExtensionExportFormat, () -> Unit) -> Unit,
    private val onRequestShare: (InstalledExtension, ExtensionExportFormat, () -> Unit) -> Unit,
    private val onCancelPreparation: () -> Unit,
    private val isBusyProvider: () -> Boolean,
    private val activeActionProvider: () -> ScriptExtensionExportAction?,
) {
    val isBusy: Boolean
        get() = isBusyProvider()

    val activeAction: ScriptExtensionExportAction?
        get() = activeActionProvider()

    fun save(
        extension: InstalledExtension,
        format: ExtensionExportFormat,
        onLaunched: () -> Unit,
    ) {
        onRequestSave(extension, format, onLaunched)
    }

    fun share(
        extension: InstalledExtension,
        format: ExtensionExportFormat,
        onShared: () -> Unit,
    ) {
        onRequestShare(extension, format, onShared)
    }

    fun cancelPreparation() {
        onCancelPreparation()
    }
}

/**
 * 需在详情页顶部无条件调用（早于 extension == null 的提前返回），
 * 以确保 SAF 选文件期间若发生 Activity 重建，结果回调仍能按正确格式与脚本 ID 完成写入。
 */
@Composable
internal fun rememberScriptExtensionExportController(
    extensionId: String,
    repository: ExtensionRepository,
    editor: ScriptExtensionEditor,
    externalBusy: Boolean,
): ScriptExtensionExportController {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    var pendingSaveExtensionId by rememberSaveable(extensionId) { mutableStateOf<String?>(null) }
    var activeAction by remember(extensionId) { mutableStateOf<ScriptExtensionExportAction?>(null) }
    var preparationJob by remember(extensionId) { mutableStateOf<Job?>(null) }

    fun isCurrentlyBusy(): Boolean = externalBusy || activeAction != null ||
        pendingSaveExtensionId == extensionId || editor.writing

    fun showSaveError(error: Throwable) {
        val reason = error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.ex_ext_unknown_error)
        toaster.show(context.getString(R.string.ex_ext_export_failed, reason), type = ToastType.Error)
    }

    val result = editor.saveResult
    LifecycleResumeEffect(editor, result) {
        if (result != null && editor.saveResult == result) {
            editor.saveResult = null
            result.onSuccess {
                toaster.show(context.getString(R.string.ex_ext_export_saved, it), type = ToastType.Success)
            }.onFailure(::showSaveError)
        }
        onPauseOrDispose {}
    }

    fun onDocumentCreated(uri: Uri?, resolvedFormat: ExtensionExportFormat) {
        if (pendingSaveExtensionId != extensionId) return
        pendingSaveExtensionId = null
        editor.finishSave(context, resolvedFormat, uri)
    }

    // CreateDocument 的 MIME 类型在构造时固定，每种格式独立注册，重建后天然对应正确格式。
    val saveJsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ExtensionExportFormat.JS.mimeType),
    ) { uri ->
        onDocumentCreated(uri, ExtensionExportFormat.JS)
    }
    val saveZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ExtensionExportFormat.ZIP.mimeType),
    ) { uri ->
        onDocumentCreated(uri, ExtensionExportFormat.ZIP)
    }

    fun requestSave(
        extension: InstalledExtension,
        format: ExtensionExportFormat,
        onLaunched: () -> Unit,
    ) {
        if (isCurrentlyBusy()) return
        activeAction = ScriptExtensionExportAction.SAVE
        preparationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val saved = repository.listInstalled().firstOrNull { it.manifest.id == extension.manifest.id }
                    ?: throw IllegalStateException(context.getString(R.string.ex_ext_not_found))
                val fileName = editor.prepareSave(saved, format)
                ensureActive()
                pendingSaveExtensionId = saved.manifest.id
                when (format) {
                    ExtensionExportFormat.JS -> saveJsLauncher.launch(fileName)
                    ExtensionExportFormat.ZIP -> saveZipLauncher.launch(fileName)
                }
                onLaunched()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingSaveExtensionId = null
                showSaveError(e)
            } finally {
                activeAction = null
                preparationJob = null
            }
        }
    }

    fun requestShare(
        extension: InstalledExtension,
        format: ExtensionExportFormat,
        onShared: () -> Unit,
    ) {
        if (isCurrentlyBusy()) return
        activeAction = ScriptExtensionExportAction.SHARE
        preparationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val savedExtension = withContext(Dispatchers.IO) {
                    repository.listInstalled()
                        .firstOrNull { it.manifest.id == extension.manifest.id }
                        ?: throw IllegalStateException(context.getString(R.string.ex_ext_not_found))
                }
                editor.checkpoint()
                val sendIntent = shareExtensionIntent(context, savedExtension, format)
                ensureActive()
                val chooser = Intent.createChooser(
                    sendIntent,
                    context.getString(R.string.ex_ext_share_chooser_title),
                ).apply {
                    if (context.getActivity() == null) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(chooser)
                onShared()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.ex_ext_unknown_error)
                toaster.show(
                    context.getString(R.string.ex_ext_share_failed, reason),
                    type = ToastType.Error,
                )
            } finally {
                activeAction = null
                preparationJob = null
            }
        }
    }

    return ScriptExtensionExportController(
        onRequestSave = ::requestSave,
        onRequestShare = ::requestShare,
        onCancelPreparation = { preparationJob?.cancel() },
        isBusyProvider = ::isCurrentlyBusy,
        activeActionProvider = { activeAction },
    )
}

@Composable
internal fun ScriptExtensionExportSheet(
    extension: InstalledExtension,
    hasUnsavedBasicInfo: Boolean,
    hasUnsavedCode: Boolean,
    controller: ScriptExtensionExportController,
    onDismiss: () -> Unit,
) {
    val manifest = extension.manifest
    var selectedFormat by rememberSaveable(manifest.id) { mutableStateOf(ExtensionExportFormat.JS) }
    val previewFileName = remember(manifest.id, manifest.name, manifest.version, selectedFormat) {
        runCatching { extensionExportFileName(extension, selectedFormat) }.getOrDefault("")
    }
    val hasUnsavedChanges = hasUnsavedBasicInfo || hasUnsavedCode
    val unsavedSections = buildList {
        if (hasUnsavedBasicInfo) add(stringResource(R.string.ex_ext_basic_info))
        if (hasUnsavedCode) add(stringResource(R.string.ex_ext_code))
    }.joinToString(" / ")

    ModalBottomSheet(
        onDismissRequest = {
            controller.cancelPreparation()
            onDismiss()
        },
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CardGroupIcon(
                    icon = HugeIcons.FileExport,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.ex_ext_export_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = manifest.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = "v${manifest.version}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            if (hasUnsavedChanges) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.extendColors.orange2,
                    contentColor = MaterialTheme.extendColors.orange8,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Alert02,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(18.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.ex_ext_export_unsaved_title),
                                style = MaterialTheme.typography.titleSmallEmphasized,
                            )
                            Text(
                                text = stringResource(R.string.ex_ext_export_unsaved_desc, unsavedSections),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }

            ConnectedChoiceButtons(
                options = ExtensionExportFormat.entries,
                selected = selectedFormat,
                onSelect = { format ->
                    if (!controller.isBusy) {
                        selectedFormat = format
                    }
                },
            ) { format, selected ->
                ConnectedChoiceLabel(
                    text = when (format) {
                        ExtensionExportFormat.JS -> stringResource(R.string.ex_ext_export_format_js)
                        ExtensionExportFormat.ZIP -> stringResource(R.string.ex_ext_export_format_zip)
                    },
                    selected = selected,
                    icon = when (format) {
                        ExtensionExportFormat.JS -> HugeIcons.JavaScript
                        ExtensionExportFormat.ZIP -> HugeIcons.FileZip
                    },
                )
            }

            CardGroup {
                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = when (selectedFormat) {
                                ExtensionExportFormat.JS -> HugeIcons.JavaScript
                                ExtensionExportFormat.ZIP -> HugeIcons.FileZip
                            },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                    headlineContent = {
                        Text(
                            text = previewFileName.ifBlank {
                                when (selectedFormat) {
                                    ExtensionExportFormat.JS -> stringResource(R.string.ex_ext_export_format_js)
                                    ExtensionExportFormat.ZIP -> stringResource(R.string.ex_ext_export_format_zip)
                                }
                            },
                            fontFamily = if (previewFileName.isNotBlank()) FontFamily.Monospace else null,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Text(
                            text = when (selectedFormat) {
                                ExtensionExportFormat.JS -> stringResource(R.string.ex_ext_export_format_js_desc)
                                ExtensionExportFormat.ZIP -> stringResource(R.string.ex_ext_export_format_zip_desc)
                            },
                        )
                    },
                )

                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Database02,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    headlineContent = {
                        Text(stringResource(R.string.ex_ext_export_scope_title))
                    },
                    supportingContent = {
                        Text(stringResource(R.string.ex_ext_export_scope_desc))
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ScriptExportActionButton(
                    text = stringResource(R.string.ex_ext_export_save_file),
                    icon = HugeIcons.Download04,
                    loading = controller.activeAction == ScriptExtensionExportAction.SAVE,
                    enabled = !controller.isBusy,
                    tonal = true,
                    onClick = {
                        controller.save(extension, selectedFormat) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                ScriptExportActionButton(
                    text = stringResource(R.string.ex_ext_export_share),
                    icon = HugeIcons.Share04,
                    loading = controller.activeAction == ScriptExtensionExportAction.SHARE,
                    enabled = !controller.isBusy,
                    tonal = false,
                    onClick = {
                        controller.share(extension, selectedFormat) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ScriptExportActionButton(
    text: String,
    icon: ImageVector,
    loading: Boolean,
    enabled: Boolean,
    tonal: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val content: @Composable RowScope.() -> Unit = {
        if (loading) {
            LoadingIndicator(modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)))
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
            )
        }
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(
            text = text,
            style = ButtonDefaults.textStyleFor(height),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val buttonModifier = modifier.heightIn(min = height)
    val contentPadding = ButtonDefaults.contentPaddingFor(height)
    if (tonal) {
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            modifier = buttonModifier,
            contentPadding = contentPadding,
            content = content,
        )
    } else {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = buttonModifier,
            contentPadding = contentPadding,
            content = content,
        )
    }
}
