package me.rerere.rikkahub.ui.components.message

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Share08
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.export.createExportShareIntent
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.message.tools.getStringContent
import me.rerere.rikkahub.ui.components.message.tools.workspaceDisplayName
import me.rerere.rikkahub.utils.JsonInstant
import org.koin.compose.koinInject

private const val DEFAULT_VISIBLE_COUNT = 3
private val WORKSPACE_FILE_TOOL_NAMES = setOf("workspace_write_file", "workspace_edit_file")

private data class EditedFile(
    val workspaceId: String,
    val path: String,
    val workspaceName: String?,
    val sourceKey: String?,
) {
    val fileName: String get() = path.substringAfterLast('/')
    val label: String get() = workspaceName?.let { "$it · $fileName" } ?: fileName
}

private fun UIMessagePart.Tool.editedFile(primaryWorkspaceId: String?): EditedFile? {
    if (toolName !in WORKSPACE_FILE_TOOL_NAMES || !isExecuted || approvalState is ToolApprovalState.Denied) return null
    val part = output.firstOrNull() as? UIMessagePart.Text ?: return null
    val result = runCatching { JsonInstant.parseToJsonElement(part.text) as? JsonObject }.getOrNull() ?: return null
    if ("error" in result) return null
    // 旧版写入、编辑结果只有路径，按当时的单工作区逻辑回退到主工作区。
    val workspaceId = result.getStringContent("workspaceId") ?: primaryWorkspaceId ?: return null
    val arguments = inputAsJson()
    val path = result.getStringContent("path") ?: arguments.getStringContent("path") ?: return null
    return EditedFile(workspaceId, path, arguments.workspaceDisplayName(), part.metadata.getStringContent("sourceKey"))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditedFilesList(
    parts: List<UIMessagePart>,
    assistant: Assistant?,
) {
    val primaryWorkspaceId = assistant?.workspaceId?.toString()
    val editedFiles = remember(parts, primaryWorkspaceId) {
        parts.filterIsInstance<UIMessagePart.Tool>()
            .mapNotNull { it.editedFile(primaryWorkspaceId) }
            .distinctBy { Triple(it.workspaceId, it.sourceKey, it.path) }
    }
    if (editedFiles.isEmpty()) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspaceRepository: WorkspaceRepository = koinInject()

    var selectedFile by remember { mutableStateOf<EditedFile?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val visibleFiles = if (expanded) editedFiles else editedFiles.take(DEFAULT_VISIBLE_COUNT)
    val hasMore = editedFiles.size > DEFAULT_VISIBLE_COUNT

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val file = selectedFile.also { selectedFile = null } ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val cached = workspaceRepository.exportAbsoluteFileToCache(
                        file.workspaceId, file.path, context.cacheDir, file.sourceKey,
                    )
                    requireNotNull(context.contentResolver.openOutputStream(uri)).use { output ->
                        cached.inputStream().use { it.copyTo(output) }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(context, R.string.workspace_detail_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        visibleFiles.forEach { file ->
            ChatMessageFileChip(
                text = file.label,
                onClick = { selectedFile = file },
                icon = {
                    Icon(
                        imageVector = HugeIcons.File02,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }
        if (hasMore && !expanded) {
            ChatMessageFileChip(
                text = "+${editedFiles.size - DEFAULT_VISIBLE_COUNT}",
                onClick = { expanded = true },
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
    }

    selectedFile?.let { selected ->
        ModalBottomSheet(
            onDismissRequest = { selectedFile = null },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = selected.label,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    SegmentedListItem(
                        onClick = {
                            exportLauncher.launch(selected.fileName)
                        },
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
                        leadingContent = {
                            Icon(
                                imageVector = HugeIcons.FileImport,
                                contentDescription = null,
                            )
                        },
                    ) {
                        Text(text = stringResource(R.string.common_export))
                    }
                    SegmentedListItem(
                        onClick = {
                            selectedFile = null
                            scope.launch {
                                try {
                                    val file = workspaceRepository.exportAbsoluteFileToCache(
                                        selected.workspaceId,
                                        selected.path,
                                        context.cacheDir,
                                        selected.sourceKey,
                                    )
                                    val intent = createExportShareIntent(context, file, "application/octet-stream")
                                    context.startActivity(Intent.createChooser(intent, null))
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    Toast.makeText(context, R.string.media_creation_page_share_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
                        leadingContent = {
                            Icon(
                                imageVector = HugeIcons.Share08,
                                contentDescription = null,
                            )
                        },
                    ) {
                        Text(text = stringResource(R.string.common_share))
                    }
                }
            }
        }
    }
}
