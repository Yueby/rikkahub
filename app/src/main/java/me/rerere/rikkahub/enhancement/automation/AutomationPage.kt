package me.rerere.rikkahub.enhancement.automation

import android.content.res.Resources

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.AlarmClock
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Chat01
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Edit02
import me.rerere.hugeicons.stroke.History
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SkipForward
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.Timer01
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.phoneuse.DevicePinStore
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.ShizukuPhoneBridge
import me.rerere.rikkahub.phoneuse.ShizukuStatus
import me.rerere.rikkahub.ui.components.ai.approvalTitle
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.theme.semanticColors
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.uuid.Uuid

private data class EditorSession(
    val initialTask: AutomationTask?,
    val isEditingExisting: Boolean,
    val enableOnSave: Boolean = false,
)

@Composable
fun AutomationPage() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val settings = LocalSettings.current

    val appScope: AppScope = koinInject()
    val automationStore: AutomationStore = koinInject()
    val automationScheduler: AutomationScheduler = koinInject()
    val phoneUseManager: PhoneUseManager = koinInject()
    val shizukuPhoneBridge: ShizukuPhoneBridge = koinInject()
    val devicePinStore: DevicePinStore = koinInject()

    val tasks by automationStore.tasksFlow.collectAsStateWithLifecycle()
    val runningTaskId by AutomationForegroundService.runningTaskId.collectAsStateWithLifecycle()
    val shizukuStatus by phoneUseManager.shizukuStatus.collectAsStateWithLifecycle()
    val hasPin by devicePinStore.hasPinFlow.collectAsStateWithLifecycle()

    var canScheduleExactAlarms by remember { mutableStateOf(automationScheduler.canScheduleExactAlarms()) }
    var ignoringBatteryOptimizations by remember { mutableStateOf(automationScheduler.isIgnoringBatteryOptimizations()) }
    var notificationsEnabled by remember { mutableStateOf(areAppNotificationsEnabled(context)) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    var editorSession by remember { mutableStateOf<EditorSession?>(null) }
    var deleteTarget by remember { mutableStateOf<AutomationTask?>(null) }
    var historyTaskId by remember { mutableStateOf<String?>(null) }

    val needsScreenControl = PhoneUseManager.isSupported && tasks.any { it.unlockBeforeRun }
    val pendingEnvCount =
        (if (canScheduleExactAlarms) 0 else 1) +
            (if (ignoringBatteryOptimizations) 0 else 1) +
            (if (notificationsEnabled) 0 else 1) +
            (if (needsScreenControl && shizukuStatus != ShizukuStatus.READY) 1 else 0)

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    val fabExpanded by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 80
        }
    }

    LaunchedEffect(Unit) {
        automationStore.load()
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    LifecycleResumeEffect(Unit) {
        if (PhoneUseManager.isSupported) {
            shizukuPhoneBridge.refreshStatus()
        }
        canScheduleExactAlarms = automationScheduler.canScheduleExactAlarms()
        ignoringBatteryOptimizations = automationScheduler.isIgnoringBatteryOptimizations()
        notificationsEnabled = areAppNotificationsEnabled(context)
        nowMillis = System.currentTimeMillis()
        onPauseOrDispose {}
    }

    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val assistantNames = remember(settings.assistants, defaultAssistantName) {
        settings.assistants.associate { assistant ->
            assistant.id.toString() to assistant.name.ifBlank { defaultAssistantName }
        }
    }

    fun openNewTaskEditor() {
        editorSession = EditorSession(initialTask = null, isEditingExisting = false)
    }

    fun openEditTaskEditor(task: AutomationTask, enableOnSave: Boolean = false) {
        editorSession = EditorSession(
            initialTask = task,
            isEditingExisting = true,
            enableOnSave = enableOnSave,
        )
    }

    fun openConversation(conversationId: String) {
        val parsed = runCatching { Uuid.parse(conversationId) }.getOrNull()
        if (parsed != null) {
            navigateToChatPage(navController, parsed)
        } else {
            toaster.show(message = context.getString(R.string.ex_automation_open_run_failed), type = ToastType.Warning)
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_automation_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { navController.navigate(Screen.AutomationSettings) }) {
                        Icon(
                            imageVector = HugeIcons.Settings03,
                            contentDescription = if (PhoneUseManager.isSupported) {
                                stringResource(R.string.ex_automation_device_settings)
                            } else {
                                stringResource(R.string.ex_automation_environment)
                            },
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = tasks.isNotEmpty(),
                enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                    scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.85f),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                    scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.85f),
            ) {
                ExtendedFloatingActionButton(
                    onClick = ::openNewTaskEditor,
                    expanded = fabExpanded,
                    icon = {
                        Icon(
                            imageVector = HugeIcons.Add01,
                            contentDescription = null,
                        )
                    },
                    text = { Text(stringResource(R.string.ex_automation_new_task)) },
                )
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = if (tasks.isEmpty()) 24.dp else 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (pendingEnvCount > 0) {
                item(key = "env_setup_banner") {
                    AutomationEnvSetupBanner(
                        pendingCount = pendingEnvCount,
                        onClick = { navController.navigate(Screen.AutomationSettings) },
                        modifier = Modifier
                            .animateItem()
                            .padding(bottom = 10.dp),
                    )
                }
            }

            if (tasks.isEmpty()) {
                item(key = "tasks_empty_state") {
                    AutomationEmptyStateCard(
                        onCreateCustom = ::openNewTaskEditor,
                        modifier = Modifier.animateItem(),
                    )
                }
            } else {
                val enabledCount = tasks.count { it.enabled }
                item(key = "tasks_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ex_automation_tasks),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "$enabledCount/${tasks.size}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                itemsIndexed(
                    items = tasks,
                    key = { _, task -> "task:${task.id}" },
                ) { index, task ->
                    val isRunning = runningTaskId == task.id
                    val assistantName = assistantNames[task.assistantId]
                    val preconditionWarning = if (
                        PhoneUseManager.isSupported && task.enabled && task.unlockBeforeRun
                    ) {
                        when {
                            shizukuStatus != ShizukuStatus.READY && !hasPin ->
                                stringResource(R.string.ex_automation_setup_shizuku_and_pin)
                            shizukuStatus != ShizukuStatus.READY -> stringResource(R.string.ex_automation_setup_shizuku)
                            !hasPin -> stringResource(R.string.ex_automation_setup_pin)
                            else -> null
                        }
                    } else {
                        null
                    }
                    AutomationTaskCard(
                        task = task,
                        assistantName = assistantName,
                        isRunning = isRunning,
                        preconditionWarning = preconditionWarning,
                        nowMillis = nowMillis,
                        index = index,
                        count = tasks.size,
                        modifier = Modifier.animateItem(),
                        onClick = { openEditTaskEditor(task) },
                        onOpenSettings = { navController.navigate(Screen.AutomationSettings) },
                        onToggleEnabled = { enabled ->
                            if (enabled &&
                                task.scheduleType == AutomationScheduleType.ONCE &&
                                (task.oneShotEpochMillis ?: 0L) <= System.currentTimeMillis()
                            ) {
                                toaster.show(
                                    message = context.getString(R.string.ex_automation_once_expired),
                                    type = ToastType.Warning,
                                )
                                openEditTaskEditor(task, enableOnSave = true)
                            } else {
                                appScope.launch {
                                    runCatching {
                                        automationStore.setEnabled(task.id, enabled)
                                        automationScheduler.rescheduleAll()
                                    }.onSuccess {
                                        nowMillis = System.currentTimeMillis()
                                    }.onFailure {
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_update_status_failed),
                                            type = ToastType.Error,
                                        )
                                    }
                                }
                            }
                        },
                        onRunNow = {
                            automationScheduler.runTaskNow(task.id)
                            toaster.show(
                                message = context.getString(R.string.ex_automation_started, task.name),
                                type = ToastType.Info,
                            )
                        },
                        onSkipNext = {
                            appScope.launch {
                                runCatching {
                                    val skippedAt = automationStore.skipNextOccurrence(task.id)
                                    automationScheduler.rescheduleAll()
                                    skippedAt
                                }.onSuccess { skippedAt ->
                                    nowMillis = System.currentTimeMillis()
                                    if (skippedAt != null) {
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_skipped_at, formatShortMonthDayTime(skippedAt)),
                                            type = ToastType.Info,
                                        )
                                    } else {
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_no_trigger_to_skip),
                                            type = ToastType.Warning,
                                        )
                                    }
                                }.onFailure {
                                    toaster.show(
                                        message = context.getString(R.string.ex_automation_skip_failed),
                                        type = ToastType.Error,
                                    )
                                }
                            }
                        },
                        onClearSkipNext = {
                            appScope.launch {
                                runCatching {
                                    automationStore.clearSkipNext(task.id)
                                    automationScheduler.rescheduleAll()
                                }.onSuccess {
                                    nowMillis = System.currentTimeMillis()
                                    toaster.show(
                                        message = context.getString(R.string.ex_automation_skip_cleared, task.name),
                                        type = ToastType.Info,
                                    )
                                }.onFailure {
                                    toaster.show(
                                        message = context.getString(R.string.ex_automation_clear_skip_failed),
                                        type = ToastType.Error,
                                    )
                                }
                            }
                        },
                        onOpenHistory = { historyTaskId = task.id },
                        onDelayedLockScreenRun = {
                            automationScheduler.scheduleDelayedTaskRun(task.id, DELAYED_TEST_SECONDS)
                            toaster.show(
                                message = context.getString(R.string.ex_automation_delayed_run_scheduled, task.name),
                                type = ToastType.Info,
                            )
                        },
                        onCancelRunning = {
                            automationScheduler.cancelRunning(task.id)
                            toaster.show(message = context.getString(R.string.background_tasks_stopping), type = ToastType.Info)
                        },
                        onOpenConversation = ::openConversation,
                        onEdit = { openEditTaskEditor(task) },
                        onDelete = { deleteTarget = task },
                    )
                }
            }
        }
    }

    val currentSession = editorSession
    if (currentSession != null) {
        AutomationTaskEditorSheet(
            initialTask = currentSession.initialTask,
            isEditingExisting = currentSession.isEditingExisting,
            onDismiss = { editorSession = null },
            onSave = { savedTask ->
                appScope.launch {
                    runCatching {
                        if (currentSession.isEditingExisting) {
                            automationStore.saveEdits(
                                edit = savedTask,
                                enabled = if (currentSession.enableOnSave) true else null,
                            )
                        } else {
                            automationStore.upsert(savedTask)
                        }
                        automationScheduler.rescheduleAll()
                    }.onSuccess {
                        nowMillis = System.currentTimeMillis()
                        editorSession = null
                        toaster.show(
                            message = if (currentSession.isEditingExisting) {
                                context.getString(R.string.ex_automation_task_updated, savedTask.name)
                            } else {
                                context.getString(R.string.ex_automation_task_added, savedTask.name)
                            },
                            type = ToastType.Success,
                        )
                    }.onFailure {
                        toaster.show(
                            message = context.getString(R.string.ex_automation_save_failed),
                            type = ToastType.Error,
                        )
                    }
                }
            },
        )
    }

    val historyTask = remember(tasks, historyTaskId) {
        historyTaskId?.let { id -> tasks.firstOrNull { it.id == id } }
    }
    if (historyTask != null) {
        AutomationRunHistorySheet(
            task = historyTask,
            nowMillis = nowMillis,
            onDismiss = { historyTaskId = null },
            onOpenConversation = { conversationId ->
                historyTaskId = null
                openConversation(conversationId)
            },
        )
    }

    val pendingDelete = deleteTarget
    RikkaConfirmDialog(
        show = pendingDelete != null,
        title = stringResource(R.string.ex_automation_delete_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        destructive = true,
        onConfirm = {
            val target = pendingDelete ?: return@RikkaConfirmDialog
            deleteTarget = null
            appScope.launch {
                runCatching {
                    automationStore.delete(target.id)
                    automationScheduler.rescheduleAll()
                }.onSuccess {
                    nowMillis = System.currentTimeMillis()
                    toaster.show(message = context.getString(R.string.ex_automation_task_deleted, target.name), type = ToastType.Info)
                }.onFailure {
                    toaster.show(message = context.getString(R.string.ex_automation_delete_failed), type = ToastType.Error)
                }
            }
        },
        onDismiss = { deleteTarget = null },
        text = {
            Text(
                text = stringResource(R.string.ex_automation_delete_description, pendingDelete?.name.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
    )
}

@Composable
private fun AutomationEnvSetupBanner(
    pendingCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val warning = MaterialTheme.semanticColors.warning
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = warning.container,
        contentColor = warning.foreground,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Alert02,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.ex_automation_setup_pending, pendingCount),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_automation_open_settings),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
                Icon(
                    imageVector = HugeIcons.ArrowRight01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun AutomationEmptyStateCard(
    onCreateCustom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.AlarmClock,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_automation_empty),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (PhoneUseManager.isSupported) {
                        stringResource(R.string.ex_automation_empty_phone)
                    } else {
                        stringResource(R.string.ex_automation_empty_basic)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Button(
                onClick = onCreateCustom,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = HugeIcons.Add01,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ex_automation_new_task))
            }
        }
    }
}

@Composable
private fun AutomationTaskCard(
    task: AutomationTask,
    assistantName: String?,
    isRunning: Boolean,
    preconditionWarning: String?,
    nowMillis: Long,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onSkipNext: () -> Unit,
    onClearSkipNext: () -> Unit,
    onOpenHistory: () -> Unit,
    onDelayedLockScreenRun: () -> Unit,
    onCancelRunning: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val locales = resources.configuration.locales
    val zoneId = ZoneId.systemDefault()
    val isEnabledRecurring = task.enabled && task.scheduleType != AutomationScheduleType.ONCE
    val hasActiveSkip = AutomationScheduleCalculator.hasActiveSkip(task, nowMillis, zoneId)
    val hasHistory = task.recentRuns.isNotEmpty()
    val metadataLine = remember(task, assistantName, nowMillis, zoneId, locales) {
        buildList {
            add(formatScheduleSummary(resources, task, nowMillis, zoneId))
            if (task.scheduleType != AutomationScheduleType.ONCE ||
                AutomationScheduleCalculator.nextTriggerAtMillis(task, nowMillis, zoneId) == null
            ) {
                add(formatNextTrigger(task, nowMillis, zoneId, resources))
            }
            add(assistantName ?: resources.getString(R.string.ex_automation_assistant_deleted))
            if (PhoneUseManager.isSupported && task.unlockBeforeRun) {
                add(resources.getString(R.string.ex_automation_auto_unlock))
            }
        }.joinToString(" · ")
    }
    val displayStatus = when {
        isRunning -> AutomationRunStatus.RUNNING
        task.lastStatus == AutomationRunStatus.RUNNING -> AutomationRunStatus.FAILED
        else -> task.lastStatus
    }
    val summary = task.lastSummary?.trim().orEmpty()
    val summaryLine = remember(summary, task.lastRunAt, nowMillis, zoneId, locales) {
        if (summary.isEmpty()) {
            ""
        } else {
            val lastRunLabel = task.lastRunAt?.let { formatRelativeDateTime(it, nowMillis, zoneId, resources) }
            if (lastRunLabel != null) "$lastRunLabel · $summary" else summary
        }
    }

    val menuActions = remember(
        task.id,
        task.unlockBeforeRun,
        isEnabledRecurring,
        hasActiveSkip,
        hasHistory,
        isRunning,
        locales,
        onSkipNext,
        onClearSkipNext,
        onOpenHistory,
        onDelayedLockScreenRun,
        onEdit,
        onDelete,
    ) {
        buildList {
            if (isEnabledRecurring) {
                if (hasActiveSkip) {
                    add(
                        ItemAction(
                            text = resources.getString(R.string.ex_automation_clear_skip),
                            icon = HugeIcons.ArrowTurnBackward,
                            onClick = onClearSkipNext,
                        )
                    )
                } else {
                    add(
                        ItemAction(
                            text = resources.getString(R.string.ex_automation_skip_next),
                            icon = HugeIcons.SkipForward,
                            onClick = onSkipNext,
                        )
                    )
                }
            }
            if (hasHistory) {
                add(
                    ItemAction(
                        text = resources.getString(R.string.ex_automation_history),
                        icon = HugeIcons.History,
                        onClick = onOpenHistory,
                    )
                )
            }
            if (PhoneUseManager.isSupported && task.unlockBeforeRun) {
                add(
                    ItemAction(
                        text = resources.getString(R.string.ex_automation_delayed_run),
                        icon = HugeIcons.Timer01,
                        enabled = !isRunning,
                        onClick = onDelayedLockScreenRun,
                    )
                )
            }
            add(
                ItemAction(
                    text = resources.getString(R.string.edit),
                    icon = HugeIcons.Edit02,
                    onClick = onEdit,
                )
            )
            add(
                ItemAction(
                    text = resources.getString(R.string.delete),
                    icon = HugeIcons.Delete02,
                    destructive = true,
                    onClick = onDelete,
                )
            )
        }
    }

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = cardGroupItemShape(index = index, count = count),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = task.name,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = if (task.enabled || isRunning) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (displayStatus != AutomationRunStatus.NEVER) {
                            RunStatusBadge(status = displayStatus)
                        }
                    }

                    Text(
                        text = metadataLine,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (assistantName == null) {
                            MaterialTheme.semanticColors.error.foreground
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Switch(
                    checked = task.enabled,
                    onCheckedChange = onToggleEnabled,
                )
            }

            if (summaryLine.isNotEmpty()) {
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            if (preconditionWarning != null) {
                val warning = MaterialTheme.semanticColors.warning
                Surface(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = warning.container,
                    contentColor = warning.foreground,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Alert02,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = preconditionWarning,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isRunning) {
                        CompactActionPill(
                            text = stringResource(R.string.stop),
                            icon = HugeIcons.StopCircle,
                            containerColor = MaterialTheme.semanticColors.error.container,
                            contentColor = MaterialTheme.semanticColors.error.foreground,
                            onClick = onCancelRunning,
                        )
                    } else {
                        CompactActionPill(
                            text = stringResource(R.string.ex_automation_run_now),
                            icon = HugeIcons.Play,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onRunNow,
                        )
                    }

                    val conversationId = task.lastConversationId
                    if (conversationId != null) {
                        CompactActionPill(
                            text = stringResource(R.string.ex_automation_view_run),
                            icon = HugeIcons.Chat01,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = { onOpenConversation(conversationId) },
                        )
                    }
                }

                ItemActionMenu(actions = menuActions)
            }
        }
    }
}

@Composable
private fun RunStatusBadge(status: AutomationRunStatus) {
    val (label, type) = when (status) {
        AutomationRunStatus.RUNNING -> stringResource(R.string.ex_automation_running) to TagType.INFO
        AutomationRunStatus.SUCCESS -> stringResource(R.string.ex_automation_success) to TagType.SUCCESS
        AutomationRunStatus.FAILED -> stringResource(R.string.ex_automation_failed) to TagType.ERROR
        AutomationRunStatus.TIMEOUT -> stringResource(R.string.ex_automation_timeout) to TagType.WARNING
        AutomationRunStatus.SKIPPED -> stringResource(R.string.ex_automation_skipped) to TagType.NEUTRAL
        AutomationRunStatus.NEVER -> return
    }
    Tag(type = type) {
        if (status == AutomationRunStatus.RUNNING) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(end = 5.dp)
                    .size(11.dp),
                strokeWidth = 1.8.dp,
                color = LocalContentColor.current,
            )
        }
        Text(
            text = label,
            maxLines = 1,
        )
    }
}

@Composable
private fun CompactActionPill(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    val height = ButtonDefaults.ExtraSmallContainerHeight
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapesFor(height),
        modifier = Modifier.heightIn(min = height),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height, hasStartIcon = true),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
        )
        Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        Text(
            text = text,
            style = ButtonDefaults.textStyleFor(height),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AutomationRunHistorySheet(
    task: AutomationTask,
    nowMillis: Long,
    onDismiss: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val zoneId = remember { ZoneId.systemDefault() }
    val runs = remember(task.recentRuns) { task.recentRuns.take(15) }
    val baseColors = ListItemDefaults.segmentedColors()
    val rowColors = ListItemDefaults.segmentedColors(
        disabledContainerColor = baseColors.containerColor,
        disabledContentColor = baseColors.contentColor,
        disabledLeadingContentColor = baseColors.leadingContentColor,
        disabledTrailingContentColor = baseColors.trailingContentColor,
        disabledSupportingContentColor = baseColors.supportingContentColor,
        disabledOverlineContentColor = baseColors.overlineContentColor,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .maxHeightFraction(0.8f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_automation_history),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = task.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                itemsIndexed(
                    items = runs,
                    key = { _, run -> run.id },
                ) { index, run ->
                    val conversationId = run.conversationId
                    val resources = LocalResources.current
                    val timeLabel = remember(run.startedAt, run.finishedAt, nowMillis, zoneId, resources.configuration.locales) {
                        "${formatRelativeDateTime(run.startedAt, nowMillis, zoneId, resources)} · ${formatRunDuration(run.startedAt, run.finishedAt, resources)}"
                    }
                    val summaryText = run.summary.trim()
                    SegmentedListItem(
                        onClick = {
                            if (conversationId != null) {
                                onOpenConversation(conversationId)
                            }
                        },
                        enabled = conversationId != null,
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = runs.size),
                        colors = rowColors,
                        supportingContent = if (summaryText.isNotEmpty()) {
                            {
                                Text(
                                    text = summaryText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            null
                        },
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                RunStatusBadge(status = run.status)
                                if (conversationId != null) {
                                    Icon(
                                        imageVector = HugeIcons.ArrowRight01,
                                        contentDescription = stringResource(R.string.ex_automation_view_run),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = timeLabel,
                                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (run.isManual) {
                                Tag(type = TagType.NEUTRAL) {
                                    Text(text = stringResource(R.string.ex_automation_manual), maxLines = 1)
                                }
                            }
                            if (run.isRetry) {
                                Tag(type = TagType.NEUTRAL) {
                                    Text(text = stringResource(R.string.ex_core_retry), maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun ToolApprovalMode.automationShortLabel(): String = approvalTitle()

internal fun weekdayShortLabel(isoDayOfWeek: Int): String = when (isoDayOfWeek) {
    1 -> "一"
    2 -> "二"
    3 -> "三"
    4 -> "四"
    5 -> "五"
    6 -> "六"
    7 -> "日"
    else -> "?"
}

internal fun weekdayShortLabel(resources: Resources, isoDayOfWeek: Int): String {
    val label = when (isoDayOfWeek) {
        1 -> R.string.ex_automation_monday
        2 -> R.string.ex_automation_tuesday
        3 -> R.string.ex_automation_wednesday
        4 -> R.string.ex_automation_thursday
        5 -> R.string.ex_automation_friday
        6 -> R.string.ex_automation_saturday
        7 -> R.string.ex_automation_sunday
        else -> return "?"
    }
    return resources.getString(label)
}

private fun formatScheduleSummary(
    resources: Resources,
    task: AutomationTask,
    nowMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val separator = resources.getString(R.string.ex_automation_list_separator)
    val baseTimeText = task.times
        .sortedWith(compareBy<AutomationTimeOfDay> { it.hour }.thenBy { it.minute })
        .joinToString(separator) { it.toDisplayString() }
        .ifEmpty { resources.getString(R.string.ex_automation_no_time) }
    val timeText = if (
        task.scheduleType != AutomationScheduleType.ONCE &&
        task.times.isNotEmpty() &&
        task.randomOffsetMinutes > 0
    ) {
        resources.getString(R.string.ex_automation_time_with_offset, baseTimeText, task.randomOffsetMinutes)
    } else {
        baseTimeText
    }
    return when (task.scheduleType) {
        AutomationScheduleType.DAILY ->
            resources.getString(R.string.ex_automation_schedule_label, resources.getString(R.string.ex_automation_daily), timeText)
        AutomationScheduleType.WEEKLY -> {
            val workdaysOnly = task.cnHolidayMode == AutomationHolidayMode.WORKDAYS_ONLY
            val daysLabel = if (workdaysOnly && task.daysOfWeek == setOf(1, 2, 3, 4, 5)) {
                resources.getString(R.string.ex_automation_legal_workdays)
            } else {
                val baseDaysLabel = when (task.daysOfWeek) {
                    setOf(1, 2, 3, 4, 5) -> resources.getString(R.string.ex_automation_weekdays)
                    setOf(6, 7) -> resources.getString(R.string.ex_automation_weekend)
                    setOf(1, 2, 3, 4, 5, 6, 7) -> resources.getString(R.string.ex_automation_daily)
                    emptySet<Int>() -> resources.getString(R.string.ex_automation_no_weekday)
                    else -> resources.getString(
                        R.string.ex_automation_selected_weekdays,
                        task.daysOfWeek.sorted().joinToString(separator) { weekdayShortLabel(resources, it) },
                    )
                }
                if (workdaysOnly && task.daysOfWeek.isNotEmpty()) {
                    resources.getString(R.string.ex_automation_legal_workdays_subset, baseDaysLabel)
                } else {
                    baseDaysLabel
                }
            }
            resources.getString(R.string.ex_automation_schedule_label, daysLabel, timeText)
        }

        AutomationScheduleType.ONCE -> {
            val time = task.oneShotEpochMillis?.let { formatRelativeDateTime(it, nowMillis, zoneId, resources) }
                ?: resources.getString(R.string.ex_automation_no_time)
            resources.getString(R.string.ex_automation_schedule_label, resources.getString(R.string.ex_automation_once), time)
        }
    }
}

internal fun formatNextTrigger(
    task: AutomationTask,
    nowMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    resources: Resources? = null,
): String {
    if (!task.enabled) return resources?.getString(R.string.ex_automation_paused) ?: "已暂停"
    val next = AutomationScheduleCalculator.nextTriggerAtMillis(task, nowMillis, zoneId)
        ?: return resources?.getString(R.string.ex_automation_ended) ?: "已结束"
    val hasActiveSkip = AutomationScheduleCalculator.hasActiveSkip(task, nowMillis, zoneId)
    val nextTime = formatRelativeDateTime(next, nowMillis, zoneId, resources)
    val nextText = resources?.getString(R.string.ex_automation_next_at, nextTime) ?: "下次 $nextTime"
    return if (hasActiveSkip) {
        resources?.getString(R.string.ex_automation_next_skipped, nextText) ?: "已跳过下次 · $nextText"
    } else {
        nextText
    }
}

internal fun formatRunDuration(startedAt: Long, finishedAt: Long, resources: Resources? = null): String {
    val durationMs = (finishedAt - startedAt).coerceAtLeast(0L)
    val totalSeconds = durationMs / 1000L
    return when {
        totalSeconds == 0L && durationMs > 0L -> resources?.getString(R.string.ex_automation_subsecond) ?: "<1 秒"
        totalSeconds < 60L -> resources?.getString(R.string.ex_automation_seconds, totalSeconds) ?: "$totalSeconds 秒"
        else -> {
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            resources?.getString(R.string.ex_automation_minutes_seconds, minutes, seconds)
                ?: String.format(Locale.ROOT, "%d 分 %02d 秒", minutes, seconds)
        }
    }
}

private fun formatShortMonthDayTime(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val target = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    return String.format(
        Locale.ROOT,
        "%02d-%02d %02d:%02d",
        target.monthValue,
        target.dayOfMonth,
        target.hour,
        target.minute,
    )
}

internal fun formatRelativeDateTime(
    epochMillis: Long,
    nowMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    resources: Resources? = null,
): String {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
    val target = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    val time = String.format(Locale.ROOT, "%02d:%02d", target.hour, target.minute)
    return when (target.toLocalDate()) {
        today -> resources?.getString(R.string.ex_automation_today_at, time) ?: "今天 $time"
        today.plusDays(1) -> resources?.getString(R.string.ex_automation_tomorrow_at, time) ?: "明天 $time"
        today.minusDays(1) -> resources?.getString(R.string.ex_automation_yesterday_at, time) ?: "昨天 $time"
        else -> if (target.year == today.year) {
            resources?.getString(R.string.ex_automation_date_at, target.monthValue, target.dayOfMonth, time)
                ?: "${target.monthValue}月${target.dayOfMonth}日 $time"
        } else {
            resources?.getString(R.string.ex_automation_full_date_at, target.year, target.monthValue, target.dayOfMonth, time)
                ?: "${target.year}年${target.monthValue}月${target.dayOfMonth}日 $time"
        }
    }
}
