package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceStorageArea
import org.koin.compose.koinInject

// 工作目录选择页，作为子页面嵌在加号 sheet 里
@Composable
internal fun WorkspaceCwdPickerPage(
    workspaceId: String,
    workspaceDir: String,
    currentCwd: String?,
    onSelectCwd: (String?) -> Unit,
    onBack: () -> Unit,
) {
    val workspaceRepository: WorkspaceRepository = koinInject()

    var browsePath by remember(workspaceId, workspaceDir) {
        mutableStateOf(fromAbsolutePath(workspaceDir, currentCwd))
    }
    var entries by remember(workspaceId, workspaceDir, browsePath) {
        mutableStateOf<List<WorkspaceFileEntry>>(emptyList())
    }
    var loading by remember(workspaceId, workspaceDir, browsePath) { mutableStateOf(true) }
    var loadFailed by remember(workspaceId, workspaceDir, browsePath) { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }

    LaunchedEffect(workspaceId, workspaceDir, browsePath) {
        try {
            val result = withContext(Dispatchers.IO) {
                workspaceRepository.listFiles(workspaceId, WorkspaceStorageArea.FILES, browsePath)
            }
            entries = result
                .filter { it.isDirectory }
                .sortedBy { it.name }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadFailed = true
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .maxHeightFraction(0.7f)
            .padding(horizontal = 16.dp),
    ) {
        SheetHeader(
            title = stringResource(R.string.workspace_cwd_select_directory),
            navigationIcon = {
                IconButton(
                    onClick = {
                        if (!submitted) {
                            submitted = true
                            onBack()
                        }
                    },
                ) {
                    Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                }
            },
        )

        Text(
            text = stringResource(R.string.workspace_cwd_select_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .padding(bottom = 12.dp),
        )

        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    enabled = browsePath.isNotBlank() && !submitted,
                    onClick = {
                        if (!submitted) {
                            browsePath = parentRelativePath(browsePath)
                        }
                    },
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowTurnBackward,
                        contentDescription = stringResource(R.string.back),
                    )
                }
                Text(
                    text = toAbsolutePath(workspaceDir, browsePath),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .animateSheetContentHeight()
                .padding(vertical = 12.dp),
        ) {
            when {
                loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 112.dp)
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingIndicator()
                    }
                }

                entries.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 112.dp)
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(
                                if (loadFailed) R.string.workspace_detail_load_failed
                                else R.string.workspace_cwd_no_subdirectories
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    ) {
                        itemsIndexed(entries, key = { _, entry -> entry.path }) { index, entry ->
                            SegmentedListItem(
                                onClick = {
                                    if (!loading && !submitted) {
                                        sanitizeRelativePath(entry.path)?.let { nextPath ->
                                            browsePath = nextPath
                                        }
                                    }
                                },
                                shapes = ListItemDefaults.segmentedShapes(index = index, count = entries.size),
                                leadingContent = {
                                    Icon(
                                        imageVector = HugeIcons.Folder01,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                trailingContent = {
                                    Icon(
                                        imageVector = HugeIcons.ArrowRight01,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            ) {
                                Text(
                                    text = entry.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (currentCwd != null) {
                TextButton(
                    enabled = !submitted,
                    onClick = {
                        if (!submitted) {
                            submitted = true
                            onSelectCwd(null)
                        }
                    },
                ) {
                    Text(stringResource(R.string.workspace_cwd_reset))
                }
            }
            Button(
                enabled = !loading && !loadFailed && !submitted,
                onClick = {
                    if (!loading && !loadFailed && !submitted) {
                        submitted = true
                        onSelectCwd(toAbsolutePath(workspaceDir, browsePath))
                    }
                },
            ) {
                Text(stringResource(R.string.workspace_cwd_set))
            }
        }
    }
}

private fun sanitizeRelativePath(path: String): String? {
    val normalized = path.trim('/')
    if (normalized.isEmpty()) return ""
    if (normalized.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    return normalized
}

private fun parentRelativePath(relativePath: String): String {
    val normalized = relativePath.trim('/')
    return normalized.substringBeforeLast('/', missingDelimiterValue = "")
}

private fun toAbsolutePath(workspaceDir: String, relativePath: String): String {
    val cleanRelative = sanitizeRelativePath(relativePath).orEmpty()
    return if (cleanRelative.isEmpty()) {
        workspaceDir
    } else {
        "${workspaceDir.trimEnd('/')}/$cleanRelative"
    }
}

private fun fromAbsolutePath(workspaceDir: String, absolutePath: String?): String {
    if (absolutePath.isNullOrBlank()) return ""
    val trimmedBase = workspaceDir.trimEnd('/')
    val trimmedTarget = absolutePath.trimEnd('/')
    val relative = when {
        trimmedTarget == trimmedBase -> ""
        trimmedBase.isEmpty() && trimmedTarget.startsWith('/') -> trimmedTarget.removePrefix("/")
        trimmedBase.isNotEmpty() && trimmedTarget.startsWith("$trimmedBase/") ->
            trimmedTarget.removePrefix("$trimmedBase/")
        else -> return ""
    }
    return sanitizeRelativePath(relative).orEmpty()
}
