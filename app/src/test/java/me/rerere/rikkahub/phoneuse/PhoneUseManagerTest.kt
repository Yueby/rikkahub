package me.rerere.rikkahub.phoneuse

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneUseManagerTest {
    @Test
    fun `Shizuku has priority and disconnecting falls back to accessibility`() {
        val manager = PhoneUseManager()
        val accessibility = StubController()
        val shizuku = StubPrivilegedController()
        val replacement = StubPrivilegedController()
        manager.attach(accessibility)
        assertSame(accessibility, manager.controller.value)
        assertEquals(PhoneUseBackend.ACCESSIBILITY, manager.backend.value)

        manager.attachShizuku(shizuku)
        manager.attach(accessibility)
        assertSame(shizuku, manager.controller.value)
        assertSame(shizuku, manager.privilegedController.value)
        assertEquals(PhoneUseBackend.SHIZUKU, manager.backend.value)

        manager.attachShizuku(replacement)
        manager.detachShizuku(shizuku)
        assertSame(replacement, manager.controller.value)

        manager.detachShizuku(replacement)
        assertSame(accessibility, manager.controller.value)
        assertNull(manager.privilegedController.value)
        assertEquals(PhoneUseBackend.ACCESSIBILITY, manager.backend.value)

        manager.detach(accessibility)
        assertNull(manager.controller.value)
        assertEquals(PhoneUseBackend.NONE, manager.backend.value)
    }

    @Test
    fun `nested runs remain active and exception cleanup balances the count`() = runTest {
        val manager = PhoneUseManager()
        assertFalse(manager.isAutomationRunActive.value)
        val error = runCatching {
            manager.withAutomationRun {
                assertTrue(manager.isCurrentAutomationRun())
                manager.withAutomationRun { assertTrue(manager.isAutomationRunActive.value) }
                assertTrue(manager.isAutomationRunActive.value)
                error("test")
            }
        }.exceptionOrNull()
        assertEquals("test", error?.message)
        assertFalse(manager.isAutomationRunActive.value)
        assertFalse(manager.isCurrentAutomationRun())
    }

    private open class StubController : PhoneController {
        override fun visiblePackages() = emptySet<String>()
        override suspend fun captureScreen(): PhoneScreen = error("Unused")
        override suspend fun screenshot(maxSide: Int) = byteArrayOf()
        override suspend fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long) = false
        override suspend fun setText(elementIndex: Int?, text: String) = false
        override suspend fun pressKey(key: PhoneKey) = false
        override fun listApps() = emptyList<PhoneApp>()
        override fun openApp(packageName: String) = false
    }

    private class StubPrivilegedController : StubController(), PrivilegedPhoneController {
        override fun isDeviceLocked() = false
        override fun isScreenInteractive() = true
        override suspend fun wakeAndUnlock(pinBytes: ByteArray?) = UnlockResult(true, false)
        override suspend fun sleepScreen() = true
    }
}
