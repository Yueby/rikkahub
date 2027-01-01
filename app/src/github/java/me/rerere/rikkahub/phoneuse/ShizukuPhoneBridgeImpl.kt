package me.rerere.rikkahub.phoneuse

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.BuildConfig
import rikka.shizuku.Shizuku

internal class ShizukuPhoneBridgeImpl(private val context: Context) : ShizukuPhoneBridge {
    private val handler = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow(ShizukuStatus.UNSUPPORTED)
    override val status = _status.asStateFlow()

    @Volatile
    private var manager: PhoneUseManager? = null
    private var connection: Connection? = null
    private var attachedController: ShizukuPhoneController? = null
    private val permissionCallbacks = mutableListOf<(Boolean) -> Unit>()
    private val args = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShizukuPhoneUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shizuku_phone")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE.toInt())

    private val received = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val dead = Shizuku.OnBinderDeadListener {
        clearConnection()
        refreshStatus()
        completePermissionRequests(false)
    }
    private val permission = Shizuku.OnRequestPermissionResultListener { requestCode, result ->
        if (requestCode == PERMISSION_REQUEST_CODE) {
            refreshStatus()
            completePermissionRequests(
                result == PackageManager.PERMISSION_GRANTED &&
                    status.value in setOf(ShizukuStatus.CONNECTING, ShizukuStatus.READY)
            )
        }
    }

    override fun startObserving(manager: PhoneUseManager) = onMain {
        if (this.manager === manager) return@onMain
        stopObserving()
        this.manager = manager
        if (PhoneUseManager.isSupported) {
            Shizuku.addBinderDeadListener(dead)
            Shizuku.addRequestPermissionResultListener(permission)
            Shizuku.addBinderReceivedListenerSticky(received)
        }
        refreshStatus()
    }

    override fun stopObserving() = onMain {
        if (manager == null) return@onMain
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(dead)
        Shizuku.removeRequestPermissionResultListener(permission)
        clearConnection(removeService = true)
        publish(ShizukuStatus.UNSUPPORTED)
        manager = null
        completePermissionRequests(false)
    }

    override fun refreshStatus() = onMain {
        if (manager == null) return@onMain
        val newStatus = currentStatus()
        if (newStatus == ShizukuStatus.CONNECTING) {
            if (attachedController != null) {
                if (connection?.binder?.pingBinder() == true) return@onMain
                clearConnection()
            }
            bindIfNeeded()
        } else {
            clearConnection(removeService = true)
            publish(newStatus)
        }
    }

    private fun publish(status: ShizukuStatus) {
        _status.value = status
        manager?.updateShizukuStatus(status)
    }

    private fun currentStatus(): ShizukuStatus {
        if (!PhoneUseManager.isSupported) return ShizukuStatus.UNSUPPORTED
        if (!Shizuku.pingBinder()) {
            val installed = runCatching {
                context.packageManager.getPackageInfo(
                    "moe.shizuku.privileged.api",
                    0
                )
            }.isSuccess
            return if (installed) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        }
        return try {
            when {
                Shizuku.isPreV11() || Shizuku.getVersion() < 13 || Shizuku.getUid() != 2000 -> ShizukuStatus.UNSUPPORTED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.UNAUTHORIZED
                else -> ShizukuStatus.CONNECTING
            }
        } catch (_: SecurityException) {
            ShizukuStatus.UNAUTHORIZED
        } catch (_: RuntimeException) {
            ShizukuStatus.NOT_RUNNING
        }
    }

    private fun bindIfNeeded() {
        if (connection != null) return
        val pending = Connection()
        connection = pending
        publish(ShizukuStatus.CONNECTING)
        try {
            handler.postDelayed(pending.timeout, BIND_TIMEOUT_MS)
            Shizuku.bindUserService(args, pending)
        } catch (_: RuntimeException) {
            clearConnection(removeService = true)
            publish(ShizukuStatus.DISCONNECTED)
        }
    }

    private fun clearConnection(removeService: Boolean = false) {
        attachedController?.let { manager?.detachShizuku(it) }
        attachedController = null
        val old = connection ?: return
        connection = null
        handler.removeCallbacks(old.timeout)
        if (Shizuku.pingBinder() && removeService) runCatching { Shizuku.unbindUserService(args, old, true) }
        runCatching { Shizuku.unbindUserService(args, old, false) }
    }

    override fun requestPermission(onResult: (Boolean) -> Unit) = onMain {
        refreshStatus()
        when (status.value) {
            ShizukuStatus.CONNECTING, ShizukuStatus.READY -> onResult(true)
            ShizukuStatus.UNAUTHORIZED -> {
                permissionCallbacks += onResult
                if (permissionCallbacks.size == 1) {
                    runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }
                        .onFailure { completePermissionRequests(false) }
                }
            }
            else -> onResult(false)
        }
    }

    private fun completePermissionRequests(granted: Boolean) {
        val callbacks = permissionCallbacks.toList()
        permissionCallbacks.clear()
        callbacks.forEach { it(granted) }
    }

    override suspend fun testUnlock(pinStore: DevicePinStore): UnlockResult {
        val controller = manager?.privilegedController?.value
            ?: return UnlockResult(false, false, "Shizuku 服务未连接")
        return try {
            pinStore.usePinBytes(controller::wakeAndUnlock)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            UnlockResult(false, false, "无法完成解锁测试，请检查 Shizuku 连接和锁屏 PIN 设置")
        }
    }

    override suspend fun sleepAndVerifyLocked(): RelockResult =
        manager?.privilegedController?.value?.sleepAndVerifyLocked() ?: RelockResult(false, false)

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) block() else handler.post(block)
    }

    private inner class Connection : ServiceConnection {
        var binder: IBinder? = null
        val timeout = Runnable {
            if (connection === this) {
                clearConnection(removeService = true)
                publish(ShizukuStatus.DISCONNECTED)
            }
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) = onMain {
            if (connection !== this) return@onMain
            if (!binder.pingBinder() || currentStatus() != ShizukuStatus.CONNECTING) {
                onServiceDisconnected(name)
                return@onMain
            }
            handler.removeCallbacks(timeout)
            this.binder = binder
            val controller = ShizukuPhoneController(context, IShizukuPhoneService.Stub.asInterface(binder))
            attachedController = controller
            manager?.attachShizuku(controller)
            publish(ShizukuStatus.READY)
        }

        override fun onServiceDisconnected(name: ComponentName) = onMain {
            if (connection !== this) return@onMain
            clearConnection()
            publish(ShizukuStatus.DISCONNECTED)
        }
    }

    private companion object {
        const val PERMISSION_REQUEST_CODE = 3274
        const val BIND_TIMEOUT_MS = 10_000L
    }
}
