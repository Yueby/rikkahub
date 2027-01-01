package me.rerere.rikkahub.phoneuse

import android.content.ComponentName
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.datastore.Settings
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** 屏幕上一个可以操作或带文字的元素，[index] 在下一次 [PhoneController.captureScreen] 之前有效，坐标是屏幕像素 */
data class PhoneElement(
    val index: Int,
    val className: String,
    val label: String,
    /** 布局里的资源 ID 名（如 btn_send），应用没有设置或被系统隐藏时为空 */
    val resourceId: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
)

data class PhoneScreen(
    val packageName: String?,
    val appLabel: String?,
    /** 这份元素来自哪些应用的窗口，[packageName] 只是最上层的那个 */
    val packages: Set<String>,
    val width: Int,
    val height: Int,
    val keyboardVisible: Boolean,
    val elements: List<PhoneElement>,
    /** 元素太多时只保留前面的一部分 */
    val truncated: Boolean,
)

data class PhoneApp(val packageName: String, val label: String)

enum class PhoneKey { BACK, HOME, RECENTS, NOTIFICATIONS, ENTER }

enum class PhoneUseBackend { NONE, ACCESSIBILITY, SHIZUKU }

enum class ShizukuStatus { UNSUPPORTED, NOT_INSTALLED, NOT_RUNNING, UNAUTHORIZED, CONNECTING, DISCONNECTED, READY }

internal class WakeCancelledException(cause: CancellationException) : CancellationException(
    "Unlock cancelled after wake"
) {
    init {
        initCause(cause)
    }
}

data class UnlockResult(val unlocked: Boolean, val wokeOrUnlockedByUs: Boolean, val error: String? = null)

data class RelockResult(val screenOff: Boolean, val locked: Boolean)

/**
 * 操作手机的底层能力，坐标都是屏幕像素。
 * github 渠道通过 Shizuku 或无障碍服务提供实现。
 */
interface PhoneController {
    /**
     * 屏幕上所有可见窗口所属的应用，和 [captureScreen] 读取的窗口范围一致，不算本应用自己的悬浮窗。
     * 分屏或下拉通知栏时不止一个；只用来判断屏幕上有谁，不影响元素编号
     */
    fun visiblePackages(): Set<String>

    /** 读取当前屏幕上的元素，不包含本应用自己的悬浮窗 */
    suspend fun captureScreen(): PhoneScreen

    /** JPEG 截图，长边不超过 [maxSide] */
    suspend fun screenshot(maxSide: Int): ByteArray

    /** 起点和终点相同时是点击，[durationMs] 决定是轻点还是长按 */
    suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean

    /** 把文字填进 [elementIndex] 指向的输入框；为空时填进当前有输入焦点的输入框 */
    suspend fun setText(elementIndex: Int?, text: String): Boolean

    suspend fun pressKey(key: PhoneKey): Boolean

    fun listApps(): List<PhoneApp>

    fun openApp(packageName: String): Boolean
}

interface PrivilegedPhoneController : PhoneController {
    fun isDeviceLocked(): Boolean
    fun isScreenInteractive(): Boolean
    suspend fun wakeAndUnlock(pinBytes: ByteArray?): UnlockResult
    suspend fun sleepScreen(): Boolean
    suspend fun sleepAndVerifyLocked(): RelockResult = RelockResult(sleepScreen(), isDeviceLocked())
}

interface ShizukuPhoneBridge {
    val status: StateFlow<ShizukuStatus>
    fun startObserving(manager: PhoneUseManager)
    fun stopObserving()
    fun refreshStatus()
    fun requestPermission(onResult: (Boolean) -> Unit = {})
    suspend fun testUnlock(pinStore: DevicePinStore): UnlockResult
    suspend fun sleepScreen(): Boolean = sleepAndVerifyLocked().screenOff
    suspend fun sleepAndVerifyLocked(): RelockResult
}

/**
 * 后台悬浮窗是否真的能显示：开关打开并且有悬浮窗权限。
 * Phone Use 要求它开着，用户才看得到 AI 在做什么、随时能停。
 */
fun isFloatingChatWindowOn(context: Context, settings: Settings): Boolean =
    settings.displaySetting.enableFloatingChatWindow && android.provider.Settings.canDrawOverlays(context)

// 服务类只在 github 渠道里，这里按名字找
private const val PHONE_USE_SERVICE_CLASS = "me.rerere.rikkahub.phoneuse.PhoneUseAccessibilityService"

/**
 * 系统无障碍设置里是否勾选了 Phone Use。勾选了不代表服务在运行：
 * ColorOS 等系统在最近任务里划掉应用后会停掉服务，设置里却仍显示开启，也不会再自动绑定，只能让用户关掉重开。
 */
fun isPhoneUseCheckedInSystem(context: Context): Boolean {
    val enabled = android.provider.Settings.Secure.getString(
        context.contentResolver,
        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val target = ComponentName(context.packageName, PHONE_USE_SERVICE_CLASS)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == target }
}

sealed interface PhoneOverlayYield {
    data object None : PhoneOverlayYield
    data object FullScreen : PhoneOverlayYield
    data object CollapsePanelOnly : PhoneOverlayYield
    data class TouchSegment(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float) : PhoneOverlayYield
}

/** 连接后端登记在这里，工具和设置页读取当前首选后端。 */
class PhoneUseManager {
    companion object {
        /** Play 版没有无障碍服务；截图和回车键是 Android 11 才有的接口，更低的版本不提供 */
        val isSupported: Boolean
            get() = !BuildConfig.IS_PLAY_STORE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }

    private val _controller = MutableStateFlow<PhoneController?>(null)
    val deviceMutex = Mutex()
    internal var screenRevision = 0L // Only accessed while deviceMutex is held.
    val controller: StateFlow<PhoneController?> = _controller.asStateFlow()

    private var accessibilityController: PhoneController? = null
    private val _privilegedController = MutableStateFlow<PrivilegedPhoneController?>(null)
    val privilegedController: StateFlow<PrivilegedPhoneController?> = _privilegedController.asStateFlow()
    private val _backend = MutableStateFlow(PhoneUseBackend.NONE)
    val backend: StateFlow<PhoneUseBackend> = _backend.asStateFlow()
    private val _shizukuStatus = MutableStateFlow(ShizukuStatus.UNSUPPORTED)
    val shizukuStatus: StateFlow<ShizukuStatus> = _shizukuStatus.asStateFlow()

    private var automationRunCount = 0
    private val _isAutomationRunActive = MutableStateFlow(false)
    val isAutomationRunActive: StateFlow<Boolean> = _isAutomationRunActive.asStateFlow()

    private val _overlayYield = MutableStateFlow<PhoneOverlayYield>(PhoneOverlayYield.None)
    val overlayYield: StateFlow<PhoneOverlayYield> = _overlayYield.asStateFlow()

    private val _acting = MutableStateFlow(false)
    val acting: StateFlow<Boolean> = _acting.asStateFlow()

    @Synchronized
    fun attach(controller: PhoneController) {
        accessibilityController = controller
        updateController()
    }

    @Synchronized
    fun detach(controller: PhoneController) {
        if (accessibilityController !== controller) return
        accessibilityController = null
        updateController()
    }

    @Synchronized
    fun attachShizuku(controller: PrivilegedPhoneController) {
        _privilegedController.value = controller
        updateController()
    }

    @Synchronized
    fun detachShizuku(controller: PrivilegedPhoneController) {
        if (_privilegedController.value !== controller) return
        _privilegedController.value = null
        updateController()
    }

    fun updateShizukuStatus(status: ShizukuStatus) {
        _shizukuStatus.value = status
    }

    private fun updateController() {
        val privileged = _privilegedController.value
        _controller.value = privileged ?: accessibilityController
        _backend.value = when {
            privileged != null -> PhoneUseBackend.SHIZUKU
            accessibilityController != null -> PhoneUseBackend.ACCESSIBILITY
            else -> PhoneUseBackend.NONE
        }
    }

    suspend fun <T> withAutomationRun(block: suspend () -> T): T {
        updateAutomationRunCount(1)
        try {
            return withContext(AutomationRun(this)) { block() }
        } finally {
            updateAutomationRunCount(-1)
        }
    }

    internal suspend fun isCurrentAutomationRun(): Boolean =
        isAutomationRunActive.value && coroutineContext[AutomationRun]?.manager === this

    @Synchronized
    private fun updateAutomationRunCount(delta: Int) {
        automationRunCount += delta
        _isAutomationRunActive.value = automationRunCount > 0
    }

    private class AutomationRun(val manager: PhoneUseManager) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<AutomationRun>
    }

    fun setActing(acting: Boolean) {
        setOverlayYield(if (acting) PhoneOverlayYield.FullScreen else PhoneOverlayYield.None)
    }

    fun setOverlayYield(yield: PhoneOverlayYield) {
        _overlayYield.value = yield
        _acting.value = yield != PhoneOverlayYield.None
    }
}
