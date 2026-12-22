package me.rerere.ui.toast

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

class ToasterStateTest {
    @Test
    fun deduplicatesIdenticalVisibleToastsAndRefreshesDuration() = runBlocking {
        val state = ToasterState(scope = this, maxVisibleToasts = 3)

        state.show("已填入输入框", duration = 260.milliseconds)
        state.show("已填入输入框", duration = 260.milliseconds)
        state.show("已填入输入框", duration = 260.milliseconds)

        assertEquals(1, state.items.size)
        assertTrue(state.items.single().visibleState.targetState)

        // Wait 160ms and re-trigger: should refresh the 260ms timer rather than stacking a duplicate.
        delay(160.milliseconds)
        state.show("已填入输入框", duration = 260.milliseconds)
        assertEquals(1, state.items.size)

        // At +160ms more (320ms total, 160ms since refresh) it must still be visible.
        delay(160.milliseconds)
        assertTrue(state.items.single().visibleState.targetState)

        // After the refreshed 260ms window elapses, it should dismiss cleanly.
        delay(200.milliseconds)
        assertFalse(state.items.single().visibleState.targetState)
    }

    @Test
    fun keepsDistinctMessagesAndProgressHandlesSeparate() = runBlocking {
        val state = ToasterState(scope = this, maxVisibleToasts = 3)

        val handle = state.showProgress("正在处理")
        state.show("正在处理", duration = 120.milliseconds)
        state.show("另一条消息", type = ToastType.Info, duration = 120.milliseconds)

        assertEquals(3, state.items.size)
        handle.dismiss()
        assertFalse(state.items.first().visibleState.targetState)

        delay(220.milliseconds)
        assertTrue(state.items.none { it.visibleState.targetState })
    }
}
