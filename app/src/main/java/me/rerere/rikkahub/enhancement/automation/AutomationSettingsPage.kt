package me.rerere.rikkahub.enhancement.automation

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlarmClockCheck
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.BatteryEcoCharging
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Eraser01
import me.rerere.hugeicons.stroke.Notification02
import me.rerere.hugeicons.stroke.PictureInPictureOn
import me.rerere.hugeicons.stroke.ShieldKey
import me.rerere.hugeicons.stroke.SquareLockPassword
import me.rerere.hugeicons.stroke.SquareUnlock02
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.phoneuse.DevicePinStore
import me.rerere.rikkahub.phoneuse.PhoneUseBackend
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.ShizukuPhoneBridge
import me.rerere.rikkahub.phoneuse.ShizukuStatus
import me.rerere.rikkahub.phoneuse.isFloatingChatWindowOn
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.theme.semanticColors
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

private const val SHIZUKU_PACKAGE_NAME = "moe.shizuku.privileged.api"
internal const val DELAYED_TEST_SECONDS = 5

@Composable
fun AutomationSettingsPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val settingsStore: SettingsStore = koinInject()
    val automationScheduler: AutomationScheduler = koinInject()
    val phoneUseManager: PhoneUseManager = koinInject()
    val shizukuPhoneBridge: ShizukuPhoneBridge = koinInject()
    val devicePinStore: DevicePinStore = koinInject()

    val phoneUseBackend by phoneUseManager.backend.collectAsStateWithLifecycle()
    val shizukuStatus by phoneUseManager.shizukuStatus.collectAsStateWithLifecycle()
    val hasPin by devicePinStore.hasPinFlow.collectAsStateWithLifecycle()
    var hardwareBacked by remember { mutableStateOf(false) }
    LaunchedEffect(hasPin) {
        hardwareBacked = hasPin && withContext(Dispatchers.IO) { devicePinStore.isHardwareBacked() }
    }
    val encryption = if (hardwareBacked) "本机硬件密钥库 AES-GCM 加密" else "本机 Android 密钥库 AES-GCM 加密"

    var canScheduleExactAlarms by remember { mutableStateOf(automationScheduler.canScheduleExactAlarms()) }
    var ignoringBatteryOptimizations by remember { mutableStateOf(automationScheduler.isIgnoringBatteryOptimizations()) }
    var notificationsEnabled by remember { mutableStateOf(areAppNotificationsEnabled(context)) }
    var canDrawOverlays by remember {
        mutableStateOf(PhoneUseManager.isSupported && Settings.canDrawOverlays(context))
    }
    var pendingAutoEnableFloating by remember { mutableStateOf(false) }
    var showPinDialog by remember { mutableStateOf(false) }

    val floatingWindowOn = PhoneUseManager.isSupported &&
        canDrawOverlays &&
        isFloatingChatWindowOn(context, settings)

    LifecycleResumeEffect(Unit) {
        if (PhoneUseManager.isSupported) {
            shizukuPhoneBridge.refreshStatus()
        }
        canScheduleExactAlarms = automationScheduler.canScheduleExactAlarms()
        ignoringBatteryOptimizations = automationScheduler.isIgnoringBatteryOptimizations()
        notificationsEnabled = areAppNotificationsEnabled(context)
        if (PhoneUseManager.isSupported) {
            val overlayGranted = Settings.canDrawOverlays(context)
            canDrawOverlays = overlayGranted
            if (pendingAutoEnableFloating) {
                pendingAutoEnableFloating = false
                if (overlayGranted) {
                    scope.launch {
                        var newlyEnabled = false
                        settingsStore.update { current ->
                            if (current.displaySetting.enableFloatingChatWindow) {
                                current
                            } else {
                                newlyEnabled = true
                                current.copy(
                                    displaySetting = current.displaySetting.copy(
                                        enableFloatingChatWindow = true,
                                    )
                                )
                            }
                        }
                        if (newlyEnabled) {
                            toaster.show(context.getString(R.string.ex_automation_overlay_enabled), type = ToastType.Success)
                        }
                    }
                }
            }
        }
        onPauseOrDispose {}
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val semantic = MaterialTheme.semanticColors
    val neutralBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val neutralFg = MaterialTheme.colorScheme.onSurfaceVariant

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (PhoneUseManager.isSupported) R.string.ex_automation_device_settings
                            else R.string.ex_automation_environment
                        )
                    )
                },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (PhoneUseManager.isSupported) {
                item(key = "device_control_section") {
                    val shizukuReady = shizukuStatus == ShizukuStatus.READY
                    val (shizukuIconBg, shizukuIconFg) = when (shizukuStatus) {
                        ShizukuStatus.READY -> semantic.success.container to semantic.success.foreground
                        ShizukuStatus.CONNECTING, ShizukuStatus.DISCONNECTED, ShizukuStatus.UNAUTHORIZED ->
                            semantic.warning.container to semantic.warning.foreground
                        ShizukuStatus.NOT_RUNNING -> semantic.error.container to semantic.error.foreground
                        ShizukuStatus.NOT_INSTALLED, ShizukuStatus.UNSUPPORTED -> neutralBg to neutralFg
                    }
                    val (shizukuStatusText, shizukuStatusType) = when (shizukuStatus) {
                        ShizukuStatus.READY -> stringResource(R.string.ex_automation_shizuku_ready) to TagType.SUCCESS
                        ShizukuStatus.CONNECTING -> stringResource(R.string.ex_automation_shizuku_connecting) to TagType.WARNING
                        ShizukuStatus.DISCONNECTED -> stringResource(R.string.ex_core_retry) to TagType.WARNING
                        ShizukuStatus.UNAUTHORIZED -> stringResource(R.string.ex_automation_grant_permission) to TagType.WARNING
                        ShizukuStatus.NOT_RUNNING -> stringResource(R.string.ex_automation_shizuku_not_running) to TagType.ERROR
                        ShizukuStatus.NOT_INSTALLED -> stringResource(R.string.ex_automation_shizuku_not_installed) to TagType.NEUTRAL
                        ShizukuStatus.UNSUPPORTED -> stringResource(R.string.ex_automation_shizuku_unsupported) to TagType.NEUTRAL
                    }
                    val shizukuSubtitle = when (shizukuStatus) {
                        ShizukuStatus.READY -> stringResource(R.string.ex_automation_shizuku_ready_description)
                        ShizukuStatus.CONNECTING -> stringResource(R.string.ex_automation_shizuku_connecting_description)
                        ShizukuStatus.DISCONNECTED -> stringResource(R.string.ex_automation_shizuku_disconnected_description)
                        ShizukuStatus.UNAUTHORIZED -> stringResource(R.string.ex_automation_shizuku_unauthorized_description)
                        ShizukuStatus.NOT_RUNNING -> if (phoneUseBackend == PhoneUseBackend.ACCESSIBILITY) {
                            stringResource(R.string.ex_automation_shizuku_stopped_accessibility)
                        } else {
                            stringResource(R.string.ex_automation_shizuku_start)
                        }
                        ShizukuStatus.NOT_INSTALLED -> if (phoneUseBackend == PhoneUseBackend.ACCESSIBILITY) {
                            stringResource(R.string.ex_automation_shizuku_missing_accessibility)
                        } else {
                            stringResource(R.string.ex_automation_shizuku_missing)
                        }
                        ShizukuStatus.UNSUPPORTED -> stringResource(R.string.ex_automation_shizuku_requirements)
                    }

                    CardGroup(title = { Text(stringResource(R.string.ex_automation_device_and_lock_screen)) }) {
                        item(
                            onClick = {
                                when (shizukuStatus) {
                                    ShizukuStatus.CONNECTING, ShizukuStatus.DISCONNECTED -> shizukuPhoneBridge.refreshStatus()
                                    ShizukuStatus.UNAUTHORIZED -> {
                                        shizukuPhoneBridge.requestPermission { granted ->
                                            toaster.show(
                                                message = if (granted) {
                                                    context.getString(R.string.ex_automation_shizuku_authorized)
                                                } else {
                                                    context.getString(R.string.ex_automation_shizuku_not_authorized)
                                                },
                                                type = if (granted) ToastType.Success else ToastType.Warning,
                                            )
                                        }
                                    }

                                    ShizukuStatus.NOT_RUNNING -> {
                                        val launched = launchShizukuApp(context)
                                        shizukuPhoneBridge.refreshStatus()
                                        if (!launched) {
                                            toaster.show(
                                                message = context.getString(R.string.ex_automation_shizuku_start_and_return),
                                                type = ToastType.Warning,
                                            )
                                        }
                                    }

                                    ShizukuStatus.READY -> {
                                        shizukuPhoneBridge.refreshStatus()
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_shizuku_connected),
                                            type = ToastType.Info,
                                        )
                                    }

                                    ShizukuStatus.NOT_INSTALLED -> {
                                        shizukuPhoneBridge.refreshStatus()
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_shizuku_install),
                                            type = ToastType.Warning,
                                        )
                                    }

                                    ShizukuStatus.UNSUPPORTED -> {
                                        shizukuPhoneBridge.refreshStatus()
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_shizuku_unsupported_environment),
                                            type = ToastType.Warning,
                                        )
                                    }
                                }
                            },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.ShieldKey,
                                    containerColor = shizukuIconBg,
                                    contentColor = shizukuIconFg,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ex_automation_shizuku_engine)) },
                            supportingContent = { Text(shizukuSubtitle) },
                            trailingContent = {
                                EnvironmentTrailing(
                                    statusText = shizukuStatusText,
                                    statusType = shizukuStatusType,
                                    showChevron = !shizukuReady,
                                )
                            },
                        )

                        if (shizukuStatus == ShizukuStatus.UNAUTHORIZED) {
                            item(
                                onClick = {
                                    val launched = launchShizukuApp(context)
                                    shizukuPhoneBridge.refreshStatus()
                                    if (!launched) {
                                        toaster.show(
                                            message = context.getString(R.string.ex_automation_shizuku_install),
                                            type = ToastType.Warning,
                                        )
                                    }
                                },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.ShieldKey,
                                        containerColor = neutralBg,
                                        contentColor = neutralFg,
                                    )
                                },
                                headlineContent = {
                                    Text(stringResource(R.string.ex_automation_shizuku_manual_authorize))
                                },
                                supportingContent = {
                                    Text(stringResource(R.string.ex_automation_shizuku_manual_authorize_description))
                                },
                                trailingContent = {
                                    EnvironmentTrailing(
                                        statusText = null,
                                        showChevron = true,
                                    )
                                },
                            )
                        }

                        item(
                            onClick = { showPinDialog = true },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.SquareLockPassword,
                                    containerColor = if (hasPin) semantic.success.container else neutralBg,
                                    contentColor = if (hasPin) semantic.success.foreground else neutralFg,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ex_automation_lock_screen_pin)) },
                            supportingContent = {
                                Text(
                                    when {
                                        hasPin && hardwareBacked -> stringResource(R.string.ex_automation_pin_hardware_backed)
                                        hasPin -> stringResource(R.string.ex_automation_pin_encrypted)
                                        else -> stringResource(R.string.ex_automation_pin_description)
                                    }
                                )
                            },
                            trailingContent = {
                                EnvironmentTrailing(
                                    statusText = stringResource(
                                        if (hasPin) R.string.ex_automation_configured else R.string.ex_automation_not_configured
                                    ),
                                    statusType = if (hasPin) TagType.SUCCESS else TagType.NEUTRAL,
                                    showChevron = true,
                                )
                            },
                        )

                        if (shizukuReady) {
                            item(
                                onClick = {
                                    automationScheduler.scheduleDelayedUnlockTest(DELAYED_TEST_SECONDS)
                                    toaster.show(
                                        message = context.getString(R.string.ex_automation_unlock_test_scheduled),
                                        type = ToastType.Info,
                                    )
                                },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.SquareUnlock02,
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                },
                                headlineContent = { Text(stringResource(R.string.ex_automation_delayed_unlock_test)) },
                                supportingContent = { Text(stringResource(R.string.ex_automation_unlock_test_description)) },
                                trailingContent = {
                                    EnvironmentTrailing(
                                        statusText = null,
                                        showChevron = true,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            item(key = "runtime_permissions_section") {
                CardGroup(title = { Text(stringResource(R.string.ex_automation_requirements)) }) {
                    item(
                        onClick = { openExactAlarmSettings(context) },
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.AlarmClockCheck,
                                containerColor = if (canScheduleExactAlarms) semantic.success.container else semantic.warning.container,
                                contentColor = if (canScheduleExactAlarms) semantic.success.foreground else semantic.warning.foreground,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_automation_exact_alarm)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (canScheduleExactAlarms) R.string.ex_automation_exact_alarm_enabled
                                    else R.string.ex_automation_exact_alarm_required
                                )
                            )
                        },
                        trailingContent = {
                            EnvironmentTrailing(
                                statusText = stringResource(
                                    if (canScheduleExactAlarms) R.string.ex_automation_granted else R.string.ex_agent_enable
                                ),
                                statusType = if (canScheduleExactAlarms) TagType.SUCCESS else TagType.WARNING,
                                showChevron = !canScheduleExactAlarms,
                            )
                        },
                    )

                    item(
                        onClick = { openBatteryOptimizationSettings(context, ignoringBatteryOptimizations) },
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.BatteryEcoCharging,
                                containerColor = if (ignoringBatteryOptimizations) semantic.success.container else semantic.warning.container,
                                contentColor = if (ignoringBatteryOptimizations) semantic.success.foreground else semantic.warning.foreground,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_notification_battery_optimization)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (ignoringBatteryOptimizations) R.string.ex_automation_battery_exempt_description
                                    else R.string.ex_automation_battery_required_description
                                )
                            )
                        },
                        trailingContent = {
                            EnvironmentTrailing(
                                statusText = stringResource(
                                    if (ignoringBatteryOptimizations) R.string.ex_automation_battery_exempt else R.string.ex_agent_enable
                                ),
                                statusType = if (ignoringBatteryOptimizations) TagType.SUCCESS else TagType.WARNING,
                                showChevron = !ignoringBatteryOptimizations,
                            )
                        },
                    )

                    item(
                        onClick = { openAppNotificationSettings(context) },
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Notification02,
                                containerColor = if (notificationsEnabled) semantic.success.container else semantic.warning.container,
                                contentColor = if (notificationsEnabled) semantic.success.foreground else semantic.warning.foreground,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_automation_notification_permission)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (notificationsEnabled) R.string.ex_automation_notifications_enabled
                                    else R.string.ex_automation_notifications_disabled
                                )
                            )
                        },
                        trailingContent = {
                            EnvironmentTrailing(
                                statusText = stringResource(
                                    if (notificationsEnabled) R.string.ex_automation_enabled else R.string.ex_agent_enable
                                ),
                                statusType = if (notificationsEnabled) TagType.SUCCESS else TagType.WARNING,
                                showChevron = !notificationsEnabled,
                            )
                        },
                    )

                    if (PhoneUseManager.isSupported) {
                        val floatingStatus = when {
                            floatingWindowOn -> R.string.ex_automation_enabled
                            canDrawOverlays -> R.string.ex_agent_enable
                            else -> R.string.ex_automation_enable_optional
                        }
                        val floatingStatusType = if (floatingWindowOn) TagType.SUCCESS else TagType.NEUTRAL
                        val floatingStatusBg = if (floatingWindowOn) semantic.success.container else neutralBg
                        val floatingStatusFg = if (floatingWindowOn) semantic.success.foreground else neutralFg
                        item(
                            onClick = {
                                when {
                                    !canDrawOverlays -> {
                                        pendingAutoEnableFloating = true
                                        openOverlayPermissionSettings(context)
                                    }

                                    !floatingWindowOn -> {
                                        scope.launch {
                                            settingsStore.update { current ->
                                                current.copy(
                                                    displaySetting = current.displaySetting.copy(
                                                        enableFloatingChatWindow = true,
                                                    )
                                                )
                                            }
                                            toaster.show(context.getString(R.string.ex_automation_overlay_enabled), type = ToastType.Success)
                                        }
                                    }

                                    else -> openOverlayPermissionSettings(context)
                                }
                            },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = HugeIcons.PictureInPictureOn,
                                    containerColor = floatingStatusBg,
                                    contentColor = floatingStatusFg,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.setting_page_preferences_notification_floating_window)) },
                            supportingContent = {
                                Text(
                                    when {
                                        floatingWindowOn -> stringResource(R.string.ex_automation_overlay_description)
                                        canDrawOverlays -> stringResource(R.string.ex_automation_overlay_granted)
                                        else -> stringResource(R.string.ex_automation_overlay_optional)
                                    }
                                )
                            },
                            trailingContent = {
                                EnvironmentTrailing(
                                    statusText = stringResource(floatingStatus),
                                    statusType = floatingStatusType,
                                    showChevron = !canDrawOverlays,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    if (PhoneUseManager.isSupported && showPinDialog) {
        DevicePinDialog(
            hasPin = hasPin,
            encryption = encryption,
            onDismiss = { showPinDialog = false },
            onSave = { pinChars ->
                showPinDialog = false
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                devicePinStore.savePin(pinChars)
                                devicePinStore.isHardwareBacked()
                            }
                        }
                        result.onSuccess {
                            hardwareBacked = it
                            toaster.show(context.getString(R.string.ex_automation_pin_saved), type = ToastType.Success)
                        }.onFailure { toaster.show(context.getString(R.string.ex_automation_pin_save_failed), type = ToastType.Error) }
                    } finally {
                        pinChars.fill('\u0000')
                    }
                }
            },
            onClear = {
                showPinDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { devicePinStore.clearPin() } }
                        .onSuccess { toaster.show(context.getString(R.string.ex_automation_pin_cleared), type = ToastType.Info) }
                        .onFailure { toaster.show(context.getString(R.string.ex_automation_pin_clear_failed), type = ToastType.Error) }
                }
            },
        )
    }
}

@Composable
private fun EnvironmentTrailing(
    statusText: String?,
    statusType: TagType = TagType.NEUTRAL,
    showChevron: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (statusText != null) {
            Tag(type = statusType) {
                Text(
                    text = statusText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showChevron) {
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun DevicePinDialog(
    hasPin: Boolean,
    encryption: String,
    onDismiss: () -> Unit,
    onSave: (CharArray) -> Unit,
    onClear: () -> Unit,
) {
    val buffer = remember { CharArray(16) }
    var pinLength by remember { mutableIntStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }
    fun wipe() {
        buffer.fill('\u0000')
        pinLength = 0
    }

    DisposableEffect(buffer) { onDispose { wipe() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { wipe() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { wipe() }

    fun dismiss() {
        wipe()
        onDismiss()
    }

    val helperText = when (pinLength) {
        0 -> "请输入 4–16 位数字"
        in 1..3 -> "已输入 $pinLength 位，至少需要 4 位"
        else -> "已输入 $pinLength 位"
    }

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = ::dismiss,
        title = {
            Text(
                text = if (hasPin) "更新锁屏数字 PIN" else "设置锁屏数字 PIN",
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "PIN 使用$encryption，仅供本机解锁，不上传、不备份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (pinLength == 0) "" else "●".repeat(pinLength),
                            style = MaterialTheme.typography.titleMediumEmphasized.copy(
                                letterSpacing = if (pinLength > 10) 1.sp else 2.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                Text(
                    text = helperText,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (pinLength in 1..3) {
                        MaterialTheme.semanticColors.warning.foreground
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in listOf("123", "456", "789", "C0⌫")) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (key in row) {
                                FilledTonalButton(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(0.dp),
                                    enabled = if (key.isDigit()) pinLength < buffer.size else pinLength > 0,
                                    onClick = {
                                        when {
                                            key == 'C' -> wipe()
                                            key == '⌫' -> if (pinLength > 0) buffer[--pinLength] = '\u0000'
                                            pinLength < buffer.size -> buffer[pinLength++] = key
                                        }
                                    },
                                ) {
                                    when (key) {
                                        'C' -> Text(
                                            text = "清空",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                        )

                                        '⌫' -> Icon(
                                            imageVector = HugeIcons.Eraser01,
                                            contentDescription = "删除一位",
                                            modifier = Modifier
                                                .size(20.dp)
                                                .graphicsLayer { scaleX = -1f },
                                        )

                                        else -> Text(
                                            text = key.toString(),
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontFeatureSettings = "tnum",
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (hasPin) {
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    TextButton(
                        onClick = { showClearConfirm = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Delete02,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "删除已保存的 PIN",
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (pinLength in 4..16) {
                        val pin = buffer.copyOf(pinLength)
                        wipe()
                        onSave(pin)
                    }
                },
                enabled = pinLength in 4..16,
                shapes = ButtonDefaults.shapes(),
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = ::dismiss, shapes = ButtonDefaults.shapes()) { Text("取消") }
        },
    )

    RikkaConfirmDialog(
        show = showClearConfirm,
        title = "删除已保存的锁屏 PIN？",
        confirmText = "删除",
        dismissText = "取消",
        destructive = true,
        onConfirm = {
            showClearConfirm = false
            wipe()
            onClear()
        },
        onDismiss = { showClearConfirm = false },
        text = {
            Text(
                text = "删除后，开启「执行前亮屏解锁」的定时任务将无法在锁屏状态下自动输入 PIN 解锁。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
    )
}

internal fun areAppNotificationsEnabled(context: Context): Boolean {
    val managerEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    val runtimeGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    return managerEnabled && runtimeGranted
}

private fun launchShizukuApp(context: Context): Boolean {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE_NAME) ?: return false
    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        context.startActivity(launchIntent)
        true
    }.getOrDefault(false)
}

private fun openExactAlarmSettings(context: Context) {
    val intents = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()))
        }
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    startFirstAvailableActivity(context, intents)
}

@SuppressLint("BatteryLife")
private fun openBatteryOptimizationSettings(context: Context, ignoring: Boolean) {
    val intents = buildList {
        if (!ignoring && !BuildConfig.IS_PLAY_STORE) {
            add(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "package:${context.packageName}".toUri(),
                )
            )
        }
        add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    startFirstAvailableActivity(context, intents)
}

private fun openAppNotificationSettings(context: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        },
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
    )
    startFirstAvailableActivity(context, intents)
}

private fun openOverlayPermissionSettings(context: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
    )
    startFirstAvailableActivity(context, intents)
}

private fun startFirstAvailableActivity(context: Context, intents: List<Intent>) {
    for (intent in intents) {
        try {
            context.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // 尝试下一个兜底页面
        } catch (_: SecurityException) {
            // 部分系统限制第三方应用打开特定设置页面。
        }
    }
}
