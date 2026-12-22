package me.rerere.rikkahub.enhancement.reliability

import kotlinx.coroutines.CancellationException
import me.rerere.ai.util.HttpException
import me.rerere.rikkahub.data.ai.isFallbackEligible
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ModelFallbackPolicyTest {
    @Test
    fun acceptsTransientHttpAndIoFailures() {
        for (status in listOf(429, 500, 502, 503, 504, 529)) {
            assertTrue(HttpException("failure", statusCode = status).isFallbackEligible())
        }
        assertTrue(IOException("connection reset").isFallbackEligible())
    }

    @Test
    fun rejectsCancellationAndOtherErrors() {
        for (status in listOf(null, 400, 401, 402, 403, 404, 501)) {
            assertFalse(HttpException("failure", statusCode = status).isFallbackEligible())
        }
        assertFalse(CancellationException().isFallbackEligible(admissionRetriesExhausted = true))
        assertFalse(IllegalStateException().isFallbackEligible())
    }

    @Test
    fun waitsForAdmissionRetriesToBeExhausted() {
        val timeout = HttpException(
            "admission timeout",
            statusCode = 429,
            limitSource = "openrouter_admission_control",
        )
        assertFalse(timeout.isFallbackEligible())
        assertTrue(timeout.isFallbackEligible(admissionRetriesExhausted = true))
    }
}
