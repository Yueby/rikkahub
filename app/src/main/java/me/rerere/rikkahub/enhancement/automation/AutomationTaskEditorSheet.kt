package me.rerere.rikkahub.enhancement.automation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.launch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Notification02
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.SlidersHorizontal
import me.rerere.hugeicons.stroke.SquareLock02
import me.rerere.hugeicons.stroke.SquareUnlock02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.ui.components.ai.AssistantPickerSheet
import me.rerere.rikkahub.ui.components.ai.ModelField
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.ReasoningPicker
import me.rerere.rikkahub.ui.components.ai.ToolApprovalModeField
import me.rerere.rikkahub.ui.components.ai.icon
import me.rerere.rikkahub.ui.components.ai.label
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.ConnectedMultiChoiceButtons
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.components.ToggleSurface
import me.rerere.ui.theme.semanticColors
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.uuid.Uuid

private val SCHEDULE_TYPE_OPTIONS = listOf(
    AutomationScheduleType.WEEKLY,
    AutomationScheduleType.DAILY,
    AutomationScheduleType.ONCE,
)

private val WEEKDAYS = (1..7).toList()

private val CONVERSATION_MODE_OPTIONS = listOf(
    AutomationConversationMode.REUSE_CONVERSATION,
    AutomationConversationMode.NEW_CONVERSATION,
)

private val TIMEOUT_OPTIONS = listOf(60, 180, 300)

private val RANDOM_OFFSET_OPTIONS = listOf(0, 3, 5, 10)

private sealed interface TimePickerTarget {
    data object AddRecurring : TimePickerTarget
    data class EditRecurring(val index: Int, val current: AutomationTimeOfDay) : TimePickerTarget
    data class PickOneShot(val initial: AutomationTimeOfDay) : TimePickerTarget
}

@Composable
fun AutomationTaskEditorSheet(
    initialTask: AutomationTask?,
    isEditingExisting: Boolean,
    onDismiss: () -> Unit,
    onSave: (AutomationTask) -> Unit,
) {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val settingsStore: SettingsStore = koinInject()
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val zoneId = remember { ZoneId.systemDefault() }

    val fallbackAssistantId = remember(settings.assistants, settings.assistantId) {
        settings.assistants.find { it.id == settings.assistantId }?.id?.toString()
            ?: settings.assistants.firstOrNull()?.id?.toString()
            ?: settings.getCurrentAssistant().id.toString()
    }

    val seedKey = remember(initialTask, isEditingExisting) {
        "${initialTask?.id.orEmpty()}:$isEditingExisting"
    }

    var name by remember(seedKey) { mutableStateOf(initialTask?.name.orEmpty()) }
    var selectedAssistantId by remember(seedKey) {
        mutableStateOf(
            if (isEditingExisting && initialTask != null) {
                initialTask.assistantId
            } else {
                initialTask?.assistantId?.takeIf { id -> settings.assistants.any { it.id.toString() == id } }
                    ?: fallbackAssistantId
            }
        )
    }
    var prompt by remember(seedKey) { mutableStateOf(initialTask?.prompt.orEmpty()) }
    var scheduleType by remember(seedKey) {
        mutableStateOf(initialTask?.scheduleType ?: AutomationScheduleType.WEEKLY)
    }
    var daysOfWeek by remember(seedKey) {
        mutableStateOf(initialTask?.daysOfWeek ?: setOf(1, 2, 3, 4, 5))
    }
    var times by remember(seedKey) {
        mutableStateOf(
            initialTask?.times
                ?.takeIf { it.isNotEmpty() }
                ?.distinct()
                ?.sortedWith(compareBy<AutomationTimeOfDay> { it.hour }.thenBy { it.minute })
                ?: listOf(AutomationTimeOfDay(18, 5))
        )
    }
    var oneShotEpochMillis by remember(seedKey) {
        mutableStateOf(initialTask?.oneShotEpochMillis)
    }
    var conversationMode by remember(seedKey) {
        mutableStateOf(initialTask?.conversationMode ?: AutomationConversationMode.REUSE_CONVERSATION)
    }
    var approvalMode by remember(seedKey) {
        mutableStateOf(initialTask?.approvalMode ?: ToolApprovalMode.FULL)
    }
    var unlockBeforeRun by remember(seedKey) {
        mutableStateOf(PhoneUseManager.isSupported && (initialTask?.unlockBeforeRun ?: false))
    }
    var relockAfterRun by remember(seedKey) {
        mutableStateOf(
            if (initialTask == null || !initialTask.unlockBeforeRun) {
                true
            } else {
                initialTask.relockAfterRun
            }
        )
    }
    var timeoutSeconds by remember(seedKey) {
        mutableIntStateOf(initialTask?.timeoutSeconds ?: 180)
    }
    var modelIdOverride by remember(seedKey) {
        mutableStateOf(initialTask?.modelIdOverride)
    }
    var reasoningLevelOverride by remember(seedKey) {
        mutableStateOf(initialTask?.reasoningLevelOverride)
    }
    var cnHolidayMode by remember(seedKey) {
        mutableStateOf(initialTask?.cnHolidayMode ?: AutomationHolidayMode.NONE)
    }
    var randomOffsetMinutes by remember(seedKey) {
        mutableIntStateOf((initialTask?.randomOffsetMinutes ?: 0).coerceIn(0, 30))
    }
    var retryOnFailure by remember(seedKey) {
        mutableStateOf(initialTask?.retryOnFailure ?: false)
    }
    var guardWhenScreenActive by remember(seedKey) {
        mutableStateOf(PhoneUseManager.isSupported && (initialTask?.guardWhenScreenActive ?: false))
    }
    var advancedExpanded by remember(seedKey) { mutableStateOf(false) }

    val initialSnapshot = remember(seedKey) {
        listOf(
            name,
            selectedAssistantId,
            prompt,
            scheduleType,
            daysOfWeek,
            times,
            oneShotEpochMillis,
            conversationMode,
            approvalMode,
            unlockBeforeRun,
            relockAfterRun,
            timeoutSeconds,
            modelIdOverride,
            reasoningLevelOverride,
            cnHolidayMode,
            randomOffsetMinutes,
            retryOnFailure,
            guardWhenScreenActive,
        )
    }
    val hasUnsavedChanges = listOf(
        name,
        selectedAssistantId,
        prompt,
        scheduleType,
        daysOfWeek,
        times,
        oneShotEpochMillis,
        conversationMode,
        approvalMode,
        unlockBeforeRun,
        relockAfterRun,
        timeoutSeconds,
        modelIdOverride,
        reasoningLevelOverride,
        cnHolidayMode,
        randomOffsetMinutes,
        retryOnFailure,
        guardWhenScreenActive,
    ) != initialSnapshot

    var showAssistantPicker by remember { mutableStateOf(false) }
    var showReasoningPicker by remember { mutableStateOf(false) }
    var timePickerTarget by remember { mutableStateOf<TimePickerTarget?>(null) }

    val selectedAssistant = remember(settings.assistants, selectedAssistantId) {
        settings.assistants.find { it.id.toString() == selectedAssistantId }
    }
    val selectedEnabledModel = remember(settings.providers, modelIdOverride) {
        val raw = modelIdOverride ?: return@remember null
        val parsed = runCatching { Uuid.parse(raw) }.getOrNull() ?: return@remember null
        settings.providers
            .asSequence()
            .filter { it.enabled }
            .flatMap { it.models.asSequence() }
            .firstOrNull { it.type == ModelType.CHAT && it.id == parsed }
    }
    val isModelOverrideUnavailable = modelIdOverride != null && selectedEnabledModel == null
    val modelListState = rememberModelListState(
        modelId = selectedEnabledModel?.id,
        providers = settings.providers,
        type = ModelType.CHAT,
    )
    val assistantDefaultModelName = remember(settings, selectedAssistant) {
        settings.findModelById(selectedAssistant?.chatModelId, settings.chatModelId)?.displayName
    }
    val assistantReasoningLevel = selectedAssistant?.reasoningLevel ?: ReasoningLevel.AUTO
    val phoneUseMissing = PhoneUseManager.isSupported &&
        unlockBeforeRun &&
        selectedAssistant != null &&
        LocalToolOption.PhoneUse !in selectedAssistant.localTools

    val nowMillis = System.currentTimeMillis()
    val workdaySelectionValid = cnHolidayMode != AutomationHolidayMode.WORKDAYS_ONLY || daysOfWeek.any { it in 1..5 }
    val scheduleValid = when (scheduleType) {
        AutomationScheduleType.WEEKLY -> daysOfWeek.isNotEmpty() && workdaySelectionValid && times.isNotEmpty()
        AutomationScheduleType.DAILY -> times.isNotEmpty()
        AutomationScheduleType.ONCE -> oneShotEpochMillis?.let { it > nowMillis } == true
    }
    val canSave = name.isNotBlank() &&
        prompt.isNotBlank() &&
        selectedAssistant != null &&
        scheduleValid

    fun buildAndSave() {
        val assistant = selectedAssistant ?: return
        if (scheduleType == AutomationScheduleType.ONCE &&
            (oneShotEpochMillis == null || (oneShotEpochMillis ?: 0L) <= System.currentTimeMillis())
        ) {
            toaster.show(context.getString(R.string.ex_automation_once_time_past), type = ToastType.Warning)
            return
        }
        val normalizedTimes = times
            .distinct()
            .sortedWith(compareBy<AutomationTimeOfDay> { it.hour }.thenBy { it.minute })
        val effectiveHolidayMode = if (scheduleType == AutomationScheduleType.WEEKLY) {
            cnHolidayMode
        } else {
            AutomationHolidayMode.NONE
        }
        val effectiveRandomOffset = if (scheduleType == AutomationScheduleType.ONCE) {
            0
        } else {
            randomOffsetMinutes.coerceIn(0, 30)
        }
        val effectiveGuardWhenScreenActive = PhoneUseManager.isSupported && guardWhenScreenActive
        val saved = if (isEditingExisting && initialTask != null) {
            initialTask.copy(
                name = name.trim(),
                assistantId = assistant.id.toString(),
                prompt = prompt.trim(),
                scheduleType = scheduleType,
                daysOfWeek = daysOfWeek,
                times = normalizedTimes,
                oneShotEpochMillis = if (scheduleType == AutomationScheduleType.ONCE) oneShotEpochMillis else null,
                conversationMode = conversationMode,
                approvalMode = approvalMode,
                unlockBeforeRun = PhoneUseManager.isSupported && unlockBeforeRun,
                relockAfterRun = PhoneUseManager.isSupported && unlockBeforeRun && relockAfterRun,
                timeoutSeconds = timeoutSeconds,
                modelIdOverride = modelIdOverride,
                reasoningLevelOverride = reasoningLevelOverride,
                cnHolidayMode = effectiveHolidayMode,
                randomOffsetMinutes = effectiveRandomOffset,
                retryOnFailure = retryOnFailure,
                guardWhenScreenActive = effectiveGuardWhenScreenActive,
            )
        } else {
            AutomationTask(
                name = name.trim(),
                enabled = true,
                assistantId = assistant.id.toString(),
                prompt = prompt.trim(),
                scheduleType = scheduleType,
                daysOfWeek = daysOfWeek,
                times = normalizedTimes,
                oneShotEpochMillis = if (scheduleType == AutomationScheduleType.ONCE) oneShotEpochMillis else null,
                conversationMode = conversationMode,
                approvalMode = approvalMode,
                unlockBeforeRun = PhoneUseManager.isSupported && unlockBeforeRun,
                relockAfterRun = PhoneUseManager.isSupported && unlockBeforeRun && relockAfterRun,
                timeoutSeconds = timeoutSeconds,
                modelIdOverride = modelIdOverride,
                reasoningLevelOverride = reasoningLevelOverride,
                cnHolidayMode = effectiveHolidayMode,
                randomOffsetMinutes = effectiveRandomOffset,
                retryOnFailure = retryOnFailure,
                guardWhenScreenActive = effectiveGuardWhenScreenActive,
            )
        }
        onSave(saved)
    }

    val scrollState = rememberScrollState()

    EditorSheet(
        page = 0,
        onDismiss = onDismiss,
        hasUnsavedChanges = hasUnsavedChanges,
    ) {
        EditorPage(
            title = stringResource(
                if (isEditingExisting) R.string.ex_automation_edit_task else R.string.ex_automation_create_task
            ),
            onCancel = onDismiss,
            onConfirm = ::buildAndSave,
            confirmEnabled = canSave,
            confirmText = stringResource(R.string.common_save),
            cancelText = stringResource(R.string.cancel),
            scrollState = scrollState,
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                label = { Text(stringResource(R.string.ex_automation_task_name)) },
                placeholder = { Text(stringResource(R.string.ex_automation_task_name_example)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EditorSectionLabel(stringResource(R.string.ex_automation_task_assistant))
                AssistantSelectorField(
                    selectedAssistant = selectedAssistant,
                    isMissingOriginalAssistant = selectedAssistant == null && selectedAssistantId.isNotBlank(),
                    defaultAssistantName = defaultAssistantName,
                    showPhoneUseStatus = PhoneUseManager.isSupported && unlockBeforeRun,
                    onClick = { showAssistantPicker = true },
                )
            }

            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                label = { Text(stringResource(R.string.ex_automation_task_prompt)) },
                placeholder = {
                    Text(
                        if (PhoneUseManager.isSupported) {
                            stringResource(R.string.ex_automation_prompt_example_phone)
                        } else {
                            stringResource(R.string.ex_automation_prompt_example_basic)
                        }
                    )
                },
                minLines = 3,
                maxLines = 6,
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EditorSectionLabel(stringResource(R.string.ex_automation_schedule))
                ConnectedChoiceButtons(
                    options = SCHEDULE_TYPE_OPTIONS,
                    selected = scheduleType,
                    onSelect = { target ->
                        scheduleType = target
                        if (target == AutomationScheduleType.ONCE &&
                            (oneShotEpochMillis == null || (oneShotEpochMillis ?: 0L) <= System.currentTimeMillis())
                        ) {
                            oneShotEpochMillis = System.currentTimeMillis() + 5 * 60_000L
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) { option, selected ->
                    ConnectedChoiceLabel(
                        text = when (option) {
                            AutomationScheduleType.WEEKLY -> stringResource(R.string.ex_automation_weekly)
                            AutomationScheduleType.DAILY -> stringResource(R.string.ex_automation_daily)
                            AutomationScheduleType.ONCE -> stringResource(R.string.ex_automation_once)
                        },
                        selected = selected,
                    )
                }

                when (scheduleType) {
                    AutomationScheduleType.WEEKLY -> {
                        ConnectedMultiChoiceButtons(
                            options = WEEKDAYS,
                            selected = daysOfWeek,
                            onToggle = { day, checked ->
                                daysOfWeek = if (checked) daysOfWeek + day else daysOfWeek - day
                            },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            minHeight = 40.dp,
                        ) { day, selected ->
                            ConnectedChoiceLabel(
                                text = weekdayShortLabel(LocalResources.current, day),
                                selected = selected,
                            )
                        }
                        if (daysOfWeek.isEmpty()) {
                            Text(
                                text = stringResource(R.string.ex_automation_choose_day),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        RecurringTimesRow(
                            times = times,
                            onEdit = { idx, current ->
                                timePickerTarget = TimePickerTarget.EditRecurring(idx, current)
                            },
                            onRemove = { idx ->
                                if (times.size > 1) {
                                    times = times.filterIndexed { i, _ -> i != idx }
                                }
                            },
                            onAdd = { timePickerTarget = TimePickerTarget.AddRecurring },
                        )
                        val workdaysOnly = cnHolidayMode == AutomationHolidayMode.WORKDAYS_ONLY
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CompactSwitchRow(
                                icon = HugeIcons.Calendar03,
                                label = stringResource(R.string.ex_automation_cn_workdays),
                                checked = workdaysOnly,
                                onCheckedChange = { enabled ->
                                    cnHolidayMode = if (enabled) {
                                        AutomationHolidayMode.WORKDAYS_ONLY
                                    } else {
                                        AutomationHolidayMode.NONE
                                    }
                                },
                            )
                            AnimatedVisibility(
                                visible = workdaysOnly,
                                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                            ) {
                                Text(
                                    text = if (workdaySelectionValid) {
                                        stringResource(R.string.ex_automation_cn_workdays_description)
                                    } else {
                                        stringResource(R.string.ex_automation_choose_weekday)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (workdaySelectionValid) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.semanticColors.warning.foreground,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                        }
                    }

                    AutomationScheduleType.DAILY -> {
                        RecurringTimesRow(
                            times = times,
                            onEdit = { idx, current ->
                                timePickerTarget = TimePickerTarget.EditRecurring(idx, current)
                            },
                            onRemove = { idx ->
                                if (times.size > 1) {
                                    times = times.filterIndexed { i, _ -> i != idx }
                                }
                            },
                            onAdd = { timePickerTarget = TimePickerTarget.AddRecurring },
                        )
                    }

                    AutomationScheduleType.ONCE -> {
                        OneShotScheduleSection(
                            oneShotEpochMillis = oneShotEpochMillis,
                            zoneId = zoneId,
                            onUpdateEpochMillis = { oneShotEpochMillis = it },
                            onPickExactTime = {
                                val currentTarget = oneShotEpochMillis?.let {
                                    val zdt = Instant.ofEpochMilli(it).atZone(zoneId)
                                    AutomationTimeOfDay(zdt.hour, zdt.minute)
                                } ?: AutomationTimeOfDay(18, 5)
                                timePickerTarget = TimePickerTarget.PickOneShot(currentTarget)
                            },
                        )
                    }
                }
            }

            AdvancedOptionsSection(
                expanded = advancedExpanded,
                onToggleExpanded = { advancedExpanded = !advancedExpanded },
                scheduleType = scheduleType,
                randomOffsetMinutes = randomOffsetMinutes,
                onRandomOffsetMinutesChange = { randomOffsetMinutes = it },
                retryOnFailure = retryOnFailure,
                onRetryOnFailureChange = { retryOnFailure = it },
                guardWhenScreenActive = guardWhenScreenActive,
                onGuardWhenScreenActiveChange = { guardWhenScreenActive = it },
                selectedEnabledModel = selectedEnabledModel,
                isModelOverrideUnavailable = isModelOverrideUnavailable,
                assistantDefaultModelName = assistantDefaultModelName,
                onOpenModelPicker = { modelListState.open() },
                onClearModelOverride = { modelIdOverride = null },
                reasoningLevelOverride = reasoningLevelOverride,
                assistantReasoningLevel = assistantReasoningLevel,
                onOpenReasoningPicker = { showReasoningPicker = true },
                onClearReasoningOverride = { reasoningLevelOverride = null },
                unlockBeforeRun = unlockBeforeRun,
                onUnlockBeforeRunChange = { unlockBeforeRun = it },
                relockAfterRun = relockAfterRun,
                onRelockAfterRunChange = { relockAfterRun = it },
                phoneUseMissing = phoneUseMissing,
                onEnablePhoneUse = {
                    val assistant = selectedAssistant ?: return@AdvancedOptionsSection
                    val displayName = assistant.name.ifBlank { defaultAssistantName }
                    scope.launch {
                        settingsStore.update { current ->
                            current.copy(
                                assistants = current.assistants.map { item ->
                                    if (item.id == assistant.id &&
                                        LocalToolOption.PhoneUse !in item.localTools
                                    ) {
                                        item.copy(
                                            localTools = item.localTools + LocalToolOption.PhoneUse
                                        )
                                    } else {
                                        item
                                    }
                                }
                            )
                        }
                        toaster.show(
                            message = context.getString(R.string.ex_automation_phone_enabled_for_assistant, displayName),
                            type = ToastType.Success,
                        )
                    }
                },
                approvalMode = approvalMode,
                onApprovalModeChange = { approvalMode = it },
                conversationMode = conversationMode,
                onConversationModeChange = { conversationMode = it },
                timeoutSeconds = timeoutSeconds,
                onTimeoutSecondsChange = { timeoutSeconds = it },
            )
        }
    }

    ModelListSheet(
        state = modelListState,
        onSelect = { model ->
            modelIdOverride = model.id.toString()
        },
    )

    if (showReasoningPicker) {
        ReasoningPicker(
            reasoningLevel = reasoningLevelOverride ?: assistantReasoningLevel,
            onDismissRequest = { showReasoningPicker = false },
            onUpdateReasoningLevel = { level ->
                reasoningLevelOverride = level
            },
            onResetToDefault = if (reasoningLevelOverride != null) {
                {
                    reasoningLevelOverride = null
                    showReasoningPicker = false
                }
            } else {
                null
            },
            resetLabel = stringResource(R.string.ex_automation_restore_assistant_default),
        )
    }

    if (showAssistantPicker) {
        AssistantPickerSheet(
            settings = settings,
            currentAssistantId = selectedAssistant?.id,
            showEditButton = false,
            onAssistantSelected = { assistant ->
                selectedAssistantId = assistant.id.toString()
                showAssistantPicker = false
            },
            onDismiss = { showAssistantPicker = false },
        )
    }

    val activePicker = timePickerTarget
    if (activePicker != null) {
        val initialTime = when (activePicker) {
            TimePickerTarget.AddRecurring -> AutomationTimeOfDay(18, 5)
            is TimePickerTarget.EditRecurring -> activePicker.current
            is TimePickerTarget.PickOneShot -> activePicker.initial
        }
        AutomationTimePickerDialog(
            initialTime = initialTime,
            onDismiss = { timePickerTarget = null },
            onConfirm = { picked ->
                when (activePicker) {
                    TimePickerTarget.AddRecurring -> {
                        times = (times + picked)
                            .distinct()
                            .sortedWith(compareBy<AutomationTimeOfDay> { it.hour }.thenBy { it.minute })
                    }

                    is TimePickerTarget.EditRecurring -> {
                        times = times
                            .mapIndexed { idx, existing -> if (idx == activePicker.index) picked else existing }
                            .distinct()
                            .sortedWith(compareBy<AutomationTimeOfDay> { it.hour }.thenBy { it.minute })
                    }

                    is TimePickerTarget.PickOneShot -> {
                        oneShotEpochMillis = nextEpochMillisForTime(picked, zoneId)
                    }
                }
                timePickerTarget = null
            },
        )
    }
}

@Composable
private fun AdvancedOptionsSection(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    scheduleType: AutomationScheduleType,
    randomOffsetMinutes: Int,
    onRandomOffsetMinutesChange: (Int) -> Unit,
    retryOnFailure: Boolean,
    onRetryOnFailureChange: (Boolean) -> Unit,
    guardWhenScreenActive: Boolean,
    onGuardWhenScreenActiveChange: (Boolean) -> Unit,
    selectedEnabledModel: Model?,
    isModelOverrideUnavailable: Boolean,
    assistantDefaultModelName: String?,
    onOpenModelPicker: () -> Unit,
    onClearModelOverride: () -> Unit,
    reasoningLevelOverride: ReasoningLevel?,
    assistantReasoningLevel: ReasoningLevel,
    onOpenReasoningPicker: () -> Unit,
    onClearReasoningOverride: () -> Unit,
    unlockBeforeRun: Boolean,
    onUnlockBeforeRunChange: (Boolean) -> Unit,
    relockAfterRun: Boolean,
    onRelockAfterRunChange: (Boolean) -> Unit,
    phoneUseMissing: Boolean,
    onEnablePhoneUse: () -> Unit,
    approvalMode: ToolApprovalMode,
    onApprovalModeChange: (ToolApprovalMode) -> Unit,
    conversationMode: AutomationConversationMode,
    onConversationModeChange: (AutomationConversationMode) -> Unit,
    timeoutSeconds: Int,
    onTimeoutSecondsChange: (Int) -> Unit,
) {
    val resources = LocalResources.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "AdvancedOptionsChevronRotation",
    )
    val timeoutLabel = if (timeoutSeconds % 60 == 0) {
        stringResource(R.string.ex_automation_minutes, timeoutSeconds / 60)
    } else {
        stringResource(R.string.ex_automation_seconds, timeoutSeconds)
    }
    val sessionLabel = when (conversationMode) {
        AutomationConversationMode.REUSE_CONVERSATION -> stringResource(R.string.ex_automation_reuse_conversation)
        AutomationConversationMode.NEW_CONVERSATION -> stringResource(R.string.ex_automation_new_conversation)
    }
    val modelSummary = when {
        selectedEnabledModel != null -> selectedEnabledModel.displayName
        isModelOverrideUnavailable -> stringResource(R.string.ex_automation_model_unavailable)
        else -> null
    }
    val reasoningLabel = reasoningLevelOverride?.let { it.label() }
    val approvalModeLabel = stringResource(
        when (approvalMode) {
            ToolApprovalMode.ASK -> R.string.ex_automation_approval_ask
            ToolApprovalMode.ACCEPT_EDITS -> R.string.ex_automation_approval_accept_edits
            ToolApprovalMode.AUTO -> R.string.reasoning_auto
            ToolApprovalMode.FULL -> R.string.ex_automation_approval_full
        }
    )
    val summaryText = remember(
        scheduleType,
        randomOffsetMinutes,
        retryOnFailure,
        guardWhenScreenActive,
        unlockBeforeRun,
        relockAfterRun,
        approvalMode,
        conversationMode,
        timeoutSeconds,
        modelSummary,
        reasoningLabel,
        resources.configuration.locales,
    ) {
        buildList {
            if (modelSummary != null) {
                add(modelSummary)
            }
            if (reasoningLabel != null) {
                add(resources.getString(R.string.ex_automation_reasoning_summary, reasoningLabel))
            }
            if (scheduleType != AutomationScheduleType.ONCE && randomOffsetMinutes > 0) {
                add(resources.getString(R.string.ex_automation_offset_range, randomOffsetMinutes))
            }
            if (retryOnFailure) {
                add(resources.getString(R.string.ex_automation_retry_on_failure_short))
            }
            if (PhoneUseManager.isSupported && unlockBeforeRun) {
                add(resources.getString(if (relockAfterRun) R.string.ex_automation_unlock_and_relock else R.string.ex_automation_auto_unlock))
            }
            if (PhoneUseManager.isSupported && guardWhenScreenActive) {
                add(resources.getString(R.string.ex_automation_screen_guard))
            }
            if (approvalMode != ToolApprovalMode.FULL) {
                add(approvalModeLabel)
            }
            if (conversationMode != AutomationConversationMode.REUSE_CONVERSATION) {
                add(sessionLabel)
            }
            if (timeoutSeconds != 180) {
                add(timeoutLabel)
            }
            if (!PhoneUseManager.isSupported || !unlockBeforeRun) {
                add(resources.getString(R.string.ex_automation_silent_background))
            }
            if (approvalMode == ToolApprovalMode.FULL) {
                add(approvalModeLabel)
            }
            if (conversationMode == AutomationConversationMode.REUSE_CONVERSATION) {
                add(sessionLabel)
            }
        }.joinToString(" · ")
    }

    val timeoutOptions = remember(timeoutSeconds) {
        if (timeoutSeconds in TIMEOUT_OPTIONS) TIMEOUT_OPTIONS else (TIMEOUT_OPTIONS + timeoutSeconds).sorted()
    }
    val randomOffsetOptions = remember(randomOffsetMinutes) {
        if (randomOffsetMinutes in RANDOM_OFFSET_OPTIONS) {
            RANDOM_OFFSET_OPTIONS
        } else {
            (RANDOM_OFFSET_OPTIONS + randomOffsetMinutes).sorted()
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.SlidersHorizontal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.ex_automation_advanced_options),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = stringResource(if (expanded) R.string.ex_card_collapse else R.string.ex_card_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AdvancedSubLabel(stringResource(R.string.ex_automation_task_model))
                            ModelField(
                                model = selectedEnabledModel,
                                onClick = onOpenModelPicker,
                                placeholder = if (isModelOverrideUnavailable) {
                                    stringResource(R.string.ex_automation_model_fallback)
                                } else {
                                    assistantDefaultModelName?.let { stringResource(R.string.ex_automation_use_assistant_value, it) }
                                        ?: stringResource(R.string.ex_automation_use_assistant_default)
                                },
                                onClear = onClearModelOverride,
                                showClear = selectedEnabledModel != null || isModelOverrideUnavailable,
                                isWarning = isModelOverrideUnavailable,
                            )
                            if (isModelOverrideUnavailable) {
                                Text(
                                    text = stringResource(R.string.ex_automation_model_fallback_description),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.semanticColors.warning.foreground,
                                )
                            }
                        }

                        ReasoningOverrideRow(
                            reasoningLevelOverride = reasoningLevelOverride,
                            assistantReasoningLevel = assistantReasoningLevel,
                            onOpenPicker = onOpenReasoningPicker,
                            onClear = onClearReasoningOverride,
                        )

                        if (PhoneUseManager.isSupported) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                AdvancedSubLabel(stringResource(R.string.ex_automation_lock_screen_control))
                                CompactSwitchRow(
                                    icon = HugeIcons.SquareUnlock02,
                                    label = stringResource(R.string.ex_automation_unlock_before_run),
                                    checked = unlockBeforeRun,
                                    onCheckedChange = onUnlockBeforeRunChange,
                                )
                                AnimatedVisibility(
                                    visible = phoneUseMissing,
                                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                                ) {
                                    val warning = MaterialTheme.semanticColors.warning
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp),
                                        color = warning.container,
                                        contentColor = warning.foreground,
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = HugeIcons.Alert02,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = stringResource(R.string.ex_automation_phone_tool_disabled),
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Button(
                                                onClick = onEnablePhoneUse,
                                                shapes = ButtonDefaults.shapes(),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.ex_agent_enable),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = unlockBeforeRun,
                                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        CompactSwitchRow(
                                            icon = HugeIcons.SquareLock02,
                                            label = stringResource(R.string.ex_automation_relock_after_run),
                                            checked = relockAfterRun,
                                            onCheckedChange = onRelockAfterRunChange,
                                        )
                                        AnimatedVisibility(
                                            visible = !relockAfterRun,
                                            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.ex_automation_relock_off_description),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp),
                                            )
                                        }
                                    }
                                }
                                CompactSwitchRow(
                                    icon = HugeIcons.Notification02,
                                    label = stringResource(R.string.ex_automation_screen_guard_switch),
                                    checked = guardWhenScreenActive,
                                    onCheckedChange = onGuardWhenScreenActiveChange,
                                )
                                AnimatedVisibility(
                                    visible = guardWhenScreenActive,
                                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                                ) {
                                    val canNotify = automationGuardNotificationDecision(LocalContext.current) == null
                                    Text(
                                        text = stringResource(
                                            if (canNotify) R.string.ex_automation_screen_guard_description
                                            else R.string.ex_automation_screen_guard_no_notifications
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (canNotify) MaterialTheme.colorScheme.onSurfaceVariant
                                        else MaterialTheme.semanticColors.warning.foreground,
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                    )
                                }
                            }
                        }

                        if (scheduleType != AutomationScheduleType.ONCE) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AdvancedSubLabel(stringResource(R.string.ex_automation_random_offset))
                                ConnectedChoiceButtons(
                                    options = randomOffsetOptions,
                                    selected = randomOffsetMinutes,
                                    onSelect = onRandomOffsetMinutesChange,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) { minutes, selected ->
                                    ConnectedChoiceLabel(
                                        text = if (minutes == 0) stringResource(R.string.ex_automation_no_offset)
                                        else stringResource(R.string.ex_automation_add_minutes, minutes),
                                        selected = selected,
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.ex_automation_random_offset_description),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToolApprovalModeField(
                                selectedMode = approvalMode,
                                onSelectMode = onApprovalModeChange,
                                title = stringResource(R.string.ex_automation_approval_mode),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                            Text(
                                text = stringResource(R.string.ex_automation_approval_mode_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (approvalMode == ToolApprovalMode.ASK) {
                                    MaterialTheme.semanticColors.warning.foreground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AdvancedSubLabel(stringResource(R.string.ex_automation_conversation_mode))
                            ConnectedChoiceButtons(
                                options = CONVERSATION_MODE_OPTIONS,
                                selected = conversationMode,
                                onSelect = onConversationModeChange,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) { option, selected ->
                                ConnectedChoiceLabel(
                                    text = when (option) {
                                        AutomationConversationMode.REUSE_CONVERSATION -> stringResource(R.string.ex_automation_reuse_conversation)
                                        AutomationConversationMode.NEW_CONVERSATION -> stringResource(R.string.ex_automation_new_conversation)
                                    },
                                    selected = selected,
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AdvancedSubLabel(stringResource(R.string.ex_automation_timeout_limit))
                            ConnectedChoiceButtons(
                                options = timeoutOptions,
                                selected = timeoutSeconds,
                                onSelect = onTimeoutSecondsChange,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) { seconds, selected ->
                                ConnectedChoiceLabel(
                                    text = if (seconds % 60 == 0) stringResource(R.string.ex_automation_minutes, seconds / 60)
                                    else stringResource(R.string.ex_automation_seconds, seconds),
                                    selected = selected,
                                )
                            }
                            CompactSwitchRow(
                                icon = HugeIcons.Refresh,
                                label = stringResource(R.string.ex_automation_retry_once),
                                supportingText = stringResource(R.string.ex_automation_retry_once_description),
                                checked = retryOnFailure,
                                onCheckedChange = onRetryOnFailureChange,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasoningOverrideRow(
    reasoningLevelOverride: ReasoningLevel?,
    assistantReasoningLevel: ReasoningLevel,
    onOpenPicker: () -> Unit,
    onClear: () -> Unit,
) {
    val effectiveLevel = reasoningLevelOverride ?: assistantReasoningLevel
    Surface(
        onClick = onOpenPicker,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_automation_reasoning_level),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = if (reasoningLevelOverride != null) {
                        stringResource(R.string.ex_automation_reasoning_override)
                    } else {
                        stringResource(R.string.ex_automation_assistant_reasoning, assistantReasoningLevel.label())
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                ToggleSurface(
                    checked = reasoningLevelOverride?.isEnabled == true,
                    onClick = onOpenPicker,
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = effectiveLevel.icon(),
                                contentDescription = null,
                            )
                        }
                        Text(
                            text = reasoningLevelOverride?.label() ?: stringResource(R.string.ex_automation_use_assistant_default),
                            maxLines = 1,
                        )
                    }
                }

                if (reasoningLevelOverride != null) {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Cancel01,
                            contentDescription = stringResource(R.string.clear),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun ReasoningLevel.automationShortLabel(): String = when (this) {
    ReasoningLevel.OFF -> "关闭"
    ReasoningLevel.AUTO -> "自动"
    ReasoningLevel.LOW -> "低"
    ReasoningLevel.MEDIUM -> "中"
    ReasoningLevel.HIGH -> "高"
    ReasoningLevel.XHIGH -> "超高"
    ReasoningLevel.MAX -> "最大"
}

@Composable
private fun AdvancedSubLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CompactSwitchRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    supportingText: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (supportingText != null) {
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun EditorSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun AssistantSelectorField(
    selectedAssistant: Assistant?,
    isMissingOriginalAssistant: Boolean,
    defaultAssistantName: String,
    showPhoneUseStatus: Boolean,
    onClick: () -> Unit,
) {
    val selectedName = when {
        selectedAssistant != null -> selectedAssistant.name.ifBlank { defaultAssistantName }
        isMissingOriginalAssistant -> stringResource(R.string.ex_automation_choose_replacement_assistant)
        else -> stringResource(R.string.ex_automation_choose_assistant)
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectedAssistant != null) {
                UIAvatar(
                    name = selectedName,
                    value = selectedAssistant.avatar,
                    onClick = onClick,
                    modifier = Modifier.size(28.dp),
                )
            } else if (isMissingOriginalAssistant) {
                Surface(
                    modifier = Modifier.size(28.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = HugeIcons.Alert02,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isMissingOriginalAssistant) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showPhoneUseStatus && selectedAssistant != null &&
                    LocalToolOption.PhoneUse in selectedAssistant.localTools
                ) {
                    Text(
                        text = stringResource(R.string.ex_automation_phone_tool_enabled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecurringTimesRow(
    times: List<AutomationTimeOfDay>,
    onEdit: (Int, AutomationTimeOfDay) -> Unit,
    onRemove: (Int) -> Unit,
    onAdd: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.ex_automation_trigger_time),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val chipHeight = ButtonDefaults.ExtraSmallContainerHeight
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            times.fastForEachIndexed { index, time ->
                Box(
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.height(chipHeight),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .height(chipHeight)
                                    .clickable(role = Role.Button) { onEdit(index, time) }
                                    .padding(
                                        start = 12.dp,
                                        end = if (times.size > 1) 4.dp else 12.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(
                                    ButtonDefaults.iconSpacingFor(chipHeight),
                                ),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Clock01,
                                    contentDescription = null,
                                    modifier = Modifier.size(ButtonDefaults.iconSizeFor(chipHeight)),
                                )
                                Text(
                                    text = time.toDisplayString(),
                                    style = ButtonDefaults.textStyleFor(chipHeight)
                                        .copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                )
                            }
                            if (times.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .size(chipHeight)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.ex_automation_remove_time)) {
                                            onRemove(index)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(
                                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.12f),
                                                shape = CircleShape,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = HugeIcons.Cancel01,
                                            contentDescription = stringResource(R.string.ex_automation_remove_time),
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            FilledTonalButton(
                onClick = onAdd,
                shapes = ButtonDefaults.shapesFor(chipHeight),
                modifier = Modifier.heightIn(min = chipHeight),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                contentPadding = ButtonDefaults.contentPaddingFor(chipHeight, hasStartIcon = true),
            ) {
                Icon(
                    imageVector = HugeIcons.Add01,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.iconSizeFor(chipHeight)),
                )
                Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(chipHeight)))
                Text(
                    text = stringResource(R.string.ex_automation_add_time),
                    style = ButtonDefaults.textStyleFor(chipHeight),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun OneShotScheduleSection(
    oneShotEpochMillis: Long?,
    zoneId: ZoneId,
    onUpdateEpochMillis: (Long) -> Unit,
    onPickExactTime: () -> Unit,
) {
    val nowMillis = System.currentTimeMillis()
    val isPast = oneShotEpochMillis != null && oneShotEpochMillis <= nowMillis

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            onClick = onPickExactTime,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (isPast) {
                MaterialTheme.semanticColors.error.container
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (isPast) {
                MaterialTheme.semanticColors.error.foreground
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Clock01,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = when {
                            oneShotEpochMillis == null -> stringResource(R.string.ex_automation_choose_run_time)
                            isPast -> stringResource(R.string.ex_automation_once_time_past)
                            else -> stringResource(
                                R.string.ex_automation_scheduled_at,
                                formatRelativeDateTime(oneShotEpochMillis, nowMillis, zoneId, LocalResources.current),
                            )
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.ex_automation_choose_time),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickPresetPill(stringResource(R.string.ex_automation_add_minutes, 5)) {
                onUpdateEpochMillis(System.currentTimeMillis() + 5 * 60_000L)
            }
            QuickPresetPill(stringResource(R.string.ex_automation_add_minutes, 30)) {
                onUpdateEpochMillis(System.currentTimeMillis() + 30 * 60_000L)
            }
            QuickPresetPill(stringResource(R.string.ex_automation_tomorrow_at, "18:05")) {
                val tomorrow = LocalDate.now(zoneId).plusDays(1)
                onUpdateEpochMillis(
                    ZonedDateTime.of(tomorrow, LocalTime.of(18, 5), zoneId).toInstant().toEpochMilli()
                )
            }
        }
    }
}

@Composable
private fun QuickPresetPill(
    label: String,
    onClick: () -> Unit,
) {
    val height = ButtonDefaults.ExtraSmallContainerHeight
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapesFor(height),
        modifier = Modifier.heightIn(min = height),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        Text(
            text = label,
            style = ButtonDefaults.textStyleFor(height).copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

@Composable
private fun AutomationTimePickerDialog(
    initialTime: AutomationTimeOfDay,
    onDismiss: () -> Unit,
    onConfirm: (AutomationTimeOfDay) -> Unit,
) {
    val pickerState = rememberTimePickerState(
        initialHour = initialTime.hour.coerceIn(0, 23),
        initialMinute = initialTime.minute.coerceIn(0, 59),
        is24Hour = true,
    )
    var useKeyboardInput by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.ex_automation_choose_trigger_time),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { useKeyboardInput = !useKeyboardInput }) {
                    Text(
                        text = stringResource(
                            if (useKeyboardInput) R.string.ex_automation_clock_input else R.string.ex_automation_keyboard_input
                        ),
                        maxLines = 1,
                    )
                }
            }
        },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                if (useKeyboardInput) {
                    TimeInput(state = pickerState)
                } else {
                    TimePicker(state = pickerState)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(AutomationTimeOfDay(pickerState.hour, pickerState.minute))
                },
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

private fun nextEpochMillisForTime(time: AutomationTimeOfDay, zoneId: ZoneId): Long {
    val now = System.currentTimeMillis()
    val today = Instant.ofEpochMilli(now).atZone(zoneId).toLocalDate()
    val localTime = LocalTime.of(time.hour.coerceIn(0, 23), time.minute.coerceIn(0, 59))
    val todayCandidate = ZonedDateTime.of(today, localTime, zoneId).toInstant().toEpochMilli()
    return if (todayCandidate > now) {
        todayCandidate
    } else {
        ZonedDateTime.of(today.plusDays(1), localTime, zoneId).toInstant().toEpochMilli()
    }
}
