package me.rerere.rikkahub.enhancement.extensions

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Edit01
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FileAdd
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderAdd
import me.rerere.hugeicons.stroke.FolderOpen
import me.rerere.hugeicons.stroke.JavaScript
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.ActionMenuPopup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.theme.semanticColors

@Composable
internal fun ExtensionProjectCodeTab(
    extension: InstalledExtension,
    workspace: ProjectWorkspaceDraft,
    baseline: ProjectWorkspaceDraft,
    selectedFilePath: String,
    currentDirectory: String,
    errorMessage: String?,
    hasConflict: Boolean,
    busy: Boolean,
    libraryUpdateCount: Int,
    onWorkspaceChange: (ProjectWorkspaceDraft) -> Unit,
    onSelectFile: (String) -> Unit,
    onDirectoryChange: (String) -> Unit,
    onRestore: () -> Unit,
    onReloadLatest: () -> Unit,
    onSave: () -> Unit,
    onOpenLibrariesSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = extension.manifest
    val isLibrary = manifest.kind == ExtensionKind.LIBRARY
    val clipboard = LocalClipboard.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val changeSummary = remember(workspace, baseline) { workspace.changeSummary(baseline) }
    val isModified = changeSummary.hasChanges
    val activeFilePath = if (selectedFilePath in workspace.files) selectedFilePath else workspace.entry
    val activeContent = workspace.files[activeFilePath].orEmpty()
    val isActiveFileDirty = activeFilePath !in baseline.files || baseline.files[activeFilePath] != activeContent
    val isStructured = workspace.isStructuredProject

    var showFileTree by rememberSaveable(manifest.id) { mutableStateOf(false) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showCreateFileSheet by remember { mutableStateOf(false) }
    var showCreateDirSheet by remember { mutableStateOf(false) }
    var moveTarget by remember { mutableStateOf<ProjectDirectoryEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectDirectoryEntry?>(null) }
    var pendingModeSwitch by remember { mutableStateOf<ExtensionModuleMode?>(null) }
    var showImportSyncHint by rememberSaveable(manifest.id) { mutableStateOf(false) }

    LaunchedEffect(busy) {
        if (busy) moreMenuExpanded = false
    }

    LaunchedEffect(isModified) {
        if (!isModified) showImportSyncHint = false
    }

    BackHandler(enabled = showFileTree && !busy) {
        if (currentDirectory.isNotEmpty()) {
            onDirectoryChange(currentDirectory.substringBeforeLast('/', ""))
        } else {
            showFileTree = false
        }
    }

    val safeDirectory = if (currentDirectory.isEmpty() || currentDirectory in workspace.allDirectories) {
        currentDirectory
    } else {
        ""
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Primary compact toolbar: status + active file/mode toggle + Save CTA + overflow menu
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = CustomColors.listItemColors.containerColor,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !busy) { showFileTree = !showFileTree }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(
                                color = if (isModified) {
                                    MaterialTheme.semanticColors.warning.foreground
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                shape = CircleShape,
                            ),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = activeFilePath,
                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Surface(
                                shape = CircleShape,
                                color = if (workspace.moduleMode == ExtensionModuleMode.ESM) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (workspace.moduleMode == ExtensionModuleMode.ESM) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            ) {
                                Text(
                                    text = if (workspace.moduleMode == ExtensionModuleMode.ESM) "ESM" else "Classic",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                        Text(
                            text = if (isModified) {
                                changeSummary.describe().ifBlank { stringResource(R.string.ex_ext_modified_unsaved) }
                            } else if (isStructured) {
                                "已保存 · ${workspace.files.size} 个文件"
                            } else {
                                stringResource(R.string.ex_ext_saved)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isModified) {
                                MaterialTheme.semanticColors.warning.foreground
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Button(
                    onClick = onSave,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.FloppyDisk,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.ex_ext_validate_save), maxLines = 1)
                }

                Box {
                    IconButton(
                        onClick = { moreMenuExpanded = true },
                        enabled = !busy,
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
                                    text = if (showFileTree) "返回代码编辑" else "项目文件树（${workspace.files.size}）",
                                    icon = HugeIcons.FolderOpen,
                                    enabled = !busy,
                                    onClick = { showFileTree = !showFileTree },
                                ),
                            )
                            add(
                                ItemAction(
                                    text = "新建文件",
                                    icon = HugeIcons.FileAdd,
                                    enabled = !busy,
                                    onClick = { showCreateFileSheet = true },
                                ),
                            )
                            add(
                                ItemAction(
                                    text = "新建空目录",
                                    icon = HugeIcons.FolderAdd,
                                    enabled = !busy,
                                    onClick = { showCreateDirSheet = true },
                                ),
                            )
                            if (!isLibrary) {
                                val nextMode = if (workspace.moduleMode == ExtensionModuleMode.ESM) {
                                    ExtensionModuleMode.CLASSIC
                                } else {
                                    ExtensionModuleMode.ESM
                                }
                                add(
                                    ItemAction(
                                        text = if (nextMode == ExtensionModuleMode.ESM) {
                                            "切换为 ESM 模块模式"
                                        } else {
                                            "切回 Classic 模式"
                                        },
                                        icon = HugeIcons.Code,
                                        enabled = !busy,
                                        onClick = { pendingModeSwitch = nextMode },
                                    ),
                                )
                                add(
                                    ItemAction(
                                        text = buildString {
                                            append("公共库依赖")
                                            if (extension.lockedLibraries.isNotEmpty()) {
                                                append("（${extension.lockedLibraries.size}）")
                                            }
                                            if (libraryUpdateCount > 0) {
                                                append(" · 有更新")
                                            }
                                        },
                                        icon = HugeIcons.Package,
                                        enabled = !busy,
                                        onClick = onOpenLibrariesSheet,
                                    ),
                                )
                            } else {
                                add(
                                    ItemAction(
                                        text = "复制 @lib/${manifest.id} 导入",
                                        icon = HugeIcons.Copy01,
                                        enabled = !busy,
                                        onClick = {
                                            val snippet = "import * as lib from '@lib/${manifest.id}';"
                                            scope.launch {
                                                clipboard.setClipEntry(
                                                    ClipEntry(ClipData.newPlainText("import", snippet)),
                                                )
                                                toaster.show("已复制 @lib/${manifest.id} 导入语句")
                                            }
                                        },
                                    ),
                                )
                            }
                            add(
                                ItemAction(
                                    text = "还原全部未保存修改",
                                    icon = HugeIcons.ArrowTurnBackward,
                                    destructive = true,
                                    enabled = isModified && !busy,
                                    onClick = onRestore,
                                ),
                            )
                        },
                    )
                }
            }
        }

        // Compact file switcher strip (shown for structured/multi-file projects or while browsing tree)
        if (isStructured || showFileTree) {
            val sortedPaths = remember(workspace.files, workspace.entry) {
                workspace.files.keys.sortedWith(
                    compareByDescending<String> { it == workspace.entry }.thenBy { it },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    onClick = { showFileTree = !showFileTree },
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    color = if (showFileTree) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (showFileTree) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (showFileTree) HugeIcons.FolderOpen else HugeIcons.Folder01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (showFileTree) "编辑代码" else "文件 (${workspace.files.size})",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }

                if (!showFileTree && sortedPaths.size > 1) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(items = sortedPaths, key = { it }) { path ->
                            val selected = path == activeFilePath
                            val dirty = path !in baseline.files || baseline.files[path] != workspace.files[path]
                            val isEntry = path == workspace.entry
                            Surface(
                                onClick = { onSelectFile(path) },
                                enabled = !busy,
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    CustomColors.listItemColors.containerColor
                                },
                                contentColor = if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (dirty) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .background(
                                                    MaterialTheme.semanticColors.warning.foreground,
                                                    CircleShape,
                                                ),
                                        )
                                    }
                                    Text(
                                        text = path.substringAfterLast('/'),
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        maxLines = 1,
                                    )
                                    if (isEntry) {
                                        Text(
                                            text = "入口",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    if (!isLibrary && workspace.moduleMode == ExtensionModuleMode.ESM) {
                        Surface(
                            onClick = onOpenLibrariesSheet,
                            enabled = !busy,
                            shape = RoundedCornerShape(12.dp),
                            color = if (libraryUpdateCount > 0) {
                                MaterialTheme.semanticColors.warning.container
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (libraryUpdateCount > 0) {
                                MaterialTheme.semanticColors.warning.foreground
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Package,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (libraryUpdateCount > 0) {
                                        "依赖 ${extension.lockedLibraries.size} · 可更新"
                                    } else {
                                        "依赖 ${extension.lockedLibraries.size}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showImportSyncHint && isModified) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.semanticColors.warning.container,
                contentColor = MaterialTheme.semanticColors.warning.foreground,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert02,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "路径已调整，系统不会自动改写 import，请在保存前同步检查并更新引用。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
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
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (hasConflict) {
                        FilledTonalButton(
                            onClick = onReloadLatest,
                            enabled = !busy,
                            modifier = Modifier.align(Alignment.End),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("重新载入最新项目")
                        }
                    }
                }
            }
        }

        AnimatedContent(
            targetState = showFileTree,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            label = "code_tree_switch",
        ) { treeVisible ->
            if (treeVisible) {
                ProjectFileTreePane(
                    workspace = workspace,
                    baseline = baseline,
                    activeFilePath = activeFilePath,
                    currentDirectory = safeDirectory,
                    busy = busy,
                    onEnterDirectory = onDirectoryChange,
                    onGoUp = {
                        onDirectoryChange(safeDirectory.substringBeforeLast('/', ""))
                    },
                    onOpenFile = { path ->
                        onSelectFile(path)
                        showFileTree = false
                    },
                    onCreateFile = { showCreateFileSheet = true },
                    onCreateDirectory = { showCreateDirSheet = true },
                    onSetEntry = { path ->
                        runCatching { workspace.setEntry(path) }
                            .onSuccess {
                                onWorkspaceChange(it)
                                toaster.show("已将 $path 设为入口（保存后生效）")
                            }
                            .onFailure { toaster.show(it.message ?: "无法设为入口") }
                    },
                    onRequestMove = { moveTarget = it },
                    onRequestDelete = { deleteTarget = it },
                )
            } else {
                // Keep exact existing editor styling for crisp, focused coding.
                OutlinedTextField(
                    value = activeContent,
                    enabled = !busy,
                    onValueChange = { updated ->
                        onWorkspaceChange(workspace.writeFile(activeFilePath, updated))
                    },
                    modifier = Modifier.fillMaxSize(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    ),
                    placeholder = {
                        Text(
                            text = if (activeFilePath == workspace.entry) {
                                stringResource(R.string.ex_ext_code_hint)
                            } else {
                                "编辑 $activeFilePath…"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                            ),
                        )
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                )
            }
        }
    }

    if (showCreateFileSheet) {
        CreateProjectNodeSheet(
            isDirectory = false,
            currentDirectory = safeDirectory,
            workspace = workspace,
            busy = busy,
            onDismiss = { showCreateFileSheet = false },
            onConfirm = { fullPath ->
                val initialContent = when {
                    fullPath.endsWith(".json", ignoreCase = true) -> "{\n  \n}\n"
                    fullPath.endsWith(".js", ignoreCase = true) || fullPath.endsWith(".mjs", ignoreCase = true) ->
                        "// $fullPath\n"
                    else -> ""
                }
                val updated = workspace.createFile(fullPath, initialContent)
                onWorkspaceChange(updated)
                onSelectFile(fullPath)
                onDirectoryChange(fullPath.substringBeforeLast('/', ""))
                showCreateFileSheet = false
                showFileTree = false
            },
        )
    }

    if (showCreateDirSheet) {
        CreateProjectNodeSheet(
            isDirectory = true,
            currentDirectory = safeDirectory,
            workspace = workspace,
            busy = busy,
            onDismiss = { showCreateDirSheet = false },
            onConfirm = { fullPath ->
                val updated = workspace.createDirectory(fullPath)
                onWorkspaceChange(updated)
                onDirectoryChange(fullPath)
                showCreateDirSheet = false
                showFileTree = true
            },
        )
    }

    moveTarget?.let { target ->
        MoveProjectNodeSheet(
            target = target,
            workspace = workspace,
            busy = busy,
            onDismiss = { moveTarget = null },
            onConfirm = { destination ->
                val updated = workspace.move(target.path, destination)
                onWorkspaceChange(updated)
                val movedSelected = resolveMovedPath(activeFilePath, destination, target.path)
                if (movedSelected in updated.files) {
                    onSelectFile(movedSelected)
                }
                val movedDir = resolveMovedPath(safeDirectory, destination, target.path)
                onDirectoryChange(
                    if (movedDir.isEmpty() || movedDir in updated.allDirectories) {
                        movedDir
                    } else {
                        destination.substringBeforeLast('/', "")
                    },
                )
                showImportSyncHint = true
                moveTarget = null
            },
        )
    }

    deleteTarget?.let { target ->
        val blocked = target.isEntry || target.containsEntry
        if (blocked) {
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                title = {
                    Text(
                        text = if (target.isDirectory) "无法删除目录" else "无法删除入口文件",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                text = {
                    Text("「${target.path}」是当前入口文件或包含入口文件，无法直接删除。请先将其他 .js 文件设为入口后再删除。")
                },
                confirmButton = {
                    Button(
                        onClick = { deleteTarget = null },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("知道了")
                    }
                },
            )
        } else {
            RikkaConfirmDialog(
                show = true,
                title = if (target.isDirectory) "删除目录" else "删除文件",
                confirmText = stringResource(R.string.ex_ext_delete),
                dismissText = stringResource(R.string.ex_ext_cancel),
                destructive = true,
                onConfirm = {
                    runCatching { workspace.delete(target.path) }
                        .onSuccess { updated ->
                            onWorkspaceChange(updated)
                            if (activeFilePath !in updated.files) {
                                onSelectFile(updated.entry)
                            }
                            if (safeDirectory.isNotEmpty() && safeDirectory !in updated.allDirectories) {
                                onDirectoryChange(safeDirectory.substringBeforeLast('/', ""))
                            }
                            showImportSyncHint = true
                            deleteTarget = null
                        }
                        .onFailure {
                            toaster.show(it.message ?: "删除失败")
                            deleteTarget = null
                        }
                },
                onDismiss = { deleteTarget = null },
            ) {
                Text(
                    when {
                        target.isDirectory && target.nestedFileCount > 0 ->
                            "确定要删除目录「${target.path}」及其中的 ${target.nestedFileCount} 个文件吗？不会自动改写其他文件中的 import，保存前请同步检查引用。"
                        target.isDirectory ->
                            "确定要删除空目录「${target.path}」吗？"
                        else ->
                            "确定要删除文件「${target.path}」吗？不会自动改写其他文件中的 import，保存前请同步检查引用。"
                    },
                )
            }
        }
    }

    pendingModeSwitch?.let { targetMode ->
        val blockedClassic = targetMode == ExtensionModuleMode.CLASSIC && extension.lockedLibraries.isNotEmpty()
        if (blockedClassic) {
            AlertDialog(
                onDismissRequest = { pendingModeSwitch = null },
                title = {
                    Text(
                        text = "无法切回 Classic 模式",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                text = {
                    Text("当前扩展已锁定 ${extension.lockedLibraries.size} 个公共库依赖。请先移除所有公共库依赖，再切回 Classic 模式。")
                },
                confirmButton = {
                    Button(
                        onClick = { pendingModeSwitch = null },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("知道了")
                    }
                },
            )
        } else {
            RikkaConfirmDialog(
                show = true,
                title = if (targetMode == ExtensionModuleMode.ESM) "切换为 ESM 模块模式" else "切回 Classic 模式",
                confirmText = "确认切换",
                dismissText = stringResource(R.string.ex_ext_cancel),
                onConfirm = {
                    runCatching {
                        workspace.setModuleMode(
                            mode = targetMode,
                            kind = manifest.kind,
                            hasDependencies = extension.lockedLibraries.isNotEmpty(),
                        )
                    }.onSuccess { updated ->
                        onWorkspaceChange(updated)
                        pendingModeSwitch = null
                        toaster.show(
                            if (targetMode == ExtensionModuleMode.ESM) {
                                "已切换为 ESM（请检查入口 export 后保存）"
                            } else {
                                "已切回 Classic（请移除模块语法后保存）"
                            },
                        )
                    }.onFailure {
                        toaster.show(it.message ?: "切换失败")
                        pendingModeSwitch = null
                    }
                },
                onDismiss = { pendingModeSwitch = null },
            ) {
                Text(
                    if (targetMode == ExtensionModuleMode.ESM) {
                        "切换为 ESM 模块后，可拆分子文件、导入 JSON/CSS/HTML 资源并使用 @lib/<库ID> 公共库。\n\n系统不会自动改写已有代码；请在入口文件中改用 export 导出需要调用的钩子函数（如 export function renderMessage），确认无误后点击「校验并保存」。"
                    } else {
                        "切回 Classic 模式后，运行时将沿用传统单文件脚本语义，不再支持 import / export 模块语法和公共库依赖。请在保存前确认入口脚本已移除模块语句。"
                    },
                )
            }
        }
    }
}

@Composable
private fun ProjectFileTreePane(
    workspace: ProjectWorkspaceDraft,
    baseline: ProjectWorkspaceDraft,
    activeFilePath: String,
    currentDirectory: String,
    busy: Boolean,
    onEnterDirectory: (String) -> Unit,
    onGoUp: () -> Unit,
    onOpenFile: (String) -> Unit,
    onCreateFile: () -> Unit,
    onCreateDirectory: () -> Unit,
    onSetEntry: (String) -> Unit,
    onRequestMove: (ProjectDirectoryEntry) -> Unit,
    onRequestDelete: (ProjectDirectoryEntry) -> Unit,
) {
    val entries = remember(workspace, baseline, currentDirectory) {
        workspace.entriesIn(currentDirectory, baseline)
    }
    val segments = remember(currentDirectory) {
        if (currentDirectory.isEmpty()) emptyList() else currentDirectory.split('/')
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Breadcrumb & folder actions bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = CustomColors.listItemColors.containerColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (currentDirectory.isNotEmpty()) {
                        Surface(
                            onClick = onGoUp,
                            enabled = !busy,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.ArrowLeft01,
                                    contentDescription = "返回上级目录",
                                    modifier = Modifier.size(14.dp),
                                )
                                Text("上级", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Spacer(Modifier.width(2.dp))
                    }

                    BreadcrumbChip(
                        label = "根目录",
                        active = currentDirectory.isEmpty(),
                        enabled = !busy,
                        onClick = { onEnterDirectory("") },
                    )
                    segments.forEachIndexed { index, segment ->
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val ancestorPath = segments.take(index + 1).joinToString("/")
                        BreadcrumbChip(
                            label = segment,
                            active = index == segments.lastIndex,
                            enabled = !busy,
                            onClick = { onEnterDirectory(ancestorPath) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onCreateFile,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.FileAdd,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("新建文件", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onCreateDirectory,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.FolderAdd,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("新建空目录", maxLines = 1)
                    }
                }
            }
        }

        if (entries.isEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(20.dp),
                color = CustomColors.listItemColors.containerColor,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "当前目录为空",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "空目录会在保存后保留在项目结构与 ZIP 导出包中",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = entries,
                    key = { _, entry -> "${if (entry.isDirectory) "dir" else "file"}:${entry.path}" },
                ) { index, entry ->
                    val isSelected = !entry.isDirectory && entry.path == activeFilePath
                    val canSetEntry = !entry.isDirectory && !entry.isEntry &&
                        entry.path.endsWith(".js", ignoreCase = true)

                    Surface(
                        onClick = {
                            if (entry.isDirectory) {
                                onEnterDirectory(entry.path)
                            } else {
                                onOpenFile(entry.path)
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(),
                        shape = cardGroupItemShape(index = index, count = entries.size),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                        } else {
                            CustomColors.listItemColors.containerColor
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CardGroupIcon(
                                icon = fileTreeIcon(entry),
                                containerColor = when {
                                    entry.isDirectory -> MaterialTheme.colorScheme.secondaryContainer
                                    entry.isEntry -> MaterialTheme.colorScheme.primaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = when {
                                    entry.isDirectory -> MaterialTheme.colorScheme.onSecondaryContainer
                                    entry.isEntry -> MaterialTheme.colorScheme.onPrimaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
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
                                        text = entry.name,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (entry.isEntry) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ) {
                                            Text(
                                                text = "入口",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    if (entry.isAdded || entry.isModified) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.semanticColors.warning.container,
                                            contentColor = MaterialTheme.semanticColors.warning.foreground,
                                        ) {
                                            Text(
                                                text = if (entry.isAdded) "新增" else "已修改",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }

                                val supporting = when {
                                    entry.isDirectory && entry.nestedFileCount == 0 && entry.nestedDirCount == 0 -> "空目录"
                                    entry.isDirectory -> buildString {
                                        if (entry.nestedFileCount > 0) append("${entry.nestedFileCount} 个文件")
                                        if (entry.nestedDirCount > 0) {
                                            if (isNotEmpty()) append(" · ")
                                            append("${entry.nestedDirCount} 个子目录")
                                        }
                                        if (entry.containsEntry) {
                                            if (isNotEmpty()) append(" · ")
                                            append("含入口")
                                        }
                                    }
                                    isSelected -> "正在编辑"
                                    else -> entry.path
                                }
                                Text(
                                    text = supporting,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            ItemActionMenu(
                                actions = buildList {
                                    if (canSetEntry) {
                                        add(
                                            ItemAction(
                                                text = "设为入口文件",
                                                icon = HugeIcons.Play,
                                                enabled = !busy,
                                                onClick = { onSetEntry(entry.path) },
                                            ),
                                        )
                                    }
                                    add(
                                        ItemAction(
                                            text = "重命名 / 移动",
                                            icon = HugeIcons.Edit01,
                                            enabled = !busy,
                                            onClick = { onRequestMove(entry) },
                                        ),
                                    )
                                    add(
                                        ItemAction(
                                            text = if (entry.isDirectory) "删除目录" else "删除文件",
                                            icon = HugeIcons.Delete01,
                                            destructive = true,
                                            enabled = !busy,
                                            onClick = { onRequestDelete(entry) },
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbChip(
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled && !active,
        shape = CircleShape,
        color = if (active) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = if (label == "根目录") FontFamily.Default else FontFamily.Monospace,
            ),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

private fun fileTreeIcon(entry: ProjectDirectoryEntry): ImageVector {
    if (entry.isDirectory) return HugeIcons.Folder01
    val ext = entry.name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "js", "mjs" -> HugeIcons.JavaScript
        "json", "css", "html", "htm" -> HugeIcons.Code
        else -> HugeIcons.File01
    }
}

@Composable
private fun CreateProjectNodeSheet(
    isDirectory: Boolean,
    currentDirectory: String,
    workspace: ProjectWorkspaceDraft,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (fullPath: String) -> Unit,
) {
    var rawInput by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val resolvedPath = joinProjectPath(currentDirectory, rawInput)
    val validationError = remember(resolvedPath, workspace, isDirectory) {
        if (rawInput.isBlank()) return@remember null
        runCatching {
            if (isDirectory) {
                workspace.createDirectory(resolvedPath)
            } else {
                workspace.createFile(resolvedPath)
            }
        }.exceptionOrNull()?.message
    }
    val effectiveError = error ?: validationError
    val canSubmit = !busy && rawInput.isNotBlank() && validationError == null

    EditorSheet(
        page = 0,
        onDismiss = onDismiss,
        dismissEnabled = !busy,
        hasUnsavedChanges = rawInput.isNotEmpty(),
    ) {
        EditorPage(
            title = if (isDirectory) "新建空目录" else "新建文件",
            subtitle = if (currentDirectory.isEmpty()) "位于根目录" else "位于 $currentDirectory/",
            onCancel = onDismiss,
            cancelEnabled = !busy,
            onConfirm = {
                if (!canSubmit) return@EditorPage
                runCatching { onConfirm(resolvedPath) }
                    .onFailure { error = it.message ?: "创建失败" }
            },
            confirmEnabled = canSubmit,
            confirmText = "创建",
            cancelText = stringResource(R.string.ex_ext_cancel),
        ) {
            OutlinedTextField(
                value = rawInput,
                onValueChange = {
                    rawInput = it
                    error = null
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (isDirectory) "目录名称或相对路径" else "文件名称或相对路径") },
                placeholder = {
                    Text(
                        if (isDirectory) "assets 或 src/utils" else "helper.js 或 data/config.json",
                        fontFamily = FontFamily.Monospace,
                    )
                },
                singleLine = true,
                isError = effectiveError != null,
                supportingText = {
                    Text(
                        effectiveError ?: if (resolvedPath.isNotEmpty()) {
                            "完整路径：$resolvedPath"
                        } else {
                            "支持使用 / 创建多级路径；不能使用 manifest.json、package.json、.rikka 或 @lib"
                        },
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                shape = MaterialTheme.shapes.medium,
            )

            if (!isDirectory) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(".js", ".json", ".css", ".html").forEach { ext ->
                        FilterChip(
                            selected = rawInput.endsWith(ext, ignoreCase = true),
                            enabled = !busy,
                            onClick = {
                                val base = rawInput.trim()
                                rawInput = when {
                                    base.isEmpty() -> "untitled$ext"
                                    base.endsWith(ext, ignoreCase = true) -> base
                                    '.' in base.substringAfterLast('/') -> base.substringBeforeLast('.') + ext
                                    else -> base + ext
                                }
                                error = null
                            },
                            label = { Text(ext, fontFamily = FontFamily.Monospace) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveProjectNodeSheet(
    target: ProjectDirectoryEntry,
    workspace: ProjectWorkspaceDraft,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (destination: String) -> Unit,
) {
    var destination by remember(target.path) { mutableStateOf(target.path) }
    var error by remember { mutableStateOf<String?>(null) }

    val normalized = ProjectWorkspaceDraft.normalizeUserPath(destination)
    val validationError = remember(normalized, target.path, workspace) {
        if (normalized == target.path) return@remember null
        runCatching { workspace.move(target.path, normalized) }.exceptionOrNull()?.message
    }
    val effectiveError = error ?: validationError
    val canSubmit = !busy && normalized.isNotEmpty() && normalized != target.path && validationError == null

    val candidateFolders = remember(workspace, target.path) {
        val dirs = workspace.allDirectories
            .filter { dir ->
                dir != target.path && !dir.startsWith("${target.path}/")
            }
            .sorted()
        listOf("") + dirs
    }

    EditorSheet(
        page = 0,
        onDismiss = onDismiss,
        dismissEnabled = !busy,
        hasUnsavedChanges = normalized != target.path,
    ) {
        EditorPage(
            title = if (target.isDirectory) "重命名 / 移动目录" else "重命名 / 移动文件",
            subtitle = "原路径：${target.path}",
            onCancel = onDismiss,
            cancelEnabled = !busy,
            onConfirm = {
                if (!canSubmit) return@EditorPage
                runCatching { onConfirm(normalized) }
                    .onFailure { error = it.message ?: "移动失败" }
            },
            confirmEnabled = canSubmit,
            confirmText = "确认调整",
            cancelText = stringResource(R.string.ex_ext_cancel),
        ) {
            OutlinedTextField(
                value = destination,
                onValueChange = {
                    destination = it
                    error = null
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("目标完整路径") },
                singleLine = true,
                isError = effectiveError != null,
                supportingText = {
                    Text(
                        effectiveError
                            ?: "修改文件名即重命名，修改目录前缀即移动；不会自动改写 import 引用，请在保存前同步更新。",
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                shape = MaterialTheme.shapes.medium,
            )

            if (candidateFolders.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "快速移动到目录",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val currentBaseName = normalized.substringAfterLast('/').ifBlank { target.name }
                        val currentParent = normalized.substringBeforeLast('/', "")
                        candidateFolders.forEach { folder ->
                            FilterChip(
                                selected = currentParent == folder,
                                enabled = !busy,
                                onClick = {
                                    destination = if (folder.isEmpty()) currentBaseName else "$folder/$currentBaseName"
                                    error = null
                                },
                                label = {
                                    Text(
                                        text = if (folder.isEmpty()) "根目录" else "$folder/",
                                        fontFamily = if (folder.isEmpty()) FontFamily.Default else FontFamily.Monospace,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
