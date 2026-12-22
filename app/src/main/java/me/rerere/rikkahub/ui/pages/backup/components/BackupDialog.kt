package me.rerere.rikkahub.ui.pages.backup.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.sync.BackupArchiveSummary
import me.rerere.rikkahub.data.sync.LocalDataSnapshot
import me.rerere.rikkahub.utils.fileSizeToString
import kotlin.system.exitProcess

@Composable
fun BackupDialog() {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.backup_page_restart_app)) },
        text = { Text(stringResource(R.string.backup_page_restart_desc)) },
        confirmButton = {
            Button(
                onClick = {
                    exitProcess(0)
                }
            ) {
                Text(stringResource(R.string.backup_page_restart_app))
            }
        },
    )
}

@Composable
internal fun BackupPreviewDialog(
    archive: BackupArchiveSummary,
    local: LocalDataSnapshot,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_page_preview_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                when {
                                    archive.isExBackup -> R.string.backup_page_preview_source_ex
                                    archive.hasReadableSettings -> R.string.backup_page_preview_source_official
                                    else -> R.string.backup_page_preview_source_unknown
                                }
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(
                                when {
                                    archive.hasReadableSettings -> R.string.backup_page_preview_settings_present
                                    archive.hasSettings -> R.string.backup_page_preview_settings_unreadable
                                    else -> R.string.backup_page_preview_settings_missing
                                }
                            )
                        )
                        Text(
                            if (archive.hasDatabase) {
                                stringResource(
                                    R.string.backup_page_preview_database_size,
                                    archive.databaseSizeBytes.fileSizeToString(),
                                )
                            } else {
                                stringResource(R.string.backup_page_preview_database_missing)
                            }
                        )
                        Text(stringResource(R.string.backup_page_preview_attachments, archive.attachmentCount))
                    }
                }
                Text(
                    text = stringResource(R.string.backup_page_preview_comparison),
                    style = MaterialTheme.typography.titleSmall,
                )
                PreviewCount(stringResource(R.string.home_page_tab_assistants), local.assistantCount, archive.assistantCount)
                PreviewCount(stringResource(R.string.setting_page_providers), local.providerCount, archive.providerCount)
                PreviewCount(stringResource(R.string.extension_selector_tab_lorebooks), local.lorebookCount, archive.lorebookCount)
                PreviewCount(stringResource(R.string.ex_ext_title), local.extensionCount, archive.extensionCount)
                Text(stringResource(R.string.backup_page_preview_warning))
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.backup_page_preview_restore))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun PreviewCount(label: String, localCount: Int, backupCount: Int?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f))
        Text(
            stringResource(
                R.string.backup_page_preview_count,
                localCount,
                backupCount?.toString() ?: stringResource(R.string.backup_page_preview_count_unknown),
            )
        )
    }
}
