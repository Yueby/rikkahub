package me.rerere.rikkahub.enhancement.automation

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AUTOMATION_GUARD_CHANNEL_ID
import me.rerere.rikkahub.AUTOMATION_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.phoneUseActionOf
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.model.GenerationPhase
import me.rerere.rikkahub.data.model.activeToolOrNull
import me.rerere.rikkahub.data.model.generationPhase
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.phoneuse.DevicePinStore
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.PrivilegedPhoneController
import me.rerere.rikkahub.phoneuse.RelockResult
import me.rerere.rikkahub.phoneuse.ShizukuPhoneBridge
import me.rerere.rikkahub.phoneuse.ShizukuStatus
import me.rerere.rikkahub.phoneuse.WakeCancelledException
import me.rerere.rikkahub.service.ChatService
import org.koin.android.ext.android.inject
import kotlin.uuid.Uuid

internal fun formatAutomationProgress(taskName: String, message: UIMessage?, processingStatus: String?): String {
    if (!processingStatus.isNullOrBlank()) return "$taskName · $processingStatus"
    val tool = activeAutomationTool(message)
    val action = when {
        tool?.toolName == PHONE_USE_TOOL_NAME -> when (phoneUseActionOf(tool.input)) {
            "open_app" -> "打开应用"
            "observe" -> "读取屏幕"
            "screenshot" -> "截屏"
            "tap" -> "点击屏幕"
            "long_press" -> "长按屏幕"
            "swipe" -> "滑动屏幕"
            "scroll" -> "滚动页面"
            "type" -> "输入文本"
            "press" -> "按键"
            "list_apps" -> "查找应用"
            "wait" -> "等待界面"
            else -> "操作手机"
        }
        tool != null -> "调用 ${tool.toolName}"
        else -> when (message?.generationPhase()) {
            is GenerationPhase.Thinking -> "思考"
            is GenerationPhase.Writing -> "生成回复"
            else -> "执行"
        }
    }
    return "$taskName · 正在$action…"
}

private fun activeAutomationTool(message: UIMessage?): UIMessagePart.Tool? {
    val tools = message?.getTools().orEmpty()
    return tools.activeToolOrNull { it } ?: tools.lastOrNull { !it.isExecuted }
}

private fun formatAutomationProgress(
    context: Context,
    taskName: String,
    message: UIMessage?,
    processingStatus: String?,
): String {
    if (!processingStatus.isNullOrBlank()) return "$taskName · $processingStatus"
    val tool = activeAutomationTool(message)
    val progress = when {
        tool?.toolName == PHONE_USE_TOOL_NAME -> context.getString(
            when (phoneUseActionOf(tool.input)) {
                "open_app" -> R.string.ex_automation_progress_open_app
                "observe" -> R.string.ex_automation_progress_observe
                "screenshot" -> R.string.ex_automation_progress_screenshot
                "tap" -> R.string.ex_automation_progress_tap
                "long_press" -> R.string.ex_automation_progress_long_press
                "swipe" -> R.string.ex_automation_progress_swipe
                "scroll" -> R.string.ex_automation_progress_scroll
                "type" -> R.string.ex_automation_progress_type
                "press" -> R.string.ex_automation_progress_press
                "list_apps" -> R.string.ex_automation_progress_list_apps
                "wait" -> R.string.ex_automation_progress_wait
                else -> R.string.ex_automation_progress_phone_use
            }
        )
        tool != null -> context.getString(R.string.ex_automation_progress_call_tool, tool.toolName)
        else -> context.getString(
            when (message?.generationPhase()) {
                is GenerationPhase.Thinking -> R.string.ex_automation_progress_thinking
                is GenerationPhase.Writing -> R.string.ex_automation_progress_writing
                else -> R.string.ex_automation_progress_running
            }
        )
    }
    return "$taskName · $progress"
}

data class ActiveAutomationRun(
    val taskId: String,
    val conversationId: Uuid,
    val showFloatingBubble: Boolean,
)

internal fun AutomationTask.acceptsRun(
    triggerAt: Long,
    isManual: Boolean,
    isRetry: Boolean,
    isSnooze: Boolean,
    expectedConfigRevision: Long? = null,
): Boolean = when {
    isRetry || isSnooze -> acceptsFollowUp(expectedConfigRevision)
    isManual -> true
    else -> matchesScheduledTrigger(triggerAt)
}

internal fun AutomationTask.acceptsFollowUp(expectedConfigRevision: Long?): Boolean =
    enabled && configRevision == expectedConfigRevision

internal fun AutomationTask.shouldRetryRun(
    status: AutomationRunStatus,
    isManual: Boolean,
    isRetry: Boolean,
    awaitingApproval: Boolean,
): Boolean = retryOnFailure && !isManual && !isRetry && !awaitingApproval &&
    (status == AutomationRunStatus.FAILED || status == AutomationRunStatus.TIMEOUT)

internal enum class GuardDecision(val summary: String, @StringRes val summaryRes: Int) {
    SKIP("亮屏使用中，已跳过本次执行", R.string.ex_automation_guard_skipped),
    SNOOZE("亮屏使用中，已推迟 5 分钟", R.string.ex_automation_guard_snoozed),
    NOTIFICATIONS_UNAVAILABLE(
        "亮屏保护已开启，但通知权限或亮屏提示渠道未开启，已跳过本次执行",
        R.string.ex_automation_guard_unavailable,
    ),
}

internal fun automationGuardNotificationDecision(appNotificationsEnabled: Boolean, channelImportance: Int?): GuardDecision? =
    if (!appNotificationsEnabled || channelImportance == null || channelImportance == NotificationManager.IMPORTANCE_NONE) {
        GuardDecision.NOTIFICATIONS_UNAVAILABLE
    } else {
        null
    }

internal fun automationGuardNotificationDecision(context: Context): GuardDecision? = automationGuardNotificationDecision(
    areAppNotificationsEnabled(context),
    context.getSystemService(NotificationManager::class.java)
        .getNotificationChannel(AUTOMATION_GUARD_CHANNEL_ID)?.importance,
)

internal class AutomationScreenGuard(private val taskId: String) {
    val id = Uuid.random().toString()
    private val decision = CompletableDeferred<GuardDecision>()

    fun decide(taskId: String?, guardId: String?, value: GuardDecision) {
        if (taskId == this.taskId && guardId == id) decision.complete(value)
    }

    suspend fun awaitDecision(): GuardDecision? = withTimeoutOrNull(5_000L) { decision.await() }
}

class AutomationForegroundService : Service() {
    private sealed interface WorkItem {
        data class RunTask(
            val taskId: String,
            val isManual: Boolean,
            val triggerAt: Long,
            val isRetry: Boolean = false,
            val isSnooze: Boolean = false,
            val expectedConfigRevision: Long? = null,
        ) : WorkItem
        data object TestUnlock : WorkItem
    }

    private data class RunResult(val status: AutomationRunStatus, val summary: String)

    private val store: AutomationStore by inject()
    private val scheduler: AutomationScheduler by inject()
    private val phoneUseManager: PhoneUseManager by inject()
    private val shizukuPhoneBridge: ShizukuPhoneBridge by inject()
    private val devicePinStore: DevicePinStore by inject()
    private val chatService: ChatService by inject()
    private val appEventBus: AppEventBus by inject()
    private val appScope: AppScope by inject()

    private val work = Channel<WorkItem>(Channel.UNLIMITED, onUndeliveredElement = ::releaseClaim)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // These fields are read and written on the main thread.
    private var activeWork: Job? = null
    private var pendingItems = 0
    private var lastStartId = 0
    @Volatile
    private var activeRunId: String? = null
    @Volatile
    private var activeGuard: AutomationScreenGuard? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for (item in work) {
                try {
                    supervisorScope {
                        val job = launch(start = CoroutineStart.LAZY) {
                            executionMutex.withLock {
                                try {
                                    when (item) {
                                        is WorkItem.RunTask -> runTask(item)
                                        WorkItem.TestUnlock -> testUnlock()
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e(TAG, "Automation work failed", e)
                                }
                            }
                        }
                        withContext(Dispatchers.Main.immediate) {
                            activeWork = job
                            job.start()
                        }
                        job.join()
                    }
                } finally {
                    releaseClaim(item)
                }
                withContext(Dispatchers.Main.immediate) {
                    activeWork = null
                    pendingItems--
                    stopIfIdle()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun enqueue(item: WorkItem) {
        if (item is WorkItem.RunTask) {
            synchronized(claimedTaskIds) {
                claimedTaskIds[item.taskId] = (claimedTaskIds[item.taskId] ?: 0) + 1
            }
        }
        if (work.trySend(item).isSuccess) pendingItems++ else releaseClaim(item)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val action = intent?.action
        if (intent != null && (action == ACTION_GUARD_SKIP || action == ACTION_GUARD_SNOOZE)) {
            activeGuard?.decide(
                intent.getStringExtra(AutomationAlarmReceiver.EXTRA_TASK_ID),
                intent.getStringExtra(EXTRA_GUARD_ID),
                if (action == ACTION_GUARD_SKIP) GuardDecision.SKIP else GuardDecision.SNOOZE,
            )
        } else if (intent != null && action == ACTION_CANCEL) {
            val taskId = intent.getStringExtra(AutomationAlarmReceiver.EXTRA_TASK_ID)
            val runId = intent.getStringExtra(EXTRA_RUN_ID)
            if (taskId != null && taskId == runningTaskId.value && (runId == null || runId == activeRunId)) {
                activeWork?.cancel()
            }
        } else {
            val items = when (intent?.action) {
                ACTION_RUN -> {
                    val manual = intent.getBooleanExtra(AutomationAlarmReceiver.EXTRA_MANUAL, false)
                    val triggerAt = intent.getLongExtra(AutomationAlarmReceiver.EXTRA_TRIGGER_AT, 0L)
                    val isRetry = intent.getBooleanExtra(AutomationAlarmReceiver.EXTRA_IS_RETRY, false)
                    val isSnooze = intent.getBooleanExtra(AutomationAlarmReceiver.EXTRA_IS_SNOOZE, false)
                    val expectedConfigRevision = intent.automationConfigRevision()
                    intent.getStringArrayListExtra(AutomationAlarmReceiver.EXTRA_TASK_IDS).orEmpty()
                        .map { WorkItem.RunTask(it, manual, triggerAt, isRetry, isSnooze, expectedConfigRevision) }
                }
                AutomationAlarmReceiver.ACTION_TEST_UNLOCK -> listOf(WorkItem.TestUnlock)
                else -> emptyList()
            }
            if (items.isNotEmpty()) {
                if (pendingItems == 0) {
                    try {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            foregroundNotification(getString(R.string.ex_automation_preparing)).build(),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Unable to enter foreground", e)
                        val tasks = items.filterIsInstance<WorkItem.RunTask>()
                        val first = tasks.firstOrNull()
                        appScope.launch(Dispatchers.IO) {
                            recordAutomationStartFailure(
                                applicationContext,
                                store,
                                scheduler,
                                tasks.map { it.taskId },
                                first?.isManual == true,
                                first?.triggerAt ?: 0L,
                                first?.isRetry == true,
                                first?.isSnooze == true,
                                first?.expectedConfigRevision,
                            )
                        }
                        stopIfIdle()
                        return START_NOT_STICKY
                    }
                }
                val scheduled = items.firstOrNull() as? WorkItem.RunTask
                if (scheduled != null && !scheduled.isManual && !scheduled.isRetry && !scheduled.isSnooze &&
                    scheduled.triggerAt > 0L
                ) {
                    // Keep the service alive while resolving every task due at delivery, including later alarms.
                    pendingItems++
                    scope.launch {
                        try {
                            scheduler.consumeAlarm { due ->
                                withContext(Dispatchers.Main.immediate) {
                                    due.forEach { (task, trigger) ->
                                        enqueue(WorkItem.RunTask(task.id, false, trigger))
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Could not resolve scheduled tasks", e)
                            reschedule(scheduled.triggerAt)
                        } finally {
                            withContext(Dispatchers.Main.immediate) {
                                pendingItems--
                                stopIfIdle()
                            }
                        }
                    }
                } else {
                    items.forEach(::enqueue)
                }
            }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        work.cancel()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun stopIfIdle() {
        if (pendingItems == 0) stopSelf(lastStartId)
    }

    private suspend fun runTask(item: WorkItem.RunTask) {
        scheduler.consumeFollowUpAlarm(item.taskId, item.triggerAt, item.isRetry, item.isSnooze, item.expectedConfigRevision)
        val startedAt = System.currentTimeMillis()
        val wakeLock = newWakeLock()
        val scheduledTrigger = item.triggerAt.takeIf { !item.isManual && !item.isRetry && !item.isSnooze && it > 0L }
        var claimedTask: AutomationTask? = null
        store.updateTask(item.taskId) { latest ->
            if (!latest.acceptsRun(item.triggerAt, item.isManual, item.isRetry, item.isSnooze, item.expectedConfigRevision)) {
                return@updateTask latest
            }
            claimedTask = latest
            latest.withRunStartedAt(startedAt, scheduledTrigger).copy(
                lastStatus = AutomationRunStatus.RUNNING,
                lastSummary = getString(R.string.ex_automation_progress_running),
                lastConversationId = null,
                lastRunAssistantId = latest.assistantId,
            )
        }
        val task = claimedTask
        if (task == null) {
            if (!item.isRetry && !item.isSnooze) reschedule()
            return
        }

        val runId = Uuid.random().toString()
        activeRunId = runId
        mutableRunningTaskId.value = task.id
        val startedRevision = task.configRevision
        val originTriggerAt = item.triggerAt.takeIf { it > 0L } ?: startedAt
        val timeoutSeconds = task.timeoutSeconds.coerceIn(30, 600)
        var screenLock: PowerManager.WakeLock? = null
        var result = RunResult(AutomationRunStatus.SKIPPED, getString(R.string.ex_automation_run_cancelled))
        var conversationId: Uuid? = null
        var wokeOrUnlockedByUs = false
        var awaitingApproval = false
        var snoozeRequested = false
        try {
            wakeLock.acquire((timeoutSeconds + 60) * 1000L)
            updateForeground(task.name)

            awaitScreenGuard(item, task)?.let { decision ->
                snoozeRequested = decision == GuardDecision.SNOOZE
                result = RunResult(AutomationRunStatus.SKIPPED, getString(decision.summaryRes))
                return
            }

            val assistantId = Uuid.parse(task.assistantId)
            val targetId = resolveConversationId(task)
            chatService.preflightAutomationTurn(targetId, assistantId)?.let {
                awaitingApproval = it == "会话正在等待工具审批"
                error(it)
            }
            if (task.unlockBeforeRun && PhoneUseManager.isSupported) {
                updateForeground("${task.name} · ${getString(R.string.ex_automation_waking_and_unlocking)}")
                val controller = awaitPrivilegedController()
                phoneUseManager.deviceMutex.withLock {
                    val keyguard = getSystemService(KeyguardManager::class.java)
                    if (controller == null) {
                        check(!keyguard.isKeyguardLocked) {
                            getString(R.string.ex_automation_device_locked)
                        }
                    } else if (keyguard.isKeyguardLocked || controller.isDeviceLocked() ||
                        !controller.isScreenInteractive()) {
                        phoneUseManager.screenRevision++
                        val unlock = devicePinStore.usePinBytes { pin -> controller.wakeAndUnlock(pin) }
                        wokeOrUnlockedByUs = unlock.wokeOrUnlockedByUs
                        check(unlock.unlocked) { unlock.error ?: getString(R.string.ex_automation_unlock_failed) }
                    }
                    val power = getSystemService(PowerManager::class.java)
                    if (power.isInteractive) {
                        @Suppress("DEPRECATION")
                        screenLock = power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "RikkaHub:AutomationScreen")
                        screenLock?.acquire((timeoutSeconds + 30) * 1000L)
                    }
                }
            }

            conversationId = targetId
            val run = ActiveAutomationRun(task.id, targetId, task.unlockBeforeRun && PhoneUseManager.isSupported)
            mutableActiveRun.value = run
            val outcome = withTimeoutOrNull(timeoutSeconds * 1000L) {
                val phoneUseObserver = if (!run.showFloatingBubble && PhoneUseManager.isSupported) {
                    launch(start = CoroutineStart.UNDISPATCHED) { watchPhoneUse(run) }
                } else {
                    null
                }
                val requesting = "${task.name} · ${getString(R.string.ex_automation_requesting_model)}"
                updateForeground(requesting)
                val progressObserver = launch(start = CoroutineStart.UNDISPATCHED) {
                    val messages = appEventBus.events.transform<AppEvent, UIMessage?> { event ->
                        if (event is AppEvent.ChatGenerationUpdate && event.conversationId == targetId) {
                            emit(event.lastMessage)
                        }
                    }.onStart { emit(null) }
                    combine(messages, chatService.getProcessingStatusFlow(targetId)) { message, status ->
                        if (message == null && status.isNullOrBlank()) {
                            requesting
                        } else {
                            formatAutomationProgress(this@AutomationForegroundService, task.name, message, status)
                        }
                    }.conflate().distinctUntilChanged().dropWhile { it == requesting }.collect { text ->
                        updateForeground(text)
                        delay(400L)
                    }
                }
                try {
                    chatService.runAutomationTurn(
                        targetId,
                        assistantId,
                        task.prompt,
                        task.approvalMode,
                        task.name,
                        modelIdOverride = task.modelIdOverride?.let { runCatching { Uuid.parse(it) }.getOrNull() },
                        reasoningLevelOverride = task.reasoningLevelOverride,
                    )
                } finally {
                    progressObserver.cancel()
                    phoneUseObserver?.cancel()
                }
            }
            result = when {
                outcome == null -> RunResult(AutomationRunStatus.TIMEOUT, getString(R.string.ex_automation_run_timed_out, timeoutSeconds))
                outcome.success -> RunResult(
                    AutomationRunStatus.SUCCESS,
                    outcome.summary.trim().take(240).ifBlank { getString(R.string.ex_automation_run_complete) }
                )
                else -> RunResult(AutomationRunStatus.FAILED, (outcome.error ?: outcome.summary).trim().take(240))
            }
            awaitingApproval = outcome?.awaitingApproval == true ||
                (outcome == null && chatService.getConversationFlow(targetId).value.isAwaitingToolApproval)
        } catch (e: CancellationException) {
            if (e is WakeCancelledException) wokeOrUnlockedByUs = true
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Automation task failed", e)
            result = RunResult(AutomationRunStatus.FAILED, e.message?.take(240) ?: getString(R.string.ex_automation_run_failed))
        } finally {
            withContext(NonCancellable) {
                mutableActiveRun.value = null
                try {
                    screenLock?.let { if (it.isHeld) it.release() }
                    if (wokeOrUnlockedByUs && task.relockAfterRun) {
                        updateForeground("${task.name} · ${getString(R.string.ex_automation_relocking)}")
                        delay(1000L)
                        result = result.copy(summary = result.summary + relockWarning())
                    }
                    val persistedId = conversationId?.let { id ->
                        runCatching { id.takeIf { chatService.isConversationPersisted(it) } }
                            .onFailure { Log.w(TAG, "Could not resolve automation conversation", it) }
                            .getOrNull()
                    }
                    runCatching {
                        store.updateTask(task.id) {
                            // Keep a one-shot task enabled until its retry or snooze has been consumed.
                            val stillCurrent = it.acceptsFollowUp(startedRevision)
                            val followUpScheduled = when {
                                stillCurrent && snoozeRequested -> runCatching {
                                    scheduler.scheduleSnoozedTaskRun(task.id, originTriggerAt, startedRevision, item.isRetry)
                                }.onFailure { error ->
                                    Log.w(TAG, "Could not snooze automation", error)
                                    result = result.copy(summary = getString(R.string.ex_automation_guard_snooze_failed))
                                }.isSuccess
                                stillCurrent && task.shouldRetryRun(result.status, item.isManual, item.isRetry, awaitingApproval) ->
                                    runCatching {
                                        scheduler.scheduleRetryTaskRun(task.id, originTriggerAt, startedRevision)
                                        result = result.copy(summary = getString(R.string.ex_automation_retry_scheduled, result.summary))
                                    }.onFailure { error -> Log.w(TAG, "Could not retry automation", error) }.isSuccess
                                snoozeRequested -> {
                                    result = result.copy(summary = getString(R.string.ex_automation_guard_skipped))
                                    false
                                }
                                else -> false
                            }
                            val completedOnce = stillCurrent && !item.isManual &&
                                task.scheduleType == AutomationScheduleType.ONCE && !followUpScheduled
                            it.copy(
                                enabled = it.enabled && !completedOnce,
                                lastStatus = result.status,
                                lastSummary = result.summary,
                                lastConversationId = persistedId?.toString(),
                                lastRunAssistantId = task.assistantId,
                                recentRuns = AutomationStore.appendRunRecord(
                                    it.recentRuns,
                                    AutomationRunRecord(
                                        startedAt = startedAt,
                                        finishedAt = System.currentTimeMillis(),
                                        status = result.status,
                                        summary = result.summary,
                                        conversationId = persistedId?.toString(),
                                        isManual = item.isManual,
                                        isRetry = item.isRetry,
                                        ownerAssistantId = task.assistantId,
                                    ),
                                ),
                            )
                        }
                    }.onFailure { Log.e(TAG, "Could not save automation result", it) }
                    postResult(this@AutomationForegroundService, task.name, result.summary, persistedId, task.id)
                } finally {
                    mutableRunningTaskId.value = null
                    activeRunId = null
                    if (wakeLock.isHeld) wakeLock.release()
                    reschedule()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun awaitScreenGuard(item: WorkItem.RunTask, task: AutomationTask): GuardDecision? {
        if (item.isManual || !task.guardWhenScreenActive || !PhoneUseManager.isSupported) return null
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!power.isInteractive || keyguard.isKeyguardLocked) return null
        automationGuardNotificationDecision(this)?.let { return it }

        val guard = AutomationScreenGuard(task.id)
        val notifications = getSystemService(NotificationManager::class.java)
        val skip = guardAction(ACTION_GUARD_SKIP, task.id, guard.id)
        val snooze = guardAction(ACTION_GUARD_SNOOZE, task.id, guard.id)
        activeGuard = guard
        try {
            val notification = NotificationCompat.Builder(this, AUTOMATION_GUARD_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_rikkahub)
                .setContentTitle(getString(R.string.ex_automation_guard_title))
                .setContentText(getString(R.string.ex_automation_guard_countdown, task.name))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .addAction(0, getString(R.string.ex_automation_guard_skip), skip)
                .addAction(0, getString(R.string.ex_automation_guard_snooze), snooze)
                .build()
            val posted = runCatching { notifications.notify(GUARD_NOTIFICATION_ID, notification) }
                .onFailure { Log.w(TAG, "Unable to post automation screen guard", it) }
                .isSuccess
            if (!posted) return GuardDecision.NOTIFICATIONS_UNAVAILABLE
            return guard.awaitDecision() ?: automationGuardNotificationDecision(this)
        } finally {
            activeGuard = null
            notifications.cancel(GUARD_NOTIFICATION_ID)
            skip.cancel()
            snooze.cancel()
        }
    }

    private fun guardAction(action: String, taskId: String, guardId: String): PendingIntent = PendingIntent.getService(
        this,
        0,
        serviceIntent(this, action).apply {
            data = Uri.fromParts("automation-guard", guardId, null)
            putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_GUARD_ID, guardId)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private suspend fun watchPhoneUse(run: ActiveAutomationRun) {
        // 固定会话可能还留着上一轮的回复。只在本轮工具真正开始执行后显示，流式参数和等待审批不算。
        val replyId = chatService.getReplyMessageIdFlow(run.conversationId)
        val previousReplyId = replyId.value
        combine(replyId, chatService.getConversationFlow(run.conversationId)) { id, conversation ->
            if (id == null || id == previousReplyId) return@combine false
            val reply = conversation.messageNodes.asReversed().firstNotNullOfOrNull { node ->
                node.messages.firstOrNull { it.id == id }
            }
            reply?.getTools()?.any { it.toolName == PHONE_USE_TOOL_NAME && it.startedAt != null } == true
        }.first { it }
        mutableActiveRun.value = run.copy(showFloatingBubble = true)
    }

    private suspend fun resolveConversationId(task: AutomationTask): Uuid {
        if (task.conversationMode == AutomationConversationMode.NEW_CONVERSATION) return Uuid.random()
        task.fixedConversationId?.let { runCatching { Uuid.parse(it) }.getOrNull() }?.let { return it }
        val id = Uuid.random()
        store.updateTask(task.id) { current ->
            if (current.assistantId == task.assistantId && current.conversationMode == task.conversationMode &&
                current.fixedConversationId == task.fixedConversationId) {
                current.copy(fixedConversationId = id.toString())
            } else {
                current
            }
        }
        return id
    }

    private suspend fun testUnlock() {
        val wakeLock = newWakeLock()
        val title = getString(R.string.ex_automation_unlock_test)
        var summary = getString(R.string.ex_automation_unlock_test_cancelled)
        var unlocked = false
        var shouldRelock = false
        try {
            wakeLock.acquire(60_000L)
            updateForeground(title)
            awaitPrivilegedController()
            val result = phoneUseManager.deviceMutex.withLock {
                phoneUseManager.screenRevision++
                shizukuPhoneBridge.testUnlock(devicePinStore)
            }
            unlocked = result.unlocked
            shouldRelock = result.wokeOrUnlockedByUs
            summary = when {
                !result.unlocked -> result.error ?: getString(R.string.ex_automation_unlock_test_failed)
                !shouldRelock -> getString(R.string.ex_automation_unlock_test_not_locked)
                else -> getString(R.string.ex_automation_unlock_test_success)
            }
        } catch (e: CancellationException) {
            if (e is WakeCancelledException) shouldRelock = true
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unlock test failed", e)
            summary = e.message ?: getString(R.string.ex_automation_unlock_test_failed)
        } finally {
            withContext(NonCancellable) {
                postResult(this@AutomationForegroundService, title, summary, highPriority = true)
                if (unlocked && shouldRelock) {
                    runCatching {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@AutomationForegroundService, summary, Toast.LENGTH_SHORT).show()
                        }
                    }.onFailure { Log.w(TAG, "Unable to show unlock test toast", it) }
                }
                if (shouldRelock) {
                    delay(if (unlocked) 2_500L else 2_000L)
                    val warning = relockWarning()
                    if (warning.isNotEmpty()) {
                        summary += warning
                        postResult(this@AutomationForegroundService, title, summary, highPriority = true)
                    }
                }
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    private suspend fun awaitPrivilegedController(): PrivilegedPhoneController? {
        withContext(Dispatchers.Main.immediate) { shizukuPhoneBridge.refreshStatus() }
        return when (phoneUseManager.shizukuStatus.value) {
            ShizukuStatus.CONNECTING, ShizukuStatus.READY ->
                withTimeoutOrNull(6000L) { phoneUseManager.privilegedController.filterNotNull().first() }
            else -> null
        }
    }

    private suspend fun relockWarning(): String = phoneUseManager.deviceMutex.withLock {
        phoneUseManager.screenRevision++
        val relock = runCatching { shizukuPhoneBridge.sleepAndVerifyLocked() }
            .onFailure { Log.w(TAG, "Could not relock device", it) }
            .getOrDefault(RelockResult(false, false))
        when {
            !relock.screenOff -> getString(R.string.ex_automation_relock_failed_suffix)
            !relock.locked -> getString(R.string.ex_automation_relock_delayed_suffix)
            else -> ""
        }
    }

    private suspend fun reschedule(deliveredTrigger: Long? = null) {
        try {
            scheduler.maintainSchedule(deliveredTrigger)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Unable to reschedule automation", e)
        }
    }

    private fun newWakeLock(): PowerManager.WakeLock =
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RikkaHub:Automation")

    @SuppressLint("MissingPermission")
    private fun updateForeground(text: String) {
        runCatching {
            getSystemService(
                NotificationManager::class.java
            ).notify(NOTIFICATION_ID, foregroundNotification(text).build())
        }.onFailure { Log.w(TAG, "Unable to update automation progress", it) }
    }

    private fun foregroundNotification(text: String) =
        NotificationCompat.Builder(this, AUTOMATION_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle(getString(R.string.ex_automation_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply {
                val taskId = runningTaskId.value ?: return@apply
                val runId = activeRunId ?: return@apply
                val cancel = serviceIntent(this@AutomationForegroundService, ACTION_CANCEL).apply {
                    data = Uri.fromParts("automation-cancel", runId, null)
                    putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskId)
                    putExtra(EXTRA_RUN_ID, runId)
                }
                val stop = PendingIntent.getService(
                    this@AutomationForegroundService,
                    0,
                    cancel,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                addAction(NotificationCompat.Action(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.stop), stop))
            }

    companion object {
        private const val TAG = "AutomationFgs"
        private const val ACTION_RUN = "me.rerere.rikkahub.action.AUTOMATION_RUN"
        private const val ACTION_CANCEL = "me.rerere.rikkahub.action.AUTOMATION_CANCEL"
        private const val ACTION_GUARD_SKIP = "me.rerere.rikkahub.action.AUTOMATION_GUARD_SKIP"
        private const val ACTION_GUARD_SNOOZE = "me.rerere.rikkahub.action.AUTOMATION_GUARD_SNOOZE"
        private const val EXTRA_GUARD_ID = "guard_id"
        private const val EXTRA_RUN_ID = "run_id"
        private const val NOTIFICATION_ID = 2203
        private const val RESULT_NOTIFICATION_ID = 2204
        private const val GUARD_NOTIFICATION_ID = 2205
        private val executionMutex = Mutex()

        // A manual run and an alarm can both be queued for the same task.
        private val claimedTaskIds = mutableMapOf<String, Int>()

        internal fun claimedTaskIdsSnapshot(): Set<String> = synchronized(claimedTaskIds) {
            claimedTaskIds.keys.toSet()
        }

        private fun releaseClaim(item: WorkItem) {
            if (item !is WorkItem.RunTask) return
            synchronized(claimedTaskIds) {
                val count = claimedTaskIds[item.taskId] ?: return
                if (count == 1) claimedTaskIds.remove(item.taskId) else claimedTaskIds[item.taskId] = count - 1
            }
        }

        private val mutableRunningTaskId = MutableStateFlow<String?>(null)
        val runningTaskId: StateFlow<String?> = mutableRunningTaskId.asStateFlow()
        private val mutableActiveRun = MutableStateFlow<ActiveAutomationRun?>(null)
        val activeRun: StateFlow<ActiveAutomationRun?> = mutableActiveRun.asStateFlow()

        fun startTask(context: Context, taskId: String, isManual: Boolean = false) =
            startTasks(context, listOf(taskId), isManual, 0L)

        internal fun startTasks(
            context: Context,
            taskIds: List<String>,
            isManual: Boolean,
            triggerAt: Long,
            isRetry: Boolean = false,
            isSnooze: Boolean = false,
            expectedConfigRevision: Long? = null,
        ) {
            val intent = serviceIntent(context, ACTION_RUN).apply {
                putStringArrayListExtra(AutomationAlarmReceiver.EXTRA_TASK_IDS, ArrayList(taskIds))
                putExtra(AutomationAlarmReceiver.EXTRA_MANUAL, isManual)
                putExtra(AutomationAlarmReceiver.EXTRA_TRIGGER_AT, triggerAt)
                putExtra(AutomationAlarmReceiver.EXTRA_IS_RETRY, isRetry)
                putExtra(AutomationAlarmReceiver.EXTRA_IS_SNOOZE, isSnooze)
                expectedConfigRevision?.let { putExtra(AutomationAlarmReceiver.EXTRA_CONFIG_REVISION, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startUnlockTest(context: Context) {
            ContextCompat.startForegroundService(
                context,
                serviceIntent(context, AutomationAlarmReceiver.ACTION_TEST_UNLOCK)
            )
        }

        fun cancelByConversation(context: Context, conversationId: Uuid) {
            val run = activeRun.value ?: return
            if (run.conversationId == conversationId) cancelRunning(context, run.taskId)
        }

        fun cancelRunning(context: Context, taskId: String) {
            context.startService(
                serviceIntent(context, ACTION_CANCEL).putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskId)
            )
        }

        @SuppressLint("MissingPermission")
        internal fun postResult(
            context: Context,
            name: String,
            text: String,
            conversationId: Uuid? = null,
            notificationKey: String = "unlock_test",
            highPriority: Boolean = false,
        ) {
            val intent = conversationId?.let { conversationIntent(context, it.toString()) }
                ?: Intent(context, RouteActivity::class.java)
            intent.data = Uri.fromParts("automation-result", notificationKey, null)
            val open = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val channelId = if (highPriority) AUTOMATION_GUARD_CHANNEL_ID else AUTOMATION_NOTIFICATION_CHANNEL_ID
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_stat_rikkahub)
                .setContentTitle(name)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(
                    if (highPriority) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE
                )
                .build()
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    .notify(notificationKey, RESULT_NOTIFICATION_ID, notification)
            }.onFailure { Log.w(TAG, "Unable to post automation result", it) }
        }

        private fun serviceIntent(context: Context, action: String): Intent =
            Intent(context, AutomationForegroundService::class.java).setAction(action)
    }
}
