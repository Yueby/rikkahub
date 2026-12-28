package me.rerere.rikkahub.enhancement.extensions

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileView
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.GuardedModalBottomSheet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.theme.semanticColors

@Composable
internal fun HostLockedLibrariesCardGroup(
    host: InstalledExtension,
    libraryStates: List<LockedLibraryItemState>,
    busy: Boolean,
    onSwitchToEsmHint: () -> Unit,
    onRequestAddLibrary: () -> Unit,
    onRequestUpgradeLibrary: (LockedLibraryItemState) -> Unit,
    onRequestInspectSnapshot: (LockedLibrary) -> Unit,
    onRequestRemoveLibrary: (LockedLibraryItemState) -> Unit,
) {
    val clipboard = LocalClipboard.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val isEsm = host.manifest.moduleMode == ExtensionModuleMode.ESM

    CardGroup(
        title = {
            Text(
                if (libraryStates.isEmpty()) "公共库依赖" else "公共库依赖（${libraryStates.size}）",
            )
        },
    ) {
        if (!isEsm) {
            item(
                onClick = if (!busy) onSwitchToEsmHint else null,
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Package,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("仅 ESM 模块项目支持公共库") },
                supportingContent = {
                    Text("将运行模式切换为 ESM 后，可显式锁定已安装公共库并通过 @lib/<id> 导入。")
                },
            )
        } else {
            if (libraryStates.isEmpty()) {
                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Package,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    headlineContent = { Text("尚未锁定公共库") },
                    supportingContent = {
                        Text("锁定后宿主保存独立快照，源库修改或删除不会自动替换宿主依赖。")
                    },
                )
            } else {
                libraryStates.forEach { state ->
                    val locked = state.locked
                    item(
                        onClick = if (!busy) {
                            { onRequestInspectSnapshot(locked) }
                        } else null,
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Package,
                                containerColor = when (state.status) {
                                    LockedLibraryStatus.UPDATE_AVAILABLE -> MaterialTheme.semanticColors.warning.container
                                    else -> MaterialTheme.colorScheme.secondaryContainer
                                },
                                contentColor = when (state.status) {
                                    LockedLibraryStatus.UPDATE_AVAILABLE -> MaterialTheme.semanticColors.warning.foreground
                                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                        },
                        headlineContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = locked.manifest.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = "v${locked.version}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "@lib/${locked.id} · ${shortDigest(locked.digest)}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                when (state.status) {
                                    LockedLibraryStatus.UPDATE_AVAILABLE -> {
                                        val updateLabel = if (state.sameVersionDigestChanged) {
                                            "可更新 · 同版本摘要已变"
                                        } else {
                                            "可更新至 v${state.installedSource?.manifest?.version.orEmpty()}"
                                        }
                                        ReviewTagPill(text = updateLabel, highlightWarning = true)
                                    }

                                    LockedLibraryStatus.SOURCE_MISSING -> {
                                        ReviewTagPill(text = "源库已删除 · 快照仍有效")
                                    }

                                    LockedLibraryStatus.UP_TO_DATE -> {
                                        ReviewTagPill(text = "已锁定最新")
                                    }
                                }
                            }
                        },
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (state.status == LockedLibraryStatus.UPDATE_AVAILABLE) {
                                    FilledTonalButton(
                                        onClick = { onRequestUpgradeLibrary(state) },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("升级", maxLines = 1)
                                    }
                                }
                                ItemActionMenu(
                                    actions = buildList {
                                        if (state.status == LockedLibraryStatus.UPDATE_AVAILABLE) {
                                            add(
                                                ItemAction(
                                                    text = "审查并升级快照",
                                                    icon = HugeIcons.Refresh,
                                                    enabled = !busy,
                                                    onClick = { onRequestUpgradeLibrary(state) },
                                                ),
                                            )
                                        }
                                        add(
                                            ItemAction(
                                                text = "复制 @lib/${locked.id} 导入",
                                                icon = HugeIcons.Copy01,
                                                enabled = !busy,
                                                onClick = {
                                                    val snippet = "import * as lib from '@lib/${locked.id}';"
                                                    scope.launch {
                                                        clipboard.setClipEntry(
                                                            ClipEntry(ClipData.newPlainText("import", snippet)),
                                                        )
                                                        toaster.show("已复制 @lib/${locked.id} 导入语句")
                                                    }
                                                },
                                            ),
                                        )
                                        add(
                                            ItemAction(
                                                text = "查看已锁快照",
                                                icon = HugeIcons.FileView,
                                                enabled = !busy,
                                                onClick = { onRequestInspectSnapshot(locked) },
                                            ),
                                        )
                                        add(
                                            ItemAction(
                                                text = "移除依赖",
                                                icon = HugeIcons.Delete01,
                                                destructive = true,
                                                enabled = !busy,
                                                onClick = { onRequestRemoveLibrary(state) },
                                            ),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
            }

            formItem {
                FilledTonalButton(
                    onClick = onRequestAddLibrary,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = HugeIcons.Add01,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("选择并添加已安装公共库")
                }
            }
        }
    }
}

@Composable
internal fun LibraryDependentsCardGroup(
    library: InstalledExtension,
    dependents: List<InstalledExtension>,
) {
    CardGroup(
        title = {
            Text(
                if (dependents.isEmpty()) "使用此库的宿主脚本" else "使用此库的宿主脚本（${dependents.size}）",
            )
        },
    ) {
        if (dependents.isEmpty()) {
            item(
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Code,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("暂无脚本锁定此公共库") },
                supportingContent = {
                    Text("在任意 ESM 扩展脚本中添加此库后，将通过 @lib/${library.manifest.id} 使用其公开导出。")
                },
            )
        } else {
            dependents.forEach { host ->
                val locked = host.lockedLibraries[library.manifest.id]
                val outdated = locked != null && locked.digest != library.contentDigest
                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Code,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    },
                    headlineContent = {
                        Text(host.manifest.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = buildString {
                                    append(host.manifest.id)
                                    if (locked != null) {
                                        append(" · 锁定 v")
                                        append(locked.version)
                                        append(" · ")
                                        append(shortDigest(locked.digest))
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                            if (outdated) {
                                ReviewTagPill("使用旧快照（需在宿主中手动升级）", highlightWarning = true)
                            } else {
                                ReviewTagPill("已同步当前摘要")
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun LibraryPickerSheet(
    installedLibraries: List<InstalledExtension>,
    alreadyLockedIds: Set<String>,
    busy: Boolean,
    onSelect: (InstalledExtension) -> Unit,
    onDismiss: () -> Unit,
) {
    GuardedModalBottomSheet(
        dismissEnabled = !busy,
        onDismiss = onDismiss,
    ) {
        BottomSheetDefaults.DragHandle()
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .animateSheetContentHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CardGroupIcon(
                        icon = HugeIcons.Package,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "选择公共库",
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "选择后将展示库摘要、源码与风险提示，确认后才会锁定快照。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (installedLibraries.isEmpty()) {
                    CardGroup {
                        item(
                            headlineContent = { Text("尚未安装任何公共库") },
                            supportingContent = {
                                Text("请先在「扩展脚本」页面新建或导入公共库（kind: library），再返回此处添加依赖。")
                            },
                        )
                    }
                } else {
                    CardGroup {
                        installedLibraries.forEach { lib ->
                            val locked = lib.manifest.id in alreadyLockedIds
                            item(
                                onClick = if (!busy && !locked) {
                                    { onSelect(lib) }
                                } else null,
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.Package,
                                        containerColor = if (locked) {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        } else {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        },
                                        contentColor = if (locked) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                    )
                                },
                                headlineContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = lib.manifest.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Text(
                                            text = "v${lib.manifest.version}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "@lib/${lib.manifest.id} · ${shortDigest(lib.contentDigest)}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        )
                                        if (lib.manifest.description.isNotBlank()) {
                                            Text(
                                                text = lib.manifest.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                },
                                trailingContent = if (locked) {
                                    {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ) {
                                            Text(
                                                text = "已锁定",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed interface SnapshotInspectorPage {
    data object Overview : SnapshotInspectorPage
    data class FileSource(val target: SnapshotFileSourceTarget) : SnapshotInspectorPage
}

@Composable
internal fun LibrarySnapshotInspectorSheet(
    locked: LockedLibrary,
    onDismiss: () -> Unit,
) {
    val verification = remember(locked) {
        verifyLockedLibrarySnapshot(locked)
    }
    val verifiedSnapshot = (verification as? SnapshotVerificationResult.Verified)?.snapshot
    val diffs = remember(verifiedSnapshot) {
        verifiedSnapshot?.let { computeFileDiffs(emptyMap(), it.files) }.orEmpty()
    }
    var activeFile by remember(locked.id, locked.digest) {
        mutableStateOf<SnapshotFileSourceTarget?>(null)
    }
    val overviewScrollState = rememberScrollState()
    val currentPage: SnapshotInspectorPage = activeFile?.let(SnapshotInspectorPage::FileSource)
        ?: SnapshotInspectorPage.Overview

    EditorSheet(
        page = currentPage,
        onDismiss = onDismiss,
        onBack = if (activeFile != null) {
            { activeFile = null }
        } else {
            null
        },
    ) { page ->
        when (page) {
            is SnapshotInspectorPage.FileSource -> {
                EditorPage(
                    title = page.target.path.substringAfterLast('/'),
                    subtitle = "${page.target.scopeLabel} · ${page.target.path}",
                    isChild = true,
                    onCancel = { activeFile = null },
                    scrollState = null,
                    dividerScrollState = null,
                ) {
                    SnapshotFileSourceViewerContent(target = page.target)
                }
            }

            SnapshotInspectorPage.Overview -> {
                EditorPage(
                    title = locked.manifest.name,
                    subtitle = "@lib/${locked.id} · v${locked.version}",
                    onCancel = onDismiss,
                    scrollState = overviewScrollState,
                ) {
                    CardGroup(title = { Text("已锁定快照信息") }) {
                        item(
                            headlineContent = { Text("SHA-256 摘要") },
                            supportingContent = {
                                SelectionContainer {
                                    Text(
                                        text = locked.digest,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    )
                                }
                            },
                        )
                        item(
                            headlineContent = { Text("入口与文件数") },
                            supportingContent = {
                                val fileCount = verifiedSnapshot?.files?.size ?: (locked.files.size + 1)
                                Text("${locked.manifest.entry} · 共 $fileCount 个文件")
                            },
                        )
                    }

                    when (verification) {
                        is SnapshotVerificationResult.Unverified -> {
                            ReviewWarningBanner(
                                title = "无法验证已锁快照",
                                body = formatSnapshotVerificationFailureMessage(verification),
                                isError = true,
                            )
                        }

                        is SnapshotVerificationResult.Verified -> {
                            val snapshot = verification.snapshot
                            val orderedDiffs = remember(diffs, snapshot.entry) {
                                diffs.sortedWith(compareByDescending<SnapshotFileDiff> { it.path == snapshot.entry }.thenBy { it.path })
                            }
                            CardGroup(title = { Text("快照源码（${snapshot.files.size} 个文件）") }) {
                                orderedDiffs.forEachIndexed { index, diff ->
                                    formItem {
                                        ExpandableSnapshotDiffCard(
                                            diff = diff,
                                            isEntry = diff.path == snapshot.entry,
                                            defaultExpanded = index == 0,
                                            onOpenFullSource = {
                                                activeFile = SnapshotFileSourceTarget(
                                                    path = diff.path,
                                                    scopeLabel = "@lib/${snapshot.id}",
                                                    newContent = snapshot.files[diff.path],
                                                    oldContent = null,
                                                    newDigest = snapshot.digest,
                                                    oldDigest = null,
                                                    newVersion = snapshot.version,
                                                    isEntry = diff.path == snapshot.entry,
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
        }
    }
}

@Composable
internal fun HostLibrariesQuickSheet(
    host: InstalledExtension,
    libraryStates: List<LockedLibraryItemState>,
    busy: Boolean,
    onSwitchToEsmHint: () -> Unit,
    onRequestAddLibrary: () -> Unit,
    onRequestUpgradeLibrary: (LockedLibraryItemState) -> Unit,
    onRequestInspectSnapshot: (LockedLibrary) -> Unit,
    onRequestRemoveLibrary: (LockedLibraryItemState) -> Unit,
    onDismiss: () -> Unit,
) {
    GuardedModalBottomSheet(
        dismissEnabled = !busy,
        onDismiss = onDismiss,
    ) {
        BottomSheetDefaults.DragHandle()
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp)
                .animateSheetContentHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HostLockedLibrariesCardGroup(
                host = host,
                libraryStates = libraryStates,
                busy = busy,
                onSwitchToEsmHint = {
                    onDismiss()
                    onSwitchToEsmHint()
                },
                onRequestAddLibrary = {
                    onDismiss()
                    onRequestAddLibrary()
                },
                onRequestUpgradeLibrary = { state ->
                    onDismiss()
                    onRequestUpgradeLibrary(state)
                },
                onRequestInspectSnapshot = { locked ->
                    onDismiss()
                    onRequestInspectSnapshot(locked)
                },
                onRequestRemoveLibrary = { state ->
                    onDismiss()
                    onRequestRemoveLibrary(state)
                },
            )
        }
    }
}
