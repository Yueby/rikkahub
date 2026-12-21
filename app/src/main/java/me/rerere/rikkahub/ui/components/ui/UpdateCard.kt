package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.utils.ApkInstallLaunchResult
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.UpdateDownload
import me.rerere.rikkahub.utils.UpdateDownloadState
import me.rerere.rikkahub.utils.UpdateInfo
import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.formatAssetSize
import me.rerere.rikkahub.utils.onError
import me.rerere.rikkahub.utils.onSuccess
import me.rerere.rikkahub.utils.toLocalDateTime
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import kotlin.math.roundToInt
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlin.time.toJavaInstant

@Composable
fun UpdateCard(state: UiState<UpdateInfo>) {
    val updateChecker = koinInject<UpdateChecker>()
    val downloadState by updateChecker.downloadState.collectAsState()
    state.onError {
        Card {
            Column(
                modifier = Modifier
                    .padding(8.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.update_card_check_failed),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = it.message ?: stringResource(R.string.update_card_unknown_error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
    state.onSuccess { info ->
        var showDetail by remember { mutableStateOf(false) }
        var dismissed by remember { mutableStateOf(false) }
        val current = remember { Version(BuildConfig.VERSION_NAME) }
        val latest = remember(info) { Version(info.version) }
        if (latest > current && !dismissed) {
            Card(
                onClick = {
                    showDetail = true
                }
            ) {
                Column(
                    modifier = Modifier
                        .padding(12.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.update_card_new_version_found, info.version),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { dismissed = true }) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.update_card_close),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    when (val ds = downloadState) {
                        is UpdateDownloadState.Downloading -> {
                            val pct = ds.progress?.let { "${(it * 100).roundToInt()}%" } ?: "…"
                            Text(
                                text = "正在应用内下载更新（$pct）· 点击查看进度",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        is UpdateDownloadState.ReadyToInstall -> {
                            Text(
                                text = "更新包已下载完成 · 点击立即安装",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        else -> Unit
                    }
                    MarkdownBlock(
                        content = info.changelog,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.heightIn(max = 200.dp)
                    )
                }
            }
        }
        if (showDetail) {
            UpdateReleaseSheet(
                info = info,
                updateChecker = updateChecker,
                onDismiss = { showDetail = false },
            )
        }
    }
}

@OptIn(ExperimentalTime::class)
@Composable
internal fun UpdateReleaseSheet(
    info: UpdateInfo,
    updateChecker: UpdateChecker = koinInject(),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val downloadState by updateChecker.downloadState.collectAsState()
    var lastAutoInstalledPath by remember { mutableStateOf<String?>(null) }
    var waitingUnknownSourcesPermission by remember { mutableStateOf(false) }

    val launchInstall: (String) -> Unit = remember(context, updateChecker, toaster) {
        { filePath ->
            when (val result = updateChecker.installApk(context, filePath)) {
                ApkInstallLaunchResult.Launched -> {
                    waitingUnknownSourcesPermission = false
                }
                ApkInstallLaunchResult.PermissionRequired -> {
                    waitingUnknownSourcesPermission = true
                    toaster.show("请允许安装未知应用，授权后返回即可安装", type = ToastType.Info)
                }
                ApkInstallLaunchResult.FileMissing -> {
                    waitingUnknownSourcesPermission = false
                    toaster.show("更新包缓存已失效，请重新下载", type = ToastType.Warning)
                }
                is ApkInstallLaunchResult.Failed -> {
                    waitingUnknownSourcesPermission = false
                    toaster.show("调起安装器失败：${result.message}", type = ToastType.Error)
                }
            }
        }
    }

    LaunchedEffect(downloadState) {
        val ready = downloadState as? UpdateDownloadState.ReadyToInstall ?: return@LaunchedEffect
        if (lastAutoInstalledPath != ready.filePath) {
            lastAutoInstalledPath = ready.filePath
            launchInstall(ready.filePath)
        }
    }

    DisposableEffect(lifecycleOwner, waitingUnknownSourcesPermission, downloadState) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && waitingUnknownSourcesPermission) {
                val ready = downloadState as? UpdateDownloadState.ReadyToInstall
                if (ready != null && context.packageManager.canRequestPackageInstalls()) {
                    waitingUnknownSourcesPermission = false
                    launchInstall(ready.filePath)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val publishedDate = remember(info.publishedAt) {
        runCatching { Instant.parse(info.publishedAt).toJavaInstant().toLocalDateTime() }.getOrNull()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(info.version, style = MaterialTheme.typography.headlineMediumEmphasized)
            publishedDate?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            MarkdownBlock(content = info.changelog, style = MaterialTheme.typography.bodyMedium)

            when (val ds = downloadState) {
                is UpdateDownloadState.Downloading -> {
                    InAppDownloadProgressCard(
                        state = ds,
                        onCancel = { updateChecker.cancelDownload() },
                    )
                }
                is UpdateDownloadState.ReadyToInstall -> {
                    InAppInstallReadyCard(
                        state = ds,
                        needsPermissionHint = waitingUnknownSourcesPermission,
                        onInstall = { launchInstall(ds.filePath) },
                        onRedownload = {
                            lastAutoInstalledPath = null
                            updateChecker.startDownload(context, ds.download, forceRedownload = true)
                        },
                    )
                }
                is UpdateDownloadState.Failed -> {
                    InAppDownloadFailedCard(
                        state = ds,
                        onRetry = {
                            lastAutoInstalledPath = null
                            updateChecker.startDownload(context, ds.download, forceRedownload = true)
                        },
                    )
                }
                UpdateDownloadState.Idle -> Unit
            }

            if (info.downloads.isNotEmpty() && downloadState !is UpdateDownloadState.Downloading) {
                CardGroup(title = { Text("应用内下载更新包") }) {
                    info.downloads.forEachIndexed { index, download ->
                        val subtitle = if (index == 0) {
                            "${download.size} · 推荐（适配当前设备）"
                        } else {
                            download.size
                        }
                        item(
                            onClick = {
                                lastAutoInstalledPath = null
                                waitingUnknownSourcesPermission = false
                                updateChecker.startDownload(context, download)
                            },
                            headlineContent = {
                                Text(
                                    text = download.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = { Text(subtitle) },
                            leadingContent = { CardGroupIcon(HugeIcons.Download01) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InAppDownloadProgressCard(
    state: UpdateDownloadState.Downloading,
    onCancel: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "正在应用内下载更新包",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = state.download.name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val progress = state.progress
            if (progress != null) {
                LinearWavyProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val progressText = buildString {
                    append(formatAssetSize(state.bytesDownloaded))
                    if (state.totalBytes > 0L) {
                        append(" / ")
                        append(formatAssetSize(state.totalBytes))
                        progress?.let { append(" (${(it * 100).roundToInt()}%)") }
                    }
                }
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = onCancel) {
                    Text("取消下载")
                }
            }
        }
    }
}

@Composable
private fun InAppInstallReadyCard(
    state: UpdateDownloadState.ReadyToInstall,
    needsPermissionHint: Boolean,
    onInstall: () -> Unit,
    onRedownload: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "更新包已下载完成",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = if (needsPermissionHint) {
                    "请先在系统设置中允许「安装未知应用」，返回后点击下方按钮即可安装。"
                } else {
                    state.download.name
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onRedownload) {
                    Text("重新下载")
                }
                Button(onClick = onInstall) {
                    Text("立即安装")
                }
            }
        }
    }
}

@Composable
private fun InAppDownloadFailedCard(
    state: UpdateDownloadState.Failed,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "应用内下载失败",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(onClick = onRetry) {
                    Text("重试下载")
                }
            }
        }
    }
}
