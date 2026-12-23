package me.rerere.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.rerere.ai.util.KeyRoulette
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException

class ApiKeyFailoverTest {
    @Test
    fun fallsBackAfterCredentialAndQuotaFailures() = runBlocking {
        val failures = listOf(
            401 to "",
            402 to "",
            403 to """{"message":"You do not have enough money"}""",
            403 to """{"error":{"code":"API_KEY_PLAN_INACTIVE"}}""",
            403 to """{"message":"Monthly quota exhausted"}""",
            403 to """{"message":"You have exceeded your current quota"}""",
            429 to """{"code":"RATE_LIMIT_EXCEEDED"}""",
            429 to "Your request has been blocked due to excessive requests.",
            429 to "Rate limit exceeded for your API key.",
            432 to "",
            433 to "",
        )
        for ((status, body) in failures) {
            val attempts = mutableListOf<String>()
            val result = executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
                attempts += key
                if (key == "key-a") response(status, body).requireSearchSuccess(tavily = true)
                key
            }
            assertEquals("HTTP $status", "key-b", result.getOrThrow())
            assertEquals(listOf("key-a", "key-b"), attempts)
        }
    }

    @Test
    fun startsAtRouletteSelectionAndWrapsWithoutRepeatingKeys() = runBlocking {
        val attempts = mutableListOf<String>()
        val result = executeWithApiKeyFailover(
            " key-a, key-b\nkey-c\tkey-b, ",
            "provider",
            startAt("key-b"),
        ) { key ->
            attempts += key
            if (key != "key-a") response(401).requireSearchSuccess()
            key
        }
        assertEquals("key-a", result.getOrThrow())
        assertEquals(listOf("key-b", "key-c", "key-a"), attempts)
    }

    @Test
    fun stopsOnUnrelatedErrors() = runBlocking {
        val failures = listOf(
            400 to "Invalid query",
            403 to "Forbidden",
            429 to "Too Many Requests",
            429 to "Rate limit exceeded for this IP",
            429 to "IP rate limit exceeded",
            429 to "Rate limit exceeded for your IP",
            403 to "IP quota exceeded",
            429 to """{"code":"IP_RATE_LIMIT_EXCEEDED"}""",
            429 to """{"tag":"RATE_LIMIT_EXCEEDED","error":"Network rate limit exceeded"}""",
            432 to "",
            500 to "Server error",
        )
        for ((status, body) in failures) {
            val attempts = mutableListOf<String>()
            val result = executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
                attempts += key
                response(status, body).requireSearchSuccess()
            }
            assertTrue("HTTP $status", result.isFailure)
            assertEquals(listOf("key-a"), attempts)
        }

        val timeout = SocketTimeoutException("timeout")
        val attempts = mutableListOf<String>()
        val result = executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
            attempts += key
            throw timeout
        }
        assertSame(timeout, result.exceptionOrNull())
        assertEquals(listOf("key-a"), attempts)
    }

    @Test
    fun returnsLastFailureWithoutEchoingCredentials() = runBlocking {
        val attempts = mutableListOf<String>()
        val result = executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
            attempts += key
            val status = if (key == "key-a") 401 else 403
            response(status, """{"message":"Quota exhausted for $key"}""").requireSearchSuccess()
        }
        val error = requireNotNull(result.exceptionOrNull())
        assertEquals("Search request failed (status 403)", error.message)
        assertFalse(error.stackTraceToString().contains("key-b"))
        assertEquals(listOf("key-a", "key-b"), attempts)

        val invalidHeader = executeWithApiKeyFailover("key-a", "provider", startAt("key-a")) { key ->
            throw IllegalArgumentException("Invalid header: $key")
        }
        assertFalse(requireNotNull(invalidHeader.exceptionOrNull()).stackTraceToString().contains("key-a"))
    }

    @Test
    fun triesASingleDistinctKeyOnlyOnceAndPreservesKeylessCalls() = runBlocking {
        val attempts = mutableListOf<String>()
        val result = executeWithApiKeyFailover("key-a,key-a", "provider", startAt("key-a")) { key ->
            attempts += key
            response(401).requireSearchSuccess()
        }
        assertTrue(result.isFailure)
        assertEquals(listOf("key-a"), attempts)
        assertEquals("", executeWithApiKeyFailover("", "provider", startAt("")) { it }.getOrThrow())
    }

    @Test
    fun stopsOnSharedGlobalQuotaErrorsWithoutTryingOtherKeys() = runBlocking {
        for (body in listOf(
            """{"message":"Global quota exceeded"}""",
            """{"message":"Per-IP quota exceeded"}""",
        )) {
            val attempts = mutableListOf<String>()
            val result = executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
                attempts += key
                response(429, body).requireSearchSuccess()
            }
            assertTrue(result.isFailure)
            assertEquals(listOf("key-a"), attempts)
        }
    }

    @Test
    fun cancellationPropagatesWithoutTryingAnotherKey() = runBlocking {
        val attempts = mutableListOf<String>()
        val canceled = CancellationException("canceled")
        try {
            executeWithApiKeyFailover("key-a,key-b", "provider", startAt("key-a")) { key ->
                attempts += key
                throw canceled
            }
            fail("Cancellation should propagate")
        } catch (e: CancellationException) {
            assertSame(canceled, e)
        }
        assertEquals(listOf("key-a"), attempts)
    }

    private fun startAt(first: String) = object : KeyRoulette {
        override fun next(keys: String, providerId: String, sessionId: String?): String {
            assertEquals("provider", providerId)
            return first
        }
    }

    private fun response(code: Int, body: String = "") = Response.Builder()
        .request(Request.Builder().url("https://example.com/search").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Search error")
        .body(body.toResponseBody())
        .build()
}
