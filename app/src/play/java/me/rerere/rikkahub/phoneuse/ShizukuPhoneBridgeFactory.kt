package me.rerere.rikkahub.phoneuse

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Suppress("UNUSED_PARAMETER")
fun createShizukuPhoneBridge(context: Context): ShizukuPhoneBridge = UnsupportedShizukuPhoneBridge

private object UnsupportedShizukuPhoneBridge : ShizukuPhoneBridge {
    override val status = MutableStateFlow(ShizukuStatus.UNSUPPORTED).asStateFlow()

    override fun startObserving(manager: PhoneUseManager) = manager.updateShizukuStatus(status.value)
    override fun stopObserving() = Unit
    override fun refreshStatus() = Unit
    override fun requestPermission(onResult: (Boolean) -> Unit) = onResult(false)
    override suspend fun testUnlock(pinStore: DevicePinStore) = UnlockResult(false, false, "当前版本不支持 Shizuku")
    override suspend fun sleepAndVerifyLocked() = RelockResult(false, false)
}
