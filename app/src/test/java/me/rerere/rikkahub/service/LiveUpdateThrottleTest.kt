package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.model.GenerationPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class LiveUpdateThrottleTest {
    @Test
    fun `execution is sent immediately while updates within each phase are throttled`() {
        val throttle = LiveUpdateThrottle()
        val id = Uuid.random()
        val generating = GenerationPhase.GeneratingToolArguments("write", 0)
        val running = GenerationPhase.RunningTool("write", "{}")

        assertTrue(throttle.shouldSend(id, generating, 0L))
        assertFalse(throttle.shouldSend(id, generating.copy(inputChars = 80), 100L))
        assertTrue(throttle.shouldSend(id, running, 200L))
        assertFalse(throttle.shouldSend(id, running, 1199L))
        assertTrue(throttle.shouldSend(id, running, 1200L))
        assertTrue(throttle.shouldSend(id, GenerationPhase.Writing("done"), 1201L))
    }

    @Test
    fun `clearing a conversation resets only its own throttle`() {
        val throttle = LiveUpdateThrottle()
        val first = Uuid.random()
        val second = Uuid.random()
        val phase = GenerationPhase.Waiting

        assertTrue(throttle.shouldSend(first, phase, 0L))
        assertTrue(throttle.shouldSend(second, phase, 1L))
        throttle.clear(first)
        assertTrue(throttle.shouldSend(first, phase, 2L))
        assertFalse(throttle.shouldSend(second, phase, 3L))
    }
}
