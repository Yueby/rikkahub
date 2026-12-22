package me.rerere.rikkahub.ui.pages.backup.tabs

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.ui.toast.ToastType
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.sync.BackupArchiveSummary
import me.rerere.rikkahub.data.sync.LocalDataSnapshot
import me.rerere.rikkahub.data.sync.importer.DeepSeekImportResult
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.rikkahub.ui.pages.backup.components.BackupActionIcon
import me.rerere.rikkahub.ui.pages.backup.components.BackupPreviewDialog
import me.rerere.rikkahub.ui.pages.backup.components.backupContentItem
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun ImportExportTab(
    vm: BackupVM,
    onShowRestartDialog: () -> Unit
) {
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val selectedBackupItems by vm.localBackupItems.collectAsStateWithLifecycle()
    var isExporting by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var localPreview by remember { mutableStateOf<LocalRestorePreview?>(null) }
    var isInspecting by remember { mutableStateOf(false) }
    var deepSeekImportResult by remember { mutableStateOf<DeepSeekImportResult?>(null) }

    // 导入类型：chatbox、cherry、deepseek
    var importType by remember { mutableStateOf("") }

    val localBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !isRestoring) {
            scope.launch {
                importType = "local"
                isRestoring = true
                isInspecting = true
                var tempFile: File? = null
                try {
                    val archive = withContext(Dispatchers.IO) {
                        File.createTempFile("restore-preview-", ".zip", context.cacheDir).also { file ->
                            tempFile = file
                            val coroutineContext = currentCoroutineContext()
                            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                                file.outputStream().use { output ->
                                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val count = input.read(buffer)
                                        if (count == -1) break
                                        output.write(buffer, 0, count)
                                    }
                                }
                            }
                        }
                    }
                    val preview = LocalRestorePreview(vm.inspectBackup(archive), vm.localDataSnapshot())
                    isInspecting = false
                    localPreview = preview
                    val confirmed = preview.confirmation.await()
                    localPreview = null
                    if (confirmed) {
                        vm.restoreFromLocalFile(archive)
                        toaster.show(context.getString(R.string.backup_page_restore_success), type = ToastType.Success)
                        onShowRestartDialog()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message.orEmpty()),
                        type = ToastType.Error
                    )
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { tempFile?.delete() }
                    localPreview = null
                    isInspecting = false
                    isRestoring = false
                }
            }
        }
    }

    // 创建文件保存的launcher
    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { targetUri ->
            scope.launch {
                isExporting = true
                runCatching {
                    // 导出文件
                    val exportFile = vm.exportToFile()

                    // 复制到用户选择的位置
                    context.contentResolver.openOutputStream(targetUri)?.use { outputStream ->
                        FileInputStream(exportFile).use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }

                    // 清理临时文件
                    exportFile.delete()

                    toaster.show(
                        context.getString(R.string.backup_page_backup_success),
                        type = ToastType.Success
                    )
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isExporting = false
            }
        }
    }

    // 创建文件选择的launcher
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { sourceUri ->
            scope.launch {
                isRestoring = true
                runCatching {
                    when (importType) {
                        "chatbox" -> {
                            // Chatbox Backup v2：处理 ZIP 文件
                            val tempFile =
                                File(context.cacheDir, "temp_chatbox_${System.currentTimeMillis()}.zip")

                            try {
                                context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                                    FileOutputStream(tempFile).use { outputStream ->
                                        inputStream.copyTo(outputStream)
                                    }
                                }

                                vm.restoreFromChatBox(tempFile)
                            } finally {
                                tempFile.delete()
                            }
                        }

                        "deepseek" -> {
                            deepSeekImportResult = vm.restoreFromDeepSeek(sourceUri)
                        }

                        "cherry" -> {
                            // Cherry Studio导入：处理zip文件
                            val tempFile =
                                File(context.cacheDir, "temp_cherry_${System.currentTimeMillis()}.zip")

                            context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                                FileOutputStream(tempFile).use { outputStream ->
                                    inputStream.copyTo(outputStream)
                                }
                            }

                            // 从Cherry Studio备份恢复
                            vm.restoreFromCherryStudio(tempFile)

                            // 清理临时文件
                            tempFile.delete()
                        }
                    }

                    if (importType != "deepseek") {
                        toaster.show(
                            context.getString(R.string.backup_page_restore_success),
                            type = ToastType.Success
                        )
                        onShowRestartDialog()
                    }
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isRestoring = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CardGroup(
            title = { Text(stringResource(R.string.backup_page_local_backup_export)) },
        ) {
            backupContentItem(
                options = WebDavConfig.BackupItem.entries,
                selected = selectedBackupItems,
                onChange = { vm.updateLocalBackupItems(it) },
            ) { item ->
                when (item) {
                    WebDavConfig.BackupItem.DATABASE -> stringResource(R.string.backup_page_chat_records)
                    WebDavConfig.BackupItem.FILES -> stringResource(R.string.backup_page_files)
                }
            }
            item(
                onClick = if (!isExporting) {
                    {
                        val timestamp = LocalDateTime.now()
                            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                        createDocumentLauncher.launch("rikkahub_backup_$timestamp.zip")
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_export)) },
                supportingContent = {
                    Text(
                        if (isExporting) {
                            stringResource(R.string.backup_page_exporting)
                        } else {
                            stringResource(R.string.backup_page_export_desc)
                        }
                    )
                },
                leadingContent = { BackupActionIcon(HugeIcons.FileExport, loading = isExporting) },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        localBackupLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_import)) },
                supportingContent = {
                    Text(
                        when {
                            isInspecting -> stringResource(R.string.backup_page_preview_loading)
                            isRestoring && importType == "local" -> stringResource(R.string.backup_page_importing)
                            else -> stringResource(R.string.backup_page_import_desc)
                        }
                    )
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "local")
                },
            )
        }

        CardGroup(
            title = { Text(stringResource(R.string.backup_page_import_from_other_app)) },
        ) {
            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "deepseek"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_deepseek)) },
                supportingContent = {
                    Text(stringResource(R.string.backup_page_import_deepseek_desc))
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "deepseek")
                },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "chatbox"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_chatbox)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_chatbox_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "chatbox")
                },
            )

            item(
                onClick = if (!isRestoring) {
                    {
                        importType = "cherry"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_cherry_studio)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_cherry_studio_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "cherry")
                },
            )
        }
    }

    deepSeekImportResult?.let { result ->
        AlertDialog(
            onDismissRequest = { deepSeekImportResult = null },
            title = { Text(stringResource(R.string.backup_page_import_deepseek_complete)) },
            text = {
                Text(
                    stringResource(
                        R.string.backup_page_import_deepseek_summary,
                        result.importedConversations,
                        result.skippedExistingConversations,
                        result.skippedEmptyConversations,
                        result.missingAttachments,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { deepSeekImportResult = null }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }

    localPreview?.let { preview ->
        BackupPreviewDialog(
            archive = preview.archive,
            local = preview.local,
            onConfirm = { preview.confirmation.complete(true) },
            onDismiss = { preview.confirmation.complete(false) },
        )
    }
}

private class LocalRestorePreview(
    val archive: BackupArchiveSummary,
    val local: LocalDataSnapshot,
    val confirmation: CompletableDeferred<Boolean> = CompletableDeferred(),
)
