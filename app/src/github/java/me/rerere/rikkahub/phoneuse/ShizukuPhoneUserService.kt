package me.rerere.rikkahub.phoneuse

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import me.rerere.rikkahub.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private const val SHELL_UID = 2000
private const val COMMAND_TIMEOUT_SECONDS = 6L
private const val MAX_COMMAND_OUTPUT = 512 * 1024
internal const val MAX_HIERARCHY_BYTES = 4 * 1024 * 1024
internal const val MAX_SCREENSHOT_BYTES = 24 * 1024 * 1024
private val PACKAGE_NAME = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")
private val COMPONENT_NAME = Regex("""[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+""")
private val WINDOW_OWNER = Regex("""\bmOwnerUid=\d+\b.*?\bpackage=([A-Za-z0-9_.]+)""")

@Keep
class ShizukuPhoneUserService : IShizukuPhoneService.Stub {
    private val appContext: Context?

    constructor() : super() {
        appContext = null
    }

    constructor(context: Context) : super() {
        appContext = context
    }

    private val appUid by lazy {
        appContext?.applicationInfo?.uid
            ?: resolvePackageUid(BuildConfig.APPLICATION_ID, "current")
    }
    private val systemUiUid by lazy { resolvePackageUid(SYSTEM_UI, userForUid(appUid)) }
    private val input by lazy { ShellInput.create() }
    private val clipboard by lazy { ShellClipboard() }
    private val pinCancellation = PinCancellationTracker()
    private val windowManager by lazy {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "window")
        Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }

    private fun checkCaller() {
        if (Process.myUid() != SHELL_UID || appUid <= 0 || Binder.getCallingUid() != appUid) {
            throw SecurityException("Unauthorized Phone Use caller.")
        }
    }

    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) checkCaller()
        exitProcess(0)
    }

    override fun ping(): Int {
        checkCaller()
        return Process.myUid()
    }

    override fun dumpWindowHierarchyXml(): ParcelFileDescriptor? {
        checkCaller()
        val file = java.nio.file.Files.createTempFile(
            File("/data/local/tmp").toPath(),
            "rikkahub_ui_",
            ".xml",
        ).toFile()
        try {
            runCommand("uiautomator", "dump", "--compressed", file.absolutePath, timeoutSeconds = 12L) ?: return null
            val xml = file.inputStream().use { it.readBounded(MAX_HIERARCHY_BYTES) }
            return xml.takeIf { it.isNotEmpty() }?.toPipe()
        } finally {
            file.delete()
        }
    }

    override fun takeScreenshotPng(): ParcelFileDescriptor? {
        checkCaller()
        return runCommand("screencap", "-p", maxBytes = MAX_SCREENSHOT_BYTES)?.toPipe()
    }

    override fun getVisibleWindowPackages(): Array<String> {
        checkCaller()
        val dump = runCommand("dumpsys", "window", "visible")?.decodeToString()
            ?: error("Could not read visible windows.")
        val packages = WINDOW_OWNER.findAll(dump).map { it.groupValues[1] }.distinct().toList()
        check(packages.isNotEmpty()) { "Could not identify visible windows." }
        return packages.toTypedArray()
    }

    override fun injectGesture(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long,
        targetUid: Int,
    ): Boolean {
        checkCaller()
        if (!listOf(fromX, fromY, toX, toY).all { it.isFinite() && it >= 0f } || durationMs !in 1..5000) return false
        val result = input?.gesture(fromX, fromY, toX, toY, durationMs, targetUid)
        if (result != null) return result
        if (targetUid > 0) return false
        return runCommand("input", "swipe", "$fromX", "$fromY", "$toX", "$toY", "$durationMs") != null
    }

    override fun injectKeyEvent(keyCode: Int, metaState: Int, targetUid: Int): Boolean {
        checkCaller()
        // Targeted confirmation belongs to the cancellable PIN request only.
        if (targetUid > 0 && keyCode == KeyEvent.KEYCODE_ENTER) return false
        if (keyCode == KeyEvent.KEYCODE_NOTIFICATION && targetUid <= 0) {
            return runCommand("cmd", "statusbar", "expand-notifications") != null
        }
        return input?.key(keyCode, metaState, targetUid) == true
    }

    override fun cancelPinInjection(requestId: Long) {
        checkCaller()
        pinCancellation.cancel(requestId)
    }

    override fun isSimChallengeAbsent(): Boolean {
        checkCaller()
        val state = runCommand("getprop", "gsm.sim.state", timeoutSeconds = 2L)?.decodeToString() ?: return false
        return state.isNotBlank() && !isSimLockedState(state)
    }

    override fun isBouncerExplicitlyHidden(): Boolean {
        checkCaller()
        val dump = runCommand(
            "dumpsys",
            "activity",
            "service",
            SYSTEM_UI,
            maxBytes = MAX_HIERARCHY_BYTES,
            timeoutSeconds = 2L
        )?.decodeToString() ?: return false
        return isSystemUiBouncerExplicitlyHidden(dump)
    }

    private fun isKeyguardLocked(): Boolean =
        Class.forName("android.view.IWindowManager").getMethod("isKeyguardLocked").invoke(windowManager) == true

    private fun verifyDevicePinChallengeToken(): String? {
        if (!isSimChallengeAbsent()) return null
        val ime = runCommand("dumpsys", "input_method", mergeErrors = true, timeoutSeconds = 2L)
            ?.decodeToString() ?: return null
        if (!isImeDumpCleanAndClosed(ime)) return null
        val displays = runCommand("dumpsys", "window", "displays", timeoutSeconds = 2L)
            ?.decodeToString() ?: return null
        val windows = runCommand("dumpsys", "window", "windows", maxBytes = MAX_HIERARCHY_BYTES, timeoutSeconds = 2L)
            ?.decodeToString() ?: return null
        return systemUiPinWindowToken(displays, windows)
    }

    private fun isSamePinWindowFocused(verifiedToken: String): Boolean {
        val displays = runCommand("dumpsys", "window", "displays", timeoutSeconds = 2L)
            ?.decodeToString() ?: return false
        return isSameSystemUiPinWindowFocused(displays, verifiedToken)
    }

    override fun injectPinFromPipe(
        requestId: Long,
        pinReadFd: ParcelFileDescriptor?,
        length: Int,
        systemUiUid: Int,
    ): Boolean {
        if (pinReadFd == null) return false
        var registered = false
        val digits = ByteArray(if (length in 4..16) length else 0)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pinReadFd).use { stream ->
                checkCaller()
                if (digits.isEmpty() || !pinCancellation.begin(requestId)) return false
                registered = true
                DataInputStream(stream).readFully(digits)
            }
            if (digits.any { it.toInt() !in '0'.code..'9'.code }) return false
            val injector = input ?: return false
            // A rejected targeted key must never be retried against whichever app then has focus.
            if (systemUiUid <= 0 || systemUiUid != this.systemUiUid || !injector.supportsTargeting) return false
            if (pinCancellation.isRequestCancelled(requestId) || !isKeyguardLocked()) return false
            val verifiedToken = verifyDevicePinChallengeToken() ?: return false
            fun mayContinue() = !pinCancellation.isRequestCancelled(requestId) &&
                isKeyguardLocked() && isSamePinWindowFocused(verifiedToken) &&
                !pinCancellation.isRequestCancelled(requestId)
            for (index in digits.indices) {
                if (index == 0) {
                    if (pinCancellation.isRequestCancelled(requestId) || !isKeyguardLocked()) return false
                } else if (!mayContinue()) {
                    return false
                }
                if (!injector.key(KeyEvent.KEYCODE_0 + digits[index] - '0'.code, 0, systemUiUid)) return false
                if (index < digits.lastIndex) Thread.sleep(25)
            }
            // Some devices auto-confirm the last digit. Never send Enter to the newly unlocked screen.
            Thread.sleep(180)
            if (pinCancellation.isRequestCancelled(requestId)) return false
            if (!isKeyguardLocked()) return true
            return mayContinue() && injector.key(KeyEvent.KEYCODE_ENTER, 0, systemUiUid)
        } catch (_: InterruptedException) {
            return false
        } catch (_: java.io.IOException) {
            return false
        } catch (_: ReflectiveOperationException) {
            return false
        } finally {
            digits.fill(0)
            if (registered) pinCancellation.finish(requestId)
        }
    }

    override fun setClipboardText(label: String, text: String): Boolean {
        checkCaller()
        return label == CLIP_LABEL && runCatching { clipboard.setText(label, text) }.getOrDefault(false)
    }

    override fun clearClipboardIfLabelMatches(label: String): Boolean {
        checkCaller()
        return label == CLIP_LABEL && runCatching { clipboard.clearIfMatches(label) }.getOrDefault(false)
    }

    override fun injectAsciiText(text: String): Boolean {
        checkCaller()
        if (text.length > 256 || text.any { it !in ' '..'~' }) return false
        if (text.isEmpty()) return true
        val injector = input ?: return false
        val events =
            KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return false
        return events.all { injector.inject(KeyEvent.changeTimeRepeat(it, SystemClock.uptimeMillis(), 0), -1) == true }
    }

    override fun launchComponent(componentName: String): Boolean {
        checkCaller()
        if (!COMPONENT_NAME.matches(componentName)) return false
        val output =
            runCommand("am", "start", "-W", "--user", userForUid(appUid), "-n", componentName, mergeErrors = true)
                ?.decodeToString() ?: return false
        return output.lineSequence().none {
            it.contains(
                "Error:"
            ) || it.startsWith("Error") || it.contains("Exception:")
        }
    }

    override fun getPackageUid(packageName: String): Int {
        checkCaller()
        return if (packageName == SYSTEM_UI) systemUiUid else resolvePackageUid(packageName, userForUid(appUid))
    }

    private fun resolvePackageUid(packageName: String, user: String): Int {
        if (!PACKAGE_NAME.matches(packageName)) return -1
        val result = runCommand("pm", "list", "packages", "-U", "--user", user, packageName)?.decodeToString()
        val prefix = "package:$packageName uid:"
        return result?.lineSequence()?.firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.trim()?.toIntOrNull() ?: -1
    }

    private fun userForUid(uid: Int) = (uid / 100_000).toString()
}

private class ShellInput private constructor(private val injectors: List<Injector>) {
    private data class Injector(
        val receiver: Any,
        val regular: java.lang.reflect.Method,
        val targeted: java.lang.reflect.Method?
    )

    val supportsTargeting: Boolean get() = injectors.any { it.targeted != null }

    fun inject(event: InputEvent, targetUid: Int): Boolean? {
        for ((receiver, regular, targeted) in injectors) {
            val method = if (targetUid > 0) targeted ?: continue else regular
            val result = runCatching {
                if (method ==
                    targeted) {
                    method.invoke(receiver, event, 2, targetUid)
                } else {
                    method.invoke(receiver, event, 2)
                }
            }.getOrNull() as? Boolean
            if (result != null) return result
        }
        return null
    }

    fun key(code: Int, metaState: Int, targetUid: Int): Boolean {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int) = inject(
            KeyEvent(downTime, SystemClock.uptimeMillis(), action, code, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD),
            targetUid,
        )
        return send(KeyEvent.ACTION_DOWN) == true && send(KeyEvent.ACTION_UP) == true
    }

    fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long, targetUid: Int): Boolean? {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float): Boolean? {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                return inject(event, targetUid)
            } finally {
                event.recycle()
            }
        }

        val started = send(MotionEvent.ACTION_DOWN, fromX, fromY) ?: return null
        if (!started) return false
        if (fromX != toX || fromY != toY) {
            while (SystemClock.uptimeMillis() - start < durationMs) {
                SystemClock.sleep(16)
                val progress = ((SystemClock.uptimeMillis() - start).toFloat() / durationMs).coerceAtMost(1f)
                if (send(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * progress, fromY + (toY - fromY) * progress) !=
                    true) {
                    send(MotionEvent.ACTION_CANCEL, fromX, fromY)
                    return false
                }
            }
        } else {
            SystemClock.sleep(durationMs)
        }
        return send(MotionEvent.ACTION_UP, toX, toY) == true
    }

    companion object {
        fun create(): ShellInput? {
            val injectors = buildList {
                for (name in listOf(
                    "android.hardware.input.InputManagerGlobal",
                    "android.hardware.input.InputManager"
                )) {
                    runCatching {
                        val type = Class.forName(name)
                        add(resolve(type, type.getMethod("getInstance").invoke(null) ?: return@runCatching))
                    }
                }
                runCatching {
                    val binder = Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String::class.java).invoke(null, "input") ?: return@runCatching
                    val receiver = Class.forName("android.hardware.input.IInputManager\$Stub")
                        .getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return@runCatching
                    add(resolve(Class.forName("android.hardware.input.IInputManager"), receiver))
                }
            }
            return injectors.takeIf { it.isNotEmpty() }?.let(::ShellInput)
        }

        private fun resolve(type: Class<*>, receiver: Any): Injector {
            val targeted = sequenceOf("injectInputEventToTarget", "injectInputEvent").firstNotNullOfOrNull { name ->
                runCatching {
                    type.getMethod(
                        name,
                        InputEvent::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    )
                }
                    .getOrNull()
            }
            val regular = type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            return Injector(receiver, regular, targeted)
        }
    }
}

private fun runCommand(
    vararg args: String,
    maxBytes: Int = MAX_COMMAND_OUTPUT,
    mergeErrors: Boolean = false,
    timeoutSeconds: Long = COMMAND_TIMEOUT_SECONDS,
): ByteArray? = runCatching {
    val process = ProcessBuilder(*args)
        .redirectErrorStream(mergeErrors)
        .redirectError(File("/dev/null"))
        .start()
    val output = FutureTask { process.inputStream.use { it.readBounded(maxBytes) } }
    try {
        process.outputStream.close()
        thread(isDaemon = true) { output.run() }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS) || process.exitValue() != 0) return null
        output.get(1, TimeUnit.SECONDS)
    } finally {
        process.destroyForcibly()
        output.cancel(true)
    }
}.getOrNull()

internal fun InputStream.readBounded(maxBytes: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) break
        check(bytes.size() + count <= maxBytes) { "Phone Use output exceeds its size limit." }
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray()
}

private fun ByteArray.toPipe(): ParcelFileDescriptor {
    val (read, write) = ParcelFileDescriptor.createReliablePipe()
    thread(isDaemon = true) {
        ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
            try {
                output.write(this)
            } catch (_: java.io.IOException) {
                runCatching { write.closeWithError("Phone Use output was interrupted.") }
            }
        }
    }
    return read
}
