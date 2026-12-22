package me.rerere.ai.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyRouletteTest {
    @Test
    fun stickySelectionPinsSameKeyAcrossCallsForSession() {
        val roulette = KeyRoulette.default()
        val keys = "sk-key-1, sk-key-2, sk-key-3, sk-key-4"
        val first = roulette.next(keys, providerId = "provider-a", sessionId = "conv-123")
        repeat(20) {
            assertEquals(first, roulette.next(keys, providerId = "provider-a", sessionId = "conv-123"))
        }
    }

    @Test
    fun stickySelectionDistributesAcrossDifferentSessions() {
        val roulette = KeyRoulette.default()
        val keys = "sk-1, sk-2, sk-3, sk-4"
        val picked = (1..40).map { index ->
            roulette.next(keys, providerId = "provider-a", sessionId = "session-$index")
        }.toSet()
        assertTrue("Expected sticky hash to distribute across multiple keys, got $picked", picked.size >= 3)
    }

    @Test
    fun fallsBackCleanlyForSingleOrEmptyKey() {
        val roulette = KeyRoulette.default()
        assertEquals("sk-only", roulette.next("sk-only", "p1", "s1"))
        assertEquals("", roulette.next("", "p1", "s1"))
    }

    @Test
    fun failsOverToNextKeyAndStaysStickyAfterKeyLevelFailure() {
        val roulette = KeyRoulette.default()
        val keys = "sk-key-1, sk-key-2, sk-key-3"
        val initial = roulette.next(keys, providerId = "provider-a", sessionId = "conv-failover")
        roulette.markKeyFailed(keys, providerId = "provider-a", sessionId = "conv-failover", failedKey = initial)
        val switched = roulette.next(keys, providerId = "provider-a", sessionId = "conv-failover")
        assertTrue("Expected failover to switch away from failed key", switched != initial)
        repeat(10) {
            assertEquals(switched, roulette.next(keys, providerId = "provider-a", sessionId = "conv-failover"))
        }
        assertTrue(KeyRoulette.isKeyLevelFailureStatus(401))
        assertTrue(KeyRoulette.isKeyLevelFailureStatus(429))
    }

    @Test
    fun concurrentFailuresOnSameKeyDoNotRotateBackToFailedKeyInTwoKeyPool() {
        val roulette = KeyRoulette.default()
        val keys = "sk-a, sk-b"
        val initial = roulette.next(keys, providerId = "provider-two", sessionId = "conv-concurrent")
        // Two concurrent requests fail on the same initial key
        roulette.markKeyFailed(keys, providerId = "provider-two", sessionId = "conv-concurrent", failedKey = initial)
        roulette.markKeyFailed(keys, providerId = "provider-two", sessionId = "conv-concurrent", failedKey = initial)
        val after = roulette.next(keys, providerId = "provider-two", sessionId = "conv-concurrent")
        assertTrue("Second concurrent failure on $initial must not rotate back to $initial", after != initial)
    }
}
