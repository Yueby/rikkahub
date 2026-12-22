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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.utils.ManualUpdateCheckResult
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
import me.rerere.rikkahub.utils.UpdateDownloadState
import me.rerere.rikkahub.utils.UpdateInfo
import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.formatAssetSize
import me.rerere.rikkahub.utils.matchesDownload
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
                    when (val ds = downloadState.forRelease(info)) {
                        is UpdateDownloadState.Downloading -> {
                            val pct = ds.progress?.let { "${(it * 100).roundToInt()}%" } ?: "…"
                            Text(
                                text = stringResource(R.string.ex_update_downloading_progress, pct),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        is UpdateDownloadState.ReadyToInstall -> {
                            Text(
                                text = stringResource(R.string.ex_update_download_complete_prompt),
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

/**
 * Global startup update prompt: when a newer version is detected, displays a confirmation dialog
 * instead of cluttering the sidebar; confirming refreshes release metadata and opens [UpdateReleaseSheet].
 */
@Composable
fun AppUpdatePromptHost(
    settingsFlow: Flow<Settings>,
    updateChecker: UpdateChecker = koinInject(),
) {
    if (BuildConfig.IS_PLAY_STORE) return
    val context = LocalContext.current
    val updateState by remember(updateChecker, settingsFlow) {
        updateChecker.visibleUpdateState(settingsFlow)
    }.collectAsStateWithLifecycle(initialValue = UiState.Loading)
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val currentVersion = remember { Version(BuildConfig.VERSION_NAME) }
    var promptedVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPrompt by remember { mutableStateOf<UpdateInfo?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var activeRelease by remember { mutableStateOf<UpdateInfo?>(null) }

    LaunchedEffect(updateState) {
        val info = (updateState as? UiState.Success)?.data ?: return@LaunchedEffect
        if (Version(info.version) > currentVersion && promptedVersion != info.version) {
            promptedVersion = info.version
            pendingPrompt = info
        }
    }

    pendingPrompt?.let { candidate ->
        AlertDialog(
            onDismissRequest = { if (!refreshing) pendingPrompt = null },
            title = { Text(stringResource(R.string.ex_update_new_version, candidate.version)) },
            text = {
                Text(stringResource(R.string.ex_update_new_version_description, BuildConfig.VERSION_NAME))
            },
            confirmButton = {
                Button(
                    enabled = !refreshing,
                    onClick = {
                        refreshing = true
                        scope.launch {
                            try {
                                when (val result = updateChecker.checkNow(context)) {
                                    is ManualUpdateCheckResult.UpdateAvailable -> {
                                        pendingPrompt = null
                                        activeRelease = result.info
                                    }
                                    is ManualUpdateCheckResult.UpToDate -> {
                                        pendingPrompt = null
                                        toaster.show(context.getString(R.string.ex_update_up_to_date), type = ToastType.Info)
                                    }
                                    is ManualUpdateCheckResult.Failed -> {
                                        pendingPrompt = null
                                        activeRelease = candidate
                                    }
                                }
                            } finally {
                                refreshing = false
                            }
                        }
                    },
                ) {
                    Text(if (refreshing) stringResource(R.string.ex_update_fetching) else stringResource(R.string.ex_update_view))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !refreshing,
                    onClick = { pendingPrompt = null },
                ) {
                    Text(stringResource(R.string.ex_update_later))
                }
            },
        )
    }

    activeRelease?.let { info ->
        UpdateReleaseSheet(
            info = info,
            updateChecker = updateChecker,
            onDismiss = { activeRelease = null },
        )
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
    val currentDownloadState by updateChecker.downloadState.collectAsState()
    val downloadState = currentDownloadState.forRelease(info)
    val openedAfterDownloadId = remember(updateChecker, info) { updateChecker.currentReadyDownloadId() }
    var waitingForPermissionId by remember(info) { mutableStateOf<Long?>(null) }

    val launchInstall: (UpdateDownloadState.ReadyToInstall) -> Unit = remember(context, updateChecker, toaster, info) {
        { ready ->
            waitingForPermissionId = null
            when (val result = updateChecker.installApk(context, ready)) {
                ApkInstallLaunchResult.Launched -> Unit
                ApkInstallLaunchResult.PermissionRequired -> {
                    waitingForPermissionId = ready.completionId
                    toaster.show(context.getString(R.string.ex_update_allow_unknown_apps), type = ToastType.Info)
                }
                ApkInstallLaunchResult.FileMissing -> {
                    toaster.show(context.getString(R.string.ex_update_cache_expired), type = ToastType.Warning)
                }
                is ApkInstallLaunchResult.Failed -> {
                    toaster.show(context.getString(R.string.ex_update_installer_failed, result.message), type = ToastType.Error)
                }
            }
        }
    }

    LaunchedEffect(downloadState, info) {
        val ready = downloadState as? UpdateDownloadState.ReadyToInstall ?: return@LaunchedEffect
        if (updateChecker.claimAutoInstall(info, ready, openedAfterDownloadId)) {
            launchInstall(ready)
        }
    }

    DisposableEffect(lifecycleOwner, waitingForPermissionId, downloadState) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val ready = downloadState as? UpdateDownloadState.ReadyToInstall
                if (ready != null && ready.completionId == waitingForPermissionId &&
                    context.packageManager.canRequestPackageInstalls()
                ) {
                    launchInstall(ready)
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
                        needsPermissionHint = waitingForPermissionId == ds.completionId,
                        onInstall = { launchInstall(ds) },
                        onRedownload = {
                            updateChecker.startDownload(context, ds.download, forceRedownload = true)
                        },
                    )
                }
                is UpdateDownloadState.Failed -> {
                    InAppDownloadFailedCard(
                        state = ds,
                        onRetry = {
                            updateChecker.startDownload(context, ds.download, forceRedownload = true)
                        },
                    )
                }
                UpdateDownloadState.Idle -> Unit
            }

            if (info.downloads.isNotEmpty() && downloadState !is UpdateDownloadState.Downloading) {
                CardGroup(title = { Text(stringResource(R.string.ex_update_download_section)) }) {
                    info.downloads.forEachIndexed { index, download ->
                        item(
                            onClick = {
                                waitingForPermissionId = null
                                updateChecker.startDownload(context, download)
                            },
                            headlineContent = {
                                Text(
                                    text = download.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    if (index == 0) {
                                        stringResource(R.string.ex_update_recommended_download, download.size)
                                    } else {
                                        download.size
                                    },
                                )
                            },
                            leadingContent = { CardGroupIcon(HugeIcons.Download01) },
                        )
                    }
                }
            }
        }
    }
}

private fun UpdateDownloadState.forRelease(info: UpdateInfo): UpdateDownloadState =
    if (download?.let(info::matchesDownload) == true) this else UpdateDownloadState.Idle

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
                text = stringResource(R.string.ex_update_downloading),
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
                    Text(stringResource(R.string.ex_update_cancel_download))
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
                text = stringResource(R.string.ex_update_download_complete),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = if (needsPermissionHint) {
                    stringResource(R.string.ex_update_install_permission_help)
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
                    Text(stringResource(R.string.ex_update_download_again))
                }
                Button(onClick = onInstall) {
                    Text(stringResource(R.string.ex_update_install))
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
                text = stringResource(R.string.ex_update_download_failed),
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
                    Text(stringResource(R.string.ex_update_retry_download))
                }
            }
        }
    }
}
