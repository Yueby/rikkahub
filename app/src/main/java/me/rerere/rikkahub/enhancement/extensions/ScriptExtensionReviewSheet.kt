package me.rerere.rikkahub.enhancement.extensions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.CheckmarkCircle02
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FileView
import me.rerere.hugeicons.stroke.GlobalRefresh
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Shield01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.ui.components.DotLoading
import me.rerere.ui.theme.semanticColors
import java.text.NumberFormat
import java.util.Locale

internal data class SnapshotFileSourceTarget(
    val path: String,
    val scopeLabel: String,
    val newContent: String?,
    val oldContent: String?,
    val newDigest: String?,
    val oldDigest: String?,
    val newVersion: String? = null,
    val oldVersion: String? = null,
    val isEntry: Boolean = false,
    val redacted: Boolean = false,
    val oldUnavailableNote: String? = null,
) {
    val hasBothVersions: Boolean
        get() = newContent != null && oldContent != null && newContent != oldContent
}

private sealed interface ReviewSheetPage {
    data object Overview : ReviewSheetPage
    data class FileSource(val target: SnapshotFileSourceTarget) : ReviewSheetPage
}

@Composable
internal fun ExtensionImportReviewSheet(
    summary: ExtensionReviewSummary,
    duplicateExisting: InstalledExtension? = null,
    busy: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (confirmedDigest: String) -> Unit,
) {
    val preview = summary.preview
    val manifest = preview.manifest
    val isLibrary = manifest.kind == ExtensionKind.LIBRARY
    var acknowledged by remember(preview.contentDigest, summary.current?.revision) { mutableStateOf(false) }
    var activeFile by remember(preview.contentDigest, summary.current?.revision) {
        mutableStateOf<SnapshotFileSourceTarget?>(null)
    }
    var packageFilesExpanded by remember(preview.contentDigest, summary.current?.revision) {
        mutableStateOf(false)
    }
    val scrollState = rememberScrollState()

    val blockedByDuplicate = !summary.isUpdate && duplicateExisting != null
    val needsAck = summary.requiresExplicitAck
    val canConfirm = !busy && !blockedByDuplicate && (!needsAck || acknowledged)

    val title = when {
        summary.isUpdate && isLibrary -> "确认更新公共库"
        summary.isUpdate -> "确认更新扩展"
        isLibrary -> "确认导入公共库"
        else -> "确认导入扩展"
    }
    val subtitle = buildString {
        append(manifest.name)
        append(" · ")
        if (summary.isUpdate && summary.current != null) {
            val oldVer = summary.current.manifest.version
            if (oldVer == manifest.version) {
                append("v${manifest.version}（内容摘要变更）")
            } else {
                append("v$oldVer → v${manifest.version}")
            }
        } else {
            append("v${manifest.version}")
        }
    }

    val currentPage: ReviewSheetPage = activeFile?.let(ReviewSheetPage::FileSource) ?: ReviewSheetPage.Overview

    EditorSheet(
        page = currentPage,
        onDismiss = onDismiss,
        onBack = if (activeFile != null) {
            { activeFile = null }
        } else {
            null
        },
        dismissEnabled = !busy,
        hasUnsavedChanges = false,
    ) { page ->
        when (page) {
            is ReviewSheetPage.FileSource -> {
                EditorPage(
                    title = page.target.path.substringAfterLast('/'),
                    subtitle = "${page.target.scopeLabel} · ${page.target.path}",
                    isChild = true,
                    onCancel = { activeFile = null },
                    cancelEnabled = !busy,
                    scrollState = null,
                    dividerScrollState = null,
                ) {
                    SnapshotFileSourceViewerContent(target = page.target)
                }
            }

            ReviewSheetPage.Overview -> EditorPage(
                title = title,
                subtitle = subtitle,
                onCancel = onDismiss,
                cancelEnabled = !busy,
                onConfirm = {
                    if (canConfirm) onConfirm(preview.contentDigest)
                },
                confirmEnabled = canConfirm,
                confirmText = when {
                    busy -> "处理中…"
                    summary.isUpdate -> "确认更新"
                    else -> "确认导入"
                },
                cancelText = stringResource(R.string.ex_ext_cancel),
                scrollState = scrollState,
            ) {
            if (blockedByDuplicate) {
                ReviewWarningBanner(
                    title = "已存在同 ID 扩展",
                    body = "当前已安装「${duplicateExisting.manifest.name}」（${manifest.id}）。请先删除旧版本后再导入，或在详情页通过更新链接升级。",
                    isError = true,
                )
            }

            if (summary.hasPermissionExpansion || summary.hasCapabilityExpansion) {
                val reasons = buildList {
                    if (summary.addedKvPermission) add("新增本地 KV 存储权限")
                    if (summary.addedDomains.isNotEmpty()) {
                        add("新增网络域名：${summary.addedDomains.joinToString(", ")}")
                    }
                    if (summary.addedImageDomains.isNotEmpty()) {
                        add("新增可信图片域名：${summary.addedImageDomains.joinToString(", ")}")
                    }
                    if (summary.addedBackgroundHttp) {
                        add("新增回复后后台联网权限")
                    }
                    if (summary.addedCapabilities.isNotEmpty()) {
                        add("新增扩展能力：${summary.addedCapabilities.joinToString(", ") { capabilityLabel(it) }}")
                    }
                }
                ReviewWarningBanner(
                    title = if (summary.isUpdate) "此更新请求了新增权限或能力" else "此扩展请求了以下权限或能力",
                    body = reasons.joinToString("；") + "。请核对来源可信后再授权。",
                    isError = summary.isUpdate && summary.hasPermissionExpansion,
                )
            }

            CardGroup(title = { Text("项目摘要") }) {
                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = if (isLibrary) HugeIcons.Package else HugeIcons.Code,
                            containerColor = if (isLibrary) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (isLibrary) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                        )
                    },
                    headlineContent = {
                        Text(manifest.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = buildString {
                                    append(if (isLibrary) "公共库" else "扩展脚本")
                                    append(" · ")
                                    append(if (manifest.moduleMode == ExtensionModuleMode.ESM) "ESM" else "Classic")
                                    append(" · 入口 ")
                                    append(manifest.entry)
                                    append(" · 共 ")
                                    append(summary.fileCount)
                                    append(" 个文件")
                                    if (summary.directoryCount > 0) {
                                        append(" / ")
                                        append(summary.directoryCount)
                                        append(" 个空目录")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (manifest.description.isNotBlank()) {
                                Text(
                                    text = manifest.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                )

                item(
                    headlineContent = { Text("标识与内容摘要（SHA-256）") },
                    supportingContent = {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "ID: ${manifest.id}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                                if (summary.isUpdate && summary.current != null) {
                                    Text(
                                        text = "旧摘要: ${shortDigest(summary.current.contentDigest)}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "新摘要: ${preview.contentDigest}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                            }
                        }
                    },
                )
            }

            if (!isLibrary) {
                CardGroup(title = { Text("能力与权限") }) {
                    if (manifest.capabilities.isNotEmpty()) {
                        formItem(headlineContent = { Text("声明能力") }) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                manifest.capabilities.sortedBy { it.name }.forEach { cap ->
                                    val isNew = cap in summary.addedCapabilities && summary.isUpdate
                                    ReviewTagPill(
                                        text = if (isNew) "${capabilityLabel(cap)} · 新增" else capabilityLabel(cap),
                                        highlightWarning = isNew,
                                    )
                                }
                            }
                        }
                    }

                    item(
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Database02,
                                containerColor = if (manifest.permissions.kv) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = if (manifest.permissions.kv) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text("本地 KV 存储") },
                        supportingContent = {
                            Text(
                                when {
                                    summary.addedKvPermission && summary.isUpdate -> "本次更新新增申请本地键值存储权限"
                                    manifest.permissions.kv -> "允许读写本扩展隔离的 KV 数据"
                                    else -> "未申请"
                                },
                            )
                        },
                        trailingContent = if (summary.addedKvPermission && summary.isUpdate) {
                            { ReviewTagPill("新增", highlightWarning = true) }
                        } else null,
                    )

                    item(
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Internet,
                                containerColor = if (manifest.permissions.allowedDomains.isNotEmpty()) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = if (manifest.permissions.allowedDomains.isNotEmpty()) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text("允许访问的网络域名") },
                        supportingContent = {
                            val domains = manifest.permissions.allowedDomains
                            if (domains.isEmpty()) {
                                Text("未申请网络访问权限")
                            } else {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(top = 4.dp),
                                ) {
                                    domains.forEach { domain ->
                                        val isNew = domain in summary.addedDomains && summary.isUpdate
                                        ReviewTagPill(
                                            text = if (isNew) "$domain · 新增" else domain,
                                            monospace = true,
                                            highlightError = isNew || !summary.isUpdate,
                                        )
                                    }
                                }
                            }
                        },
                    )

                    item(
                        leadingContent = {
                            val hasImageDomains = manifest.permissions.allowedImageDomains.isNotEmpty()
                            CardGroupIcon(
                                icon = HugeIcons.Image02,
                                containerColor = if (hasImageDomains) {
                                    MaterialTheme.semanticColors.warning.container
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = if (hasImageDomains) {
                                    MaterialTheme.semanticColors.warning.foreground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text("可信图片域名（KV/卡片外链图）") },
                        supportingContent = {
                            val imageDomains = manifest.permissions.allowedImageDomains
                            if (imageDomains.isEmpty()) {
                                Text("未申请")
                            } else {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(top = 4.dp),
                                ) {
                                    imageDomains.forEach { domain ->
                                        val isNew = domain in summary.addedImageDomains && summary.isUpdate
                                        ReviewTagPill(
                                            text = if (isNew) "$domain · 新增" else domain,
                                            monospace = true,
                                            highlightWarning = isNew || !summary.isUpdate,
                                        )
                                    }
                                }
                            }
                        },
                    )

                    item(
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.GlobalRefresh,
                                containerColor = if (manifest.permissions.allowBackgroundHttp) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = if (manifest.permissions.allowBackgroundHttp) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text("回复后后台联网") },
                        supportingContent = {
                            Text(
                                when {
                                    summary.addedBackgroundHttp && summary.isUpdate ->
                                        "本次更新新增申请在回复结束后静默请求白名单域名（每轮最多 2 次）"
                                    manifest.permissions.allowBackgroundHttp ->
                                        "允许在回复结束后静默请求白名单域名（每轮最多 2 次）"
                                    else -> "未申请"
                                },
                            )
                        },
                        trailingContent = when {
                            summary.addedBackgroundHttp && summary.isUpdate -> {
                                { ReviewTagPill("新增", highlightError = true) }
                            }
                            manifest.permissions.allowBackgroundHttp && !summary.isUpdate -> {
                                { ReviewTagPill("已申请", highlightError = true) }
                            }
                            else -> null
                        },
                    )
                }
            }

            val verifiedPackage = (summary.previewSnapshot as? SnapshotVerificationResult.Verified)?.snapshot
            val verifiedCurrentPackage = (summary.currentSnapshot as? SnapshotVerificationResult.Verified)?.snapshot
            val packageScopeLabel = if (isLibrary) "@lib/${manifest.id}" else manifest.id
            CardGroup(title = { Text(if (isLibrary) "公共库源码核对" else "包内源码核对") }) {
                when (val pkgResult = summary.previewSnapshot) {
                    is SnapshotVerificationResult.Unverified -> {
                        formItem {
                            ReviewWarningBanner(
                                title = "无法验证包内源码摘要",
                                body = formatSnapshotVerificationFailureMessage(pkgResult),
                                isError = true,
                            )
                        }
                    }

                    is SnapshotVerificationResult.Verified -> {
                        val pkgSnapshot = pkgResult.snapshot
                        item(
                            onClick = { packageFilesExpanded = !packageFilesExpanded },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.FileView,
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                            headlineContent = { Text("按文件查阅全部源码（${pkgSnapshot.files.size} 个文件）") },
                            supportingContent = {
                                Text(
                                    if (summary.isUpdate && summary.previewFileDiffs.isNotEmpty()) {
                                        "含 ${summary.previewFileDiffs.size} 个变更文件 · 默认折叠，按需展开预览或查阅全文"
                                    } else {
                                        "默认折叠预览 · 点击展开按文件查阅完整源码"
                                    },
                                )
                            },
                            trailingContent = {
                                Icon(
                                    imageVector = if (packageFilesExpanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                        if (packageFilesExpanded) {
                            val diffsByPath = summary.previewFileDiffs.associateBy { it.path }
                            val orderedPaths = buildList {
                                addAll(summary.previewFileDiffs.map { it.path })
                                pkgSnapshot.sortedPaths.forEach { path ->
                                    if (path !in diffsByPath) add(path)
                                }
                            }
                            orderedPaths.forEach { path ->
                                val diff = diffsByPath[path]
                                val target = SnapshotFileSourceTarget(
                                    path = path,
                                    scopeLabel = packageScopeLabel,
                                    newContent = pkgSnapshot.files[path],
                                    oldContent = verifiedCurrentPackage?.files?.get(path),
                                    newDigest = verifiedPackage?.digest,
                                    oldDigest = verifiedCurrentPackage?.digest,
                                    newVersion = verifiedPackage?.version,
                                    oldVersion = verifiedCurrentPackage?.version,
                                    isEntry = path == pkgSnapshot.entry,
                                )
                                formItem {
                                    if (diff != null) {
                                        ExpandableSnapshotDiffCard(
                                            diff = diff,
                                            isEntry = path == pkgSnapshot.entry,
                                            defaultExpanded = false,
                                            onOpenFullSource = { activeFile = target },
                                        )
                                    } else {
                                        SnapshotUnchangedFileRow(
                                            path = path,
                                            lineCount = countLogicalLines(pkgSnapshot.files[path]),
                                            isEntry = path == pkgSnapshot.entry,
                                            onOpenFullSource = { activeFile = target },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (summary.libraryChanges.isNotEmpty()) {
                ReviewWarningBanner(
                    title = "包含已锁定的公共库快照",
                    body = "公共库与宿主脚本在同一 QuickJS 实例中运行，共享宿主本次调用获准的权限和数据。请核对以下每个库的 ID、版本和摘要。",
                )

                CardGroup(title = { Text("锁定公共库（${summary.libraryChanges.size}）") }) {
                    summary.libraryChanges.forEach { entry ->
                        formItem {
                            ReviewLibraryEntryCard(
                                entry = entry,
                                onOpenFileSource = { activeFile = it },
                            )
                        }
                    }
                }
            }

            if (needsAck && !blockedByDuplicate) {
                CardGroup {
                    switchItem(
                        checked = acknowledged,
                        onCheckedChange = { acknowledged = it },
                        enabled = !busy,
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Shield01,
                                containerColor = if (acknowledged) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.semanticColors.warning.container
                                },
                                contentColor = if (acknowledged) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.semanticColors.warning.foreground
                                },
                            )
                        },
                        headlineContent = { Text("我已核对权限与依赖摘要") },
                        supportingContent = {
                            Text(
                                if (summary.isUpdate) {
                                    "确认允许本次更新涉及的权限、能力及公共库变更"
                                } else {
                                    "确认信任此扩展及其包含的权限和公共库快照"
                                },
                            )
                        },
                    )
                }
            }

            if (errorMessage != null) {
                ReviewWarningBanner(
                    title = "操作失败",
                    body = errorMessage,
                    isError = true,
                )
            }
            }
        }
    }
}

@Composable
internal fun LibraryLockReviewSheet(
    host: InstalledExtension,
    review: LibrarySnapshotReview,
    busy: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (reviewedDigest: String) -> Unit,
) {
    var acknowledged by remember(review.libraryId, review.newDigest) { mutableStateOf(false) }
    var activeFile by remember(review.libraryId, review.newDigest, review.oldDigest) {
        mutableStateOf<SnapshotFileSourceTarget?>(null)
    }
    var unchangedExpanded by remember(review.libraryId, review.newDigest) { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val hostPerms = host.manifest.permissions
    val targetVerified = review.targetSnapshot as? SnapshotVerificationResult.Verified
    val previousVerified = review.previousSnapshot as? SnapshotVerificationResult.Verified
    val canConfirm = !busy && acknowledged && targetVerified != null
    val currentPage: ReviewSheetPage = activeFile?.let(ReviewSheetPage::FileSource) ?: ReviewSheetPage.Overview

    EditorSheet(
        page = currentPage,
        onDismiss = onDismiss,
        onBack = if (activeFile != null) {
            { activeFile = null }
        } else {
            null
        },
        dismissEnabled = !busy,
        hasUnsavedChanges = false,
    ) { page ->
        when (page) {
            is ReviewSheetPage.FileSource -> {
                EditorPage(
                    title = page.target.path.substringAfterLast('/'),
                    subtitle = "${page.target.scopeLabel} · ${page.target.path}",
                    isChild = true,
                    onCancel = { activeFile = null },
                    cancelEnabled = !busy,
                    scrollState = null,
                    dividerScrollState = null,
                ) {
                    SnapshotFileSourceViewerContent(target = page.target)
                }
            }

            ReviewSheetPage.Overview -> EditorPage(
                title = if (review.isUpgrade) "确认升级公共库" else "确认添加公共库",
                subtitle = "${review.name} · @lib/${review.libraryId}",
                onCancel = onDismiss,
                cancelEnabled = !busy,
                onConfirm = {
                    if (canConfirm) onConfirm(review.newDigest)
                },
                confirmEnabled = canConfirm,
                confirmText = when {
                    busy -> "锁定中…"
                    review.isUpgrade -> "确认升级快照"
                    else -> "确认锁定快照"
                },
                cancelText = stringResource(R.string.ex_ext_cancel),
                scrollState = scrollState,
            ) {
            val hostRiskSummary = buildList {
                if (hostPerms.kv) add("宿主已启用 KV 本地存储权限")
                if (hostPerms.allowedDomains.isNotEmpty()) {
                    add("宿主可访问域名：${hostPerms.allowedDomains.joinToString(", ")}")
                }
                if (hostPerms.allowedImageDomains.isNotEmpty()) {
                    add("宿主可信图片域名：${hostPerms.allowedImageDomains.joinToString(", ")}")
                }
                if (hostPerms.allowBackgroundHttp) {
                    add("宿主已启用回复后后台联网权限")
                }
                if (isEmpty()) add("宿主暂未开启 KV、图片域名或网络权限，但库仍可读取本次调用传入的参数与上下文")
            }.joinToString("；")

            ReviewWarningBanner(
                title = "公共库共享宿主权限与数据风险",
                body = "公共库将与宿主「${host.manifest.name}」在同一个 QuickJS 实例中执行，可使用宿主本次调用获准的能力与数据（$hostRiskSummary）。添加或升级后将锁定当前源码快照，后续修改源库不会自动覆盖。",
                isError = hostPerms.allowedDomains.isNotEmpty() || hostPerms.allowBackgroundHttp,
            )

            CardGroup(title = { Text("公共库与快照摘要") }) {
                item(
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.Package,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                    headlineContent = { Text(review.name) },
                    supportingContent = {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "库 ID：${review.libraryId}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                                Text(
                                    text = "导入入口：@lib/${review.libraryId}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (review.description.isNotBlank()) {
                                    Text(
                                        text = review.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    },
                )

                item(
                    headlineContent = { Text("版本与入口") },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val versionLine = if (review.isUpgrade) {
                                "v${review.oldVersion} → v${review.newVersion}"
                            } else {
                                "v${review.newVersion}"
                            }
                            Text(
                                text = versionLine,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            )
                            if (review.sameVersionDigestChanged) {
                                ReviewTagPill(
                                    text = "版本号未变，但源码摘要已发生变化",
                                    highlightWarning = true,
                                )
                            }
                            val entryLine = if (review.oldEntry != null && review.oldEntry != review.newEntry) {
                                "入口文件：${review.oldEntry} → ${review.newEntry}"
                            } else {
                                "入口文件：${review.newEntry}"
                            }
                            Text(
                                text = entryLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )

                item(
                    headlineContent = { Text("快照摘要（SHA-256）") },
                    supportingContent = {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (review.oldDigest != null) {
                                    Text(
                                        text = "当前已锁：${review.oldDigest}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (review.isUpgrade) "升级目标：${review.newDigest}" else review.newDigest,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                            }
                        }
                    },
                )
            }

            CardGroup(
                title = {
                    Text(
                        if (review.isUpgrade) {
                            "源码变更差异（${review.fileDiffs.size} 个文件）"
                        } else {
                            "公共库文件预览（${review.fileDiffs.size} 个文件）"
                        },
                    )
                },
            ) {
                when (val targetResult = review.targetSnapshot) {
                    is SnapshotVerificationResult.Unverified -> {
                        formItem {
                            ReviewWarningBanner(
                                title = "无法验证目标公共库快照",
                                body = formatSnapshotVerificationFailureMessage(targetResult),
                                isError = true,
                            )
                        }
                    }

                    is SnapshotVerificationResult.Verified -> {
                        val targetSnap = targetResult.snapshot
                        val prevSnap = previousVerified?.snapshot
                        val prevFailure = review.previousSnapshot as? SnapshotVerificationResult.Unverified
                        if (prevFailure != null) {
                            formItem {
                                ReviewWarningBanner(
                                    title = "原已锁快照校验失败",
                                    body = formatSnapshotVerificationFailureMessage(prevFailure),
                                )
                            }
                        }

                        if (review.fileDiffs.isEmpty() && review.addedDirectories.isEmpty() && review.removedDirectories.isEmpty()) {
                            item(
                                headlineContent = { Text("文件源码无变化") },
                                supportingContent = { Text("仅清单元数据（名称、版本或描述等）发生变更，可在下方按文件查阅完整源码。") },
                            )
                        } else {
                            review.fileDiffs.forEachIndexed { index, diff ->
                                formItem {
                                    ExpandableSnapshotDiffCard(
                                        diff = diff,
                                        isEntry = diff.path == review.newEntry,
                                        defaultExpanded = index == 0,
                                        onOpenFullSource = {
                                            activeFile = SnapshotFileSourceTarget(
                                                path = diff.path,
                                                scopeLabel = "@lib/${review.libraryId}",
                                                newContent = targetSnap.files[diff.path],
                                                oldContent = prevSnap?.files?.get(diff.path),
                                                newDigest = targetSnap.digest,
                                                oldDigest = prevSnap?.digest,
                                                newVersion = targetSnap.version,
                                                oldVersion = prevSnap?.version,
                                                isEntry = diff.path == targetSnap.entry,
                                            )
                                        },
                                    )
                                }
                            }
                            if (review.addedDirectories.isNotEmpty() || review.removedDirectories.isNotEmpty()) {
                                item(
                                    headlineContent = { Text("空目录变更") },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            review.addedDirectories.forEach {
                                                Text(
                                                    text = "+ $it/",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = MaterialTheme.semanticColors.success.foreground,
                                                )
                                            }
                                            review.removedDirectories.forEach {
                                                Text(
                                                    text = "- $it/",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }

                        if (review.unchangedPaths.isNotEmpty()) {
                            item(
                                onClick = { unchangedExpanded = !unchangedExpanded },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.FileView,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                headlineContent = { Text("未变更文件（${review.unchangedPaths.size} 个）") },
                                supportingContent = { Text("点击展开并按文件查阅目标快照中的完整源码") },
                                trailingContent = {
                                    Icon(
                                        imageVector = if (unchangedExpanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                            if (unchangedExpanded) {
                                review.unchangedPaths.forEach { path ->
                                    formItem {
                                        SnapshotUnchangedFileRow(
                                            path = path,
                                            lineCount = countLogicalLines(targetSnap.files[path]),
                                            isEntry = path == targetSnap.entry,
                                            onOpenFullSource = {
                                                activeFile = SnapshotFileSourceTarget(
                                                    path = path,
                                                    scopeLabel = "@lib/${review.libraryId}",
                                                    newContent = targetSnap.files[path],
                                                    oldContent = prevSnap?.files?.get(path),
                                                    newDigest = targetSnap.digest,
                                                    oldDigest = prevSnap?.digest,
                                                    newVersion = targetSnap.version,
                                                    oldVersion = prevSnap?.version,
                                                    isEntry = path == targetSnap.entry,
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

            CardGroup {
                switchItem(
                    checked = acknowledged,
                    onCheckedChange = { acknowledged = it },
                    enabled = !busy,
                    leadingContent = {
                        CardGroupIcon(
                            icon = if (acknowledged) HugeIcons.CheckmarkCircle02 else HugeIcons.Shield01,
                            containerColor = if (acknowledged) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.semanticColors.warning.container
                            },
                            contentColor = if (acknowledged) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.semanticColors.warning.foreground
                            },
                        )
                    },
                    headlineContent = { Text("我已核对库摘要与代码差异") },
                    supportingContent = { Text("确认信任此版本并允许在宿主运行时中调用 @lib/${review.libraryId}") },
                )
            }

            if (errorMessage != null) {
                ReviewWarningBanner(
                    title = "锁定失败",
                    body = errorMessage,
                    isError = true,
                )
            }
            }
        }
    }
}

@Composable
private fun ReviewLibraryEntryCard(
    entry: ReviewLibraryEntry,
    onOpenFileSource: (SnapshotFileSourceTarget) -> Unit,
) {
    var expanded by remember(entry.id, entry.newDigest, entry.oldDigest) { mutableStateOf(false) }
    val newSnap = (entry.newSnapshot as? SnapshotVerificationResult.Verified)?.snapshot
    val oldSnap = (entry.oldSnapshot as? SnapshotVerificationResult.Verified)?.snapshot
    val newFailure = entry.newSnapshot as? SnapshotVerificationResult.Unverified
    val oldFailure = entry.oldSnapshot as? SnapshotVerificationResult.Unverified
    val inspectableSnap = newSnap ?: oldSnap
    val hasInspectableContent = entry.fileDiffs.isNotEmpty() || inspectableSnap != null ||
        newFailure != null || oldFailure != null
    val statusLabel = when {
        entry.sameVersionDigestChanged -> "同版本摘要变更"
        entry.changeKind == ReviewLibraryChangeKind.ADDED -> "新增依赖"
        entry.changeKind == ReviewLibraryChangeKind.UPDATED -> "快照已更新"
        entry.changeKind == ReviewLibraryChangeKind.REMOVED -> "已移除"
        else -> "未变更"
    }
    val highlightWarning = entry.changeKind == ReviewLibraryChangeKind.ADDED ||
        entry.changeKind == ReviewLibraryChangeKind.UPDATED

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = hasInspectableContent) { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ReviewTagPill(
                        text = statusLabel,
                        highlightWarning = highlightWarning,
                    )
                }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "@lib/${entry.id} · " + when {
                                entry.oldVersion != null && entry.newVersion != null && entry.oldVersion != entry.newVersion ->
                                    "v${entry.oldVersion} → v${entry.newVersion}"
                                entry.newVersion != null -> "v${entry.newVersion}"
                                else -> "v${entry.oldVersion.orEmpty()}"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (entry.oldDigest != null && entry.newDigest != null && entry.oldDigest != entry.newDigest) {
                            Text(
                                text = "摘要：${shortDigest(entry.oldDigest)} → ${shortDigest(entry.newDigest)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (entry.newDigest != null) {
                            Text(
                                text = "摘要：${entry.newDigest}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (hasInspectableContent) {
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (newFailure != null) {
                    ReviewWarningBanner(
                        title = "无法验证目标公共库快照",
                        body = formatSnapshotVerificationFailureMessage(newFailure),
                        isError = true,
                    )
                }
                if (oldFailure != null && newSnap == null) {
                    ReviewWarningBanner(
                        title = "无法验证原公共库快照",
                        body = formatSnapshotVerificationFailureMessage(oldFailure),
                        isError = true,
                    )
                }
                val diffPaths = entry.fileDiffs.mapTo(mutableSetOf()) { it.path }
                entry.fileDiffs.forEachIndexed { idx, diff ->
                    ExpandableSnapshotDiffCard(
                        diff = diff,
                        isEntry = diff.path == (newSnap?.entry ?: oldSnap?.entry),
                        defaultExpanded = idx == 0,
                        onOpenFullSource = {
                            onOpenFileSource(
                                SnapshotFileSourceTarget(
                                    path = diff.path,
                                    scopeLabel = "@lib/${entry.id}",
                                    newContent = newSnap?.files?.get(diff.path),
                                    oldContent = oldSnap?.files?.get(diff.path),
                                    newDigest = newSnap?.digest,
                                    oldDigest = oldSnap?.digest,
                                    newVersion = newSnap?.version,
                                    oldVersion = oldSnap?.version,
                                    isEntry = diff.path == (newSnap?.entry ?: oldSnap?.entry),
                                ),
                            )
                        },
                    )
                }
                val unchangedPaths = inspectableSnap?.sortedPaths.orEmpty().filter { it !in diffPaths }
                unchangedPaths.forEach { path ->
                    SnapshotUnchangedFileRow(
                        path = path,
                        lineCount = countLogicalLines(inspectableSnap?.files?.get(path)),
                        isEntry = path == inspectableSnap?.entry,
                        onOpenFullSource = {
                            onOpenFileSource(
                                SnapshotFileSourceTarget(
                                    path = path,
                                    scopeLabel = "@lib/${entry.id}",
                                    newContent = newSnap?.files?.get(path),
                                    oldContent = oldSnap?.files?.get(path),
                                    newDigest = newSnap?.digest,
                                    oldDigest = oldSnap?.digest,
                                    newVersion = newSnap?.version,
                                    oldVersion = oldSnap?.version,
                                    isEntry = path == inspectableSnap?.entry,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ExpandableSnapshotDiffCard(
    diff: SnapshotFileDiff,
    defaultExpanded: Boolean = false,
    isEntry: Boolean = false,
    onOpenFullSource: (() -> Unit)? = null,
) {
    var expanded by remember(diff.path, diff.kind) { mutableStateOf(defaultExpanded) }
    val semantic = MaterialTheme.semanticColors
    val badgeText: String
    val badgeBg: Color
    val badgeFg: Color
    when (diff.kind) {
        SnapshotFileChangeKind.ADDED -> {
            badgeText = "新增"
            badgeBg = semantic.success.container
            badgeFg = semantic.success.foreground
        }
        SnapshotFileChangeKind.MODIFIED -> {
            badgeText = "修改"
            badgeBg = semantic.warning.container
            badgeFg = semantic.warning.foreground
        }
        SnapshotFileChangeKind.REMOVED -> {
            badgeText = "删除"
            badgeBg = MaterialTheme.colorScheme.errorContainer
            badgeFg = MaterialTheme.colorScheme.onErrorContainer
        }
    }
    val lineSummary = when (diff.kind) {
        SnapshotFileChangeKind.ADDED -> "${formatLineCount(diff.newLineCount)} 行"
        SnapshotFileChangeKind.REMOVED -> "原 ${formatLineCount(diff.oldLineCount)} 行"
        SnapshotFileChangeKind.MODIFIED -> "${formatLineCount(diff.oldLineCount)} → ${formatLineCount(diff.newLineCount)} 行"
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.File01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = diff.path,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = badgeBg,
                    contentColor = badgeFg,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                if (isEntry) {
                    ReviewTagPill(text = "入口")
                }
                Text(
                    text = lineSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (onOpenFullSource != null) {
                    SnapshotOpenFullSourceChip(onClick = onOpenFullSource)
                }
            }
        }

        AnimatedVisibility(visible = expanded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (diff.diffLines.isEmpty()) {
                        Text(
                            text = "（空文件）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                diff.diffLines.forEach { line ->
                                    val lineBg = when (line.prefix) {
                                        '+' -> semantic.success.container.copy(alpha = 0.45f)
                                        '-' -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                                        else -> Color.Transparent
                                    }
                                    val lineColor = when (line.prefix) {
                                        '+' -> semantic.success.foreground
                                        '-' -> MaterialTheme.colorScheme.error
                                        '@' -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(lineBg, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = if (line.prefix == '@') line.text else "${line.prefix} ${line.text}",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                lineHeight = 16.sp,
                                            ),
                                            color = lineColor,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (diff.truncated) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "已预览前 ${diff.diffLines.size} 行（默认截断）",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (onOpenFullSource != null) {
                                Text(
                                    text = "查阅全部源码",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(onClick = onOpenFullSource)
                                        .padding(horizontal = 6.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SnapshotUnchangedFileRow(
    path: String,
    lineCount: Int,
    isEntry: Boolean = false,
    badgeLabel: String? = null,
    redacted: Boolean = false,
    onOpenFullSource: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenFullSource)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = HugeIcons.File01,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = path,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (isEntry) {
                    ReviewTagPill(text = "入口")
                }
                if (badgeLabel != null) {
                    ReviewTagPill(text = badgeLabel)
                }
                if (redacted) {
                    ReviewTagPill(text = "已脱敏", highlightWarning = true)
                }
                Text(
                    text = "${formatLineCount(lineCount)} 行",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SnapshotOpenFullSourceChip(onClick = onOpenFullSource)
    }
}

@Composable
internal fun SnapshotOpenFullSourceChip(
    onClick: () -> Unit,
    label: String = "全部源码",
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = HugeIcons.FileView,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }
    }
}

private enum class SourceViewerMode(val label: String) {
    NEW_SOURCE("新版本源码"),
    OLD_SOURCE("旧版本源码"),
    FULL_DIFF("完整差异"),
}

@Composable
internal fun ColumnScope.SnapshotFileSourceViewerContent(
    target: SnapshotFileSourceTarget,
) {
    val semantic = MaterialTheme.semanticColors
    val initialMode = remember(target.path, target.newDigest, target.oldDigest) {
        when {
            target.newContent != null -> SourceViewerMode.NEW_SOURCE
            target.oldContent != null -> SourceViewerMode.OLD_SOURCE
            else -> SourceViewerMode.NEW_SOURCE
        }
    }
    var mode by remember(target.path, target.newDigest, target.oldDigest) {
        mutableStateOf(initialMode)
    }
    var pageIndex by remember(target.path, target.newDigest, target.oldDigest, mode) {
        mutableIntStateOf(0)
    }

    val activeDigest = when (mode) {
        SourceViewerMode.OLD_SOURCE -> target.oldDigest ?: target.newDigest
        else -> target.newDigest ?: target.oldDigest
    }
    val activeVersion = when (mode) {
        SourceViewerMode.OLD_SOURCE -> target.oldVersion
        else -> target.newVersion ?: target.oldVersion
    }

    // 校验与元数据头
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = semantic.success.container,
                    contentColor = semantic.success.foreground,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.CheckmarkCircle02,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = if (activeDigest != null) "摘要已校验 · ${shortDigest(activeDigest)}" else "摘要已校验",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                        )
                    }
                }
                if (activeVersion != null) {
                    ReviewTagPill(text = "v$activeVersion")
                }
                if (target.isEntry) {
                    ReviewTagPill(text = "入口")
                }
                if (target.redacted) {
                    ReviewTagPill(text = "已脱敏", highlightWarning = true)
                }
            }
            Text(
                text = target.path,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = Int.MAX_VALUE,
            )
            if (target.oldUnavailableNote != null) {
                Text(
                    text = target.oldUnavailableNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (target.hasBothVersions) {
        ConnectedChoiceButtons(
            options = SourceViewerMode.entries,
            selected = mode,
            onSelect = { mode = it },
            minHeight = 38.dp,
        ) { option, selected ->
            ConnectedChoiceLabel(
                text = option.label,
                selected = selected,
            )
        }
    }

    val diffComputation by produceState<FullDiffComputation?>(
        initialValue = null,
        key1 = mode,
        key2 = target.oldContent,
        key3 = target.newContent,
    ) {
        if (mode != SourceViewerMode.FULL_DIFF || target.oldContent == null || target.newContent == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            computeFullDiffLines(target.oldContent, target.newContent)
        }
    }

    val sourcePage = remember(mode, pageIndex, target.newContent, target.oldContent, diffComputation) {
        when (mode) {
            SourceViewerMode.NEW_SOURCE -> paginateSourceLines(target.newContent.orEmpty(), pageIndex)
            SourceViewerMode.OLD_SOURCE -> paginateSourceLines(target.oldContent.orEmpty(), pageIndex)
            SourceViewerMode.FULL_DIFF -> diffComputation?.let {
                if (it.tooLargeForUnifiedDiff) null else paginateDiffLines(it.lines, pageIndex)
            }
        }
    }

    val isLoadingDiff = mode == SourceViewerMode.FULL_DIFF && diffComputation == null
    val tooLargeForDiff = mode == SourceViewerMode.FULL_DIFF && diffComputation?.tooLargeForUnifiedDiff == true

    if (sourcePage != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (sourcePage.totalLines == 0) {
                    if (mode == SourceViewerMode.FULL_DIFF) "无差异行" else "空文件"
                } else {
                    "第 ${formatLineCount(sourcePage.startLine)}–${formatLineCount(sourcePage.endLine)} 行 / 共 ${formatLineCount(sourcePage.totalLines)} 行 · ${formatLineCount(sourcePage.totalChars)} 字符"
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sourcePage.totalPages > 1) {
                Text(
                    text = "第 ${sourcePage.pageIndex + 1}/${sourcePage.totalPages} 页",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(mode, pageIndex) {
        listState.scrollToItem(0)
    }

    Surface(
        modifier = Modifier
            .weight(1f, fill = false)
            .fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        when {
            isLoadingDiff -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    DotLoading(size = 8.dp)
                    Text(
                        text = "正在生成完整差异…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            tooLargeForDiff -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "文件行数较多，完整逐行差异计算开销过大。请切换「新版本源码」或「旧版本源码」分页查阅完整内容。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    FilledTonalButton(onClick = { mode = SourceViewerMode.NEW_SOURCE }) {
                        Text("查看新版本源码")
                    }
                }
            }

            sourcePage == null || sourcePage.lines.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (mode == SourceViewerMode.FULL_DIFF) "无文本差异" else "此文件为空",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                val gutterWidth = remember(sourcePage.endLine) {
                    when {
                        sourcePage.endLine >= 10_000 -> 44.dp
                        sourcePage.endLine >= 1_000 -> 38.dp
                        sourcePage.endLine >= 100 -> 32.dp
                        else -> 26.dp
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    itemsIndexed(
                        items = sourcePage.lines,
                        key = { idx, line -> "${sourcePage.pageIndex}:$idx:${line.lineNumber}" },
                    ) { _, line ->
                        val lineBg = when (line.diffPrefix) {
                            '+' -> semantic.success.container.copy(alpha = 0.45f)
                            '-' -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                            else -> Color.Transparent
                        }
                        val lineColor = when (line.diffPrefix) {
                            '+' -> semantic.success.foreground
                            '-' -> MaterialTheme.colorScheme.error
                            '@' -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val displayText = when {
                            line.diffPrefix == null -> line.text
                            line.diffPrefix == '@' -> line.text
                            line.isContinuation -> "  ${line.text}"
                            else -> "${line.diffPrefix} ${line.text}"
                        }.ifEmpty { " " }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(lineBg)
                                .padding(horizontal = 10.dp, vertical = 1.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (line.isContinuation) "" else line.lineNumber.toString(),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 16.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                textAlign = TextAlign.End,
                                modifier = Modifier.widthIn(min = gutterWidth),
                            )
                            Text(
                                text = displayText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = lineColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    if (sourcePage != null && sourcePage.totalPages > 1) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (sourcePage.totalPages > 2) {
                        TextButton(
                            onClick = { pageIndex = 0 },
                            enabled = sourcePage.hasPrevious,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("首页")
                        }
                    }
                    FilledTonalButton(
                        onClick = { pageIndex = (sourcePage.pageIndex - 1).coerceAtLeast(0) },
                        enabled = sourcePage.hasPrevious,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowLeft01,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("上一页")
                    }
                }

                Text(
                    text = "${sourcePage.pageIndex + 1} / ${sourcePage.totalPages}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FilledTonalButton(
                        onClick = { pageIndex = (sourcePage.pageIndex + 1).coerceAtMost(sourcePage.totalPages - 1) },
                        enabled = sourcePage.hasNext,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("下一页")
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                    }
                    if (sourcePage.totalPages > 2) {
                        TextButton(
                            onClick = { pageIndex = sourcePage.totalPages - 1 },
                            enabled = sourcePage.hasNext,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("末页")
                        }
                    }
                }
            }
        }
    }
}

internal fun formatLineCount(count: Int): String =
    NumberFormat.getIntegerInstance(Locale.getDefault()).format(count.coerceAtLeast(0))

@Composable
internal fun ReviewWarningBanner(
    title: String,
    body: String,
    isError: Boolean = false,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.semanticColors.warning.container
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.semanticColors.warning.foreground
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = contentColor,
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
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
internal fun ReviewTagPill(
    text: String,
    monospace: Boolean = false,
    highlightWarning: Boolean = false,
    highlightError: Boolean = false,
) {
    val containerColor = when {
        highlightError -> MaterialTheme.colorScheme.errorContainer
        highlightWarning -> MaterialTheme.semanticColors.warning.container
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        highlightError -> MaterialTheme.colorScheme.onErrorContainer
        highlightWarning -> MaterialTheme.semanticColors.warning.foreground
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

private fun capabilityLabel(capability: ExtensionCapability): String = when (capability) {
    ExtensionCapability.RENDER -> "渲染卡片"
    ExtensionCapability.TOOLS -> "AI 工具"
    ExtensionCapability.PROMPT -> "动态提示词"
    ExtensionCapability.AFTER_RESPONSE -> "回复后处理"
    ExtensionCapability.CARD_ACTIONS -> "卡片操作"
    ExtensionCapability.COMMANDS -> "斜杠命令"
}
