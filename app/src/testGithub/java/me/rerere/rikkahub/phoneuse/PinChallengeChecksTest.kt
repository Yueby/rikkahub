package me.rerere.rikkahub.phoneuse

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinChallengeChecksTest {
    @Test
    fun anyLockedSimSlotBlocksInjection() {
        assertFalse(isSimLockedState("READY,ABSENT\n"))
        assertFalse(isSimLockedState("ABSENT"))
        assertTrue(isSimLockedState("PIN_REQUIRED"))
        assertTrue(isSimLockedState("READY, puk_required "))
        assertTrue(isSimLockedState("network_LOCKED,READY"))
    }

    @Test
    fun bouncerExplicitlyHiddenOnlyWhenAllPresentSignalsAreFalse() {
        assertTrue(
            isSystemUiBouncerExplicitlyHidden(
                "mBouncerVisible=false\n  bouncerShowing: false\n  isPrimaryBouncerShowingOrWillBeShowing=false"
            )
        )
        assertFalse(
            isSystemUiBouncerExplicitlyHidden(
                "mBouncerVisible=false\n  bouncerShowing: true"
            )
        )
        assertFalse(isSystemUiBouncerExplicitlyHidden("unrelated systemui dump"))
        assertFalse(isSystemUiBouncerExplicitlyHidden(""))
    }

    @Test
    fun imeMustBeExplicitlyClosedWithoutPartialOrFailedDumps() {
        val closed = """
            fallbackInputConnection=com.android.internal.inputmethod.IRemoteInputConnection${'$'}Stub${'$'}Proxy@a2ae95c
            mShowRequested=false mInputShown=false
        """.trimIndent() + "\n"
        assertTrue(isImeDumpCleanAndClosed(closed))
        assertFalse(isImeDumpCleanAndClosed(""))
        assertFalse(isImeDumpCleanAndClosed("mShowRequested=false"))
        assertFalse(isImeDumpCleanAndClosed("mInputShown=true"))
        for (error in listOf(
            "mInputShown=true", "Failed to dump client", "Timed out", "DUMP TIMEOUT",
            "Unable to dump", "RemoteInputView", "RemoteException", "mInputShown=unknown", "mInputShown=",
            "Permission Denial", "Error: missing client"
        )) {
            assertFalse(error, isImeDumpCleanAndClosed(closed + error))
        }
    }

    @Test
    fun unqualifiedShadeRequiresOwnerOfTheSameWindow() {
        val focus = "  mCurrentFocus=Window{a123 u0 NotificationShade}"
        val windows = """
            Window #0 Window{b234 u0 Keyguard}:
              mOwnerUid=1000 package=com.android.systemui appop=NONE
            Window #1 Window{a123 u0 NotificationShade}:
              mOwnerUid=1000 package=com.android.systemui appop=NONE
        """.trimIndent()
        assertTrue(isSystemUiPinWindowFocus(focus, windows))
        assertFalse(isSystemUiPinWindowFocus(focus))
        assertFalse(isSystemUiPinWindowFocus(focus, windows.replace("a123", "c234")))
        assertFalse(isSystemUiPinWindowFocus(focus, windows.replace("package=com.android.systemui", "package=other")))
        assertFalse(isSystemUiPinWindowFocus(focus, windows.substringBefore("Window #1")))
        assertTrue(isSameSystemUiPinWindowFocused(focus, "a123"))
        assertFalse(isSameSystemUiPinWindowFocused(focus, "b234"))
        assertFalse(isSameSystemUiPinWindowFocused("  mCurrentFocus=Window{a123 u0 KeyguardSimPin}", "a123"))
    }

    @Test
    fun focusMustBeKnownSystemUiChallengeWithoutSimOrReply() {
        fun focus(title: String) = """
            mCurrentFocus=Window{42 u0 com.android.systemui/.$title}
            Window #2 Window{42 u0 com.android.systemui/.$title}:
              mOwnerUid=1000 showForAllUsers=true package=com.android.systemui appop=NONE
        """.trimIndent()
        for (title in listOf("Keyguard", "OplusKeyguardBouncer", "StatusBar", "NotificationShade")) {
            assertTrue(title, isSystemUiPinWindowFocus(focus(title)))
        }
        for (title in listOf(
            "KeyguardSimPin",
            "SimPukBouncer",
            "StatusBarRemoteInput",
            "Keyguard EXITING",
            "Unknown"
        )) {
            assertFalse(title, isSystemUiPinWindowFocus(focus(title)))
        }
        assertFalse(isSystemUiPinWindowFocus("mCurrentFocus=null"))
        assertFalse(isSystemUiPinWindowFocus("mFocusedApp=com.android.systemui/.Keyguard"))
        assertFalse(isSystemUiPinWindowFocus(focus("Keyguard").replace("systemui", "systemui.fake")))
        assertFalse(
            isSystemUiPinWindowFocus(focus("Keyguard").replace("package=com.android.systemui", "package=other"))
        )
        assertFalse(isSystemUiPinWindowFocus(focus("Keyguard") + "\nmCurrentFocus=null"))
    }

    @Test
    fun cancellationBeforeRegistrationAndDuringInjectionIsBoundToRequest() {
        val tracker = PinCancellationTracker()
        tracker.cancel(1)
        assertFalse(tracker.begin(1))
        assertTrue(tracker.begin(2))
        tracker.cancel(1)
        assertFalse(tracker.isRequestCancelled(2))
        assertFalse(Thread.currentThread().isInterrupted)
        assertFalse(tracker.begin(3))
        tracker.cancel(2)
        assertTrue(Thread.currentThread().isInterrupted)
        assertTrue(tracker.isRequestCancelled(2))
        for (id in 10L..73L) tracker.cancel(id)
        assertFalse(tracker.isRequestCancelled(1))
        assertTrue(tracker.isRequestCancelled(2))
        assertTrue(tracker.isRequestCancelled(10))
        tracker.finish(2)
        assertFalse(Thread.currentThread().isInterrupted)
        assertTrue(tracker.begin(3))
        assertFalse(tracker.isRequestCancelled(3))
        tracker.finish(3)
    }
}
