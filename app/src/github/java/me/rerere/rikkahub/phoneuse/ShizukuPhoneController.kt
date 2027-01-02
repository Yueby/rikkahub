package me.rerere.rikkahub.phoneuse

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.graphics.scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_BLOCKED_APPS
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

private val nextPinRequestId = AtomicLong()

internal class ShizukuPhoneController(
    private val context: Context,
    private val service: IShizukuPhoneService,
) : PrivilegedPhoneController {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val unlockMutex = Mutex()
    private val textMutex = Mutex()

    @Volatile
    private var elements: List<PhoneElement> = emptyList()

    override fun visiblePackages(): Set<String> = visibleWindowPackages().filterTo(linkedSetOf()) {
        it !=
            context.packageName
    }

    private fun visibleWindowPackages(): Array<String> = checkNotNull(service.visibleWindowPackages) {
        "Could not identify visible windows."
    }

    override suspend fun captureScreen(): PhoneScreen = withContext(Dispatchers.IO) {
        check(isUnlocked()) { "The device is locked." }
        val bounds = displayBounds()
        val windowsBefore = visibleWindowPackages().toSet()
        val xml = service.dumpWindowHierarchyXml().readPayload(MAX_HIERARCHY_BYTES).decodeToString()
        val windowsAfter = visibleWindowPackages().toSet()
        check(isUnlocked()) { "The device is locked." }
        val screen = UiHierarchyXmlParser.parse(xml, context.packageName, bounds.width(), bounds.height())
        val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let(ComponentName::unflattenFromString)?.packageName
        elements = screen.elements
        screen.copy(
            appLabel = screen.packageName?.let(::appLabel),
            packages = (screen.packages + windowsBefore + windowsAfter) - context.packageName,
            keyboardVisible = ime != null && ime in windowsAfter,
        )
    }

    override suspend fun screenshot(maxSide: Int): ByteArray = withContext(Dispatchers.IO) {
        require(maxSide > 0)
        check(isUnlocked()) { "The device is locked." }
        val png = service.takeScreenshotPng().readPayload(MAX_SCREENSHOT_BYTES)
        check(isUnlocked()) { "The device is locked." }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size)) { "Could not decode screenshot." }
        try {
            val ratio = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
            val scaled = if (ratio < 1f) {
                bitmap.scale(
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1)
                )
            } else {
                bitmap
            }
            try {
                ByteArrayOutputStream().use { output ->
                    check(scaled.compress(Bitmap.CompressFormat.JPEG, 80, output)) { "Could not encode screenshot." }
                    output.toByteArray()
                }
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long): Boolean =
        withContext(Dispatchers.IO) { isUnlocked() && service.injectGesture(fromX, fromY, toX, toY, durationMs, -1) }

    override suspend fun pressKey(key: PhoneKey): Boolean = withContext(Dispatchers.IO) {
        if (!isUnlocked()) return@withContext false
        val code = when (key) {
            PhoneKey.BACK -> KeyEvent.KEYCODE_BACK
            PhoneKey.HOME -> KeyEvent.KEYCODE_HOME
            PhoneKey.RECENTS -> KeyEvent.KEYCODE_APP_SWITCH
            PhoneKey.NOTIFICATIONS -> KeyEvent.KEYCODE_NOTIFICATION
            PhoneKey.ENTER -> KeyEvent.KEYCODE_ENTER
        }
        service.injectKeyEvent(code, 0, -1)
    }

    override suspend fun setText(elementIndex: Int?, text: String): Boolean = textMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isUnlocked()) return@withContext false
            if (elementIndex != null) {
                val element = elements.getOrNull(elementIndex) ?: return@withContext false
                if (!element.editable) return@withContext false
                val x = (element.left + element.right) / 2f
                val y = (element.top + element.bottom) / 2f
                if (!service.injectGesture(x, y, x, y, 50L, -1)) return@withContext false
                delay(150)
            }
            val screen = try {
                captureScreen()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext false
            }
            if (screen.packages.any { it in PHONE_USE_BLOCKED_APPS } ||
                screen.elements.none { it.editable && it.focused }
            ) {
                return@withContext false
            }
            if (!clearFocusedText()) return@withContext false
            if (text.isEmpty()) return@withContext true
            if (text.length <= 256 && text.all { it in ' '..'~' && it != '\'' && it != '"' }) {
                if (!canType()) return@withContext false
                if (service.injectAsciiText(text)) return@withContext true
                if (!clearFocusedText()) return@withContext false
            }
            pasteText(text)
        }
    }

    private fun canType() = isUnlocked() && visiblePackages().none { it in PHONE_USE_BLOCKED_APPS }

    private fun clearFocusedText(): Boolean =
        canType() && service.injectKeyEvent(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON, -1) &&
            service.injectKeyEvent(KeyEvent.KEYCODE_DEL, 0, -1)

    private suspend fun pasteText(text: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val shellWrite = runCatching { service.setClipboardText(CLIP_LABEL, text) }.getOrDefault(false)
        try {
            if (!shellWrite) {
                withContext(Dispatchers.Main) {
                    clipboard.setPrimaryClip(sensitiveClip(CLIP_LABEL, text))
                }
            }
            delay(80)
            val pasted = canType() && service.injectKeyEvent(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON, -1)
            delay(80)
            return pasted
        } finally {
            val cleared = runCatching { service.clearClipboardIfLabelMatches(CLIP_LABEL) }.getOrDefault(false)
            if (!cleared) {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching {
                        if (clipboard.primaryClipDescription?.label?.toString() == CLIP_LABEL) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                clipboard.clearPrimaryClip()
                            } else {
                                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                            }
                        }
                    }
                }
            }
        }
    }

    override fun listApps(): List<PhoneApp> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val packages = context.packageManager
        return packages.queryIntentActivities(launcher, 0)
            .map { PhoneApp(it.activityInfo.packageName, it.loadLabel(packages).toString()) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    override fun openApp(packageName: String): Boolean {
        if (!isUnlocked()) return false
        val component = context.packageManager.getLaunchIntentForPackage(packageName)?.component ?: return false
        return service.launchComponent(component.flattenToShortString())
    }

    override fun isDeviceLocked(): Boolean = keyguard.isDeviceLocked

    override fun isScreenInteractive(): Boolean = power.isInteractive

    private fun isUnlocked() = !keyguard.isKeyguardLocked && !isDeviceLocked()

    override suspend fun wakeAndUnlock(pinBytes: ByteArray?): UnlockResult {
        var wokeByUs = false
        try {
            return unlockMutex.withLock {
                withContext(Dispatchers.IO) { unlock(pinBytes) { wokeByUs = true } }
            }
        } catch (e: CancellationException) {
            if (wokeByUs) throw WakeCancelledException(e)
            throw e
        } catch (_: Exception) {
            return UnlockResult(false, wokeByUs, "无法完成解锁，请检查 Shizuku 连接和锁屏 PIN 设置")
        } finally {
            pinBytes?.fill(0)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun unlock(pinBytes: ByteArray?, onIntervention: () -> Unit): UnlockResult {
        val wasInteractive = isScreenInteractive()
        if (wasInteractive && isUnlocked()) return UnlockResult(true, false)

        var intervened = !wasInteractive
        fun markWoken() {
            intervened = true
            onIntervention()
        }

        fun failure(message: String) = UnlockResult(false, intervened, message)

        val wakeLock = power.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "RikkaHub:PhoneUse"
        )
        try {
            if (!wasInteractive) {
                markWoken()
                runCatching { wakeLock.acquire(10_000L) }
                service.injectKeyEvent(KeyEvent.KEYCODE_WAKEUP, 0, -1)
                if (!waitFor(1_500L, ::isScreenInteractive)) return failure("无法唤醒屏幕")
                // ColorOS 等系统从 DOZING 切到 LOCKSCREEN 往往耗时 ~600ms，立即上滑会被吞掉
                delay(750L)
            }
            if (isUnlocked()) return UnlockResult(true, intervened)

            if (!service.isSimChallengeAbsent()) return failure("无法排除 SIM 卡锁定")
            val systemUiUid = service.getPackageUid(SYSTEM_UI)
            if (systemUiUid <= 0) return failure("无法识别系统锁屏界面")
            val bounds = displayBounds()
            val centerX = bounds.width() * 0.5f
            currentCoroutineContext().ensureActive()
            markWoken()
            val revealed = service.injectGesture(
                centerX,
                bounds.height() * 0.78f,
                centerX,
                bounds.height() * 0.22f,
                300L,
                systemUiUid
            )
            if (!revealed) return failure("无法显示系统锁屏界面")
            delay(550L)
            if (!isUnlocked() && runCatching { service.isBouncerExplicitlyHidden() }.getOrDefault(false)) {
                currentCoroutineContext().ensureActive()
                service.injectGesture(
                    centerX,
                    bounds.height() * 0.75f,
                    centerX,
                    bounds.height() * 0.20f,
                    320L,
                    systemUiUid
                )
                delay(600L)
            }
            if (isUnlocked()) return UnlockResult(true, intervened)
            if (pinBytes == null || pinBytes.size !in 4..16) {
                return failure("设备已设密码锁，但未配置锁屏数字 PIN")
            }
            if (!keyguard.isKeyguardLocked || !isDeviceLocked() || !isScreenInteractive() ||
                !service.isSimChallengeAbsent()
            ) {
                return failure("无法确认系统锁屏 PIN 界面，请关闭软键盘和通知回复后重试")
            }
            markWoken()
            if (!sendPin(pinBytes, systemUiUid)) return failure("无法确认系统锁屏 PIN 界面，请关闭软键盘和通知回复后重试")
            if (waitFor(1_500L, ::isUnlocked)) return UnlockResult(true, intervened)
            return failure("锁屏解锁失败，请检查数字 PIN 是否正确")
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    // Already on Dispatchers.IO. The entire 4–16 byte payload fits in an empty pipe before the Binder call.
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun sendPin(pinBytes: ByteArray, systemUiUid: Int): Boolean {
        val requestId = nextPinRequestId.incrementAndGet()
        val (read, write) = ParcelFileDescriptor.createPipe()
        return read.use {
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
                try {
                    output.write(pinBytes)
                } finally {
                    pinBytes.fill(0)
                }
            }
            // Completion alone would wait for the blocking Binder transaction to return.
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(
                onCancelling = true,
                invokeImmediately = true,
            ) { cause ->
                if (cause != null) runCatching { service.cancelPinInjection(requestId) }.getOrNull()
            }
            try {
                coroutineContext.ensureActive()
                service.injectPinFromPipe(requestId, read, pinBytes.size, systemUiUid)
            } finally {
                cancelHandle?.dispose()
            }
        }
    }

    override suspend fun sleepScreen(): Boolean = sleepAndVerifyLocked().screenOff

    override suspend fun sleepAndVerifyLocked(): RelockResult = unlockMutex.withLock {
        withContext(Dispatchers.IO) {
            if (isScreenInteractive()) service.injectKeyEvent(KeyEvent.KEYCODE_SLEEP, 0, -1)
            fun locked() = if (keyguard.isDeviceSecure) isDeviceLocked() else keyguard.isKeyguardLocked
            val deadline = SystemClock.uptimeMillis() + 2_000L
            if (waitFor(2_000L) { !isScreenInteractive() }) {
                waitFor(minOf(800L, deadline - SystemClock.uptimeMillis())) { locked() || isScreenInteractive() }
            }
            RelockResult(screenOff = !isScreenInteractive(), locked = locked())
        }
    }

    private suspend fun waitFor(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!predicate()) {
            if (SystemClock.uptimeMillis() >= deadline) return false
            delay(50L)
        }
        return true
    }

    private fun displayBounds(): Rect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    } else {
        context.resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) }
    }

    private fun appLabel(packageName: String): String? = runCatching {
        val packages = context.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    private fun ParcelFileDescriptor?.readPayload(maxBytes: Int): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(checkNotNull(this) { "Could not read Phone Use output." })
            .use { it.readBounded(maxBytes) }
}
