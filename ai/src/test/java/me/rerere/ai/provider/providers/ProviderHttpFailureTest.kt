package me.rerere.ai.provider.providers

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.claude.ClaudeProvider
import me.rerere.ai.provider.providers.google.GoogleProvider
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.HttpException
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.IOException

class ProviderHttpFailureTest {
    private val messages = listOf(UIMessage.user("Hello"))
    private val params = TextGenerationParams(model = Model(modelId = "test-model"), sessionId = "session")

    @Test
    fun interruptedErrorBodyKeepsStatusAndRotatesStickyKey() = runBlocking {
        assertKeyRotation(ProviderSetting.OpenAI(apiKey = KEYS), "Authorization", { OpenAIProvider(it) })
        assertKeyRotation(
            ProviderSetting.OpenAI(apiKey = KEYS, useResponseApi = true),
            "Authorization",
            { OpenAIProvider(it) },
        )
        assertKeyRotation(ProviderSetting.Claude(apiKey = KEYS), "x-api-key", { ClaudeProvider(it) })
        for (interactions in listOf(false, true)) {
            assertKeyRotation(
                ProviderSetting.Google(apiKey = KEYS, useInteractionsApi = interactions),
                "x-goog-api-key",
                { GoogleProvider(it) },
            )
        }
    }

    @Test
    fun bothGoogleApisExposeFallbackStatusesInStreamingAndNonStreamingCalls() = runBlocking {
        for (interactions in listOf(false, true)) {
            val setting = ProviderSetting.Google(apiKey = KEYS, useInteractionsApi = interactions)
            for (status in listOf(429, 500, 502, 503, 504, 529)) {
                val provider = GoogleProvider(errorClient(status))
                assertHttpStatus(status) { provider.generateText(setting, messages, params) }
                assertHttpStatus(status) { provider.streamText(setting, messages, params).toList() }
            }
        }
    }

    private suspend fun <T : ProviderSetting> assertKeyRotation(
        setting: T,
        keyHeader: String,
        createProvider: (OkHttpClient) -> Provider<T>,
    ) {
        val keys = mutableListOf<String>()
        val provider = createProvider(errorClient(429) { response ->
            val request = response.request
            keys += checkNotNull(request.header(keyHeader) ?: request.url.queryParameter("key"))
        })

        repeat(2) {
            assertHttpStatus(429) { provider.generateText(setting, messages, params) }
        }
        assertNotEquals(keys[0], keys[1])
    }

    private suspend fun assertHttpStatus(status: Int, block: suspend () -> Unit) {
        val error = try {
            block()
            throw AssertionError("Expected HTTP $status")
        } catch (error: HttpException) {
            error
        }
        assertEquals(status, error.statusCode)
    }

    private fun errorClient(status: Int, onResponse: (Response) -> Unit = {}): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Request failed")
                .body(object : ResponseBody() {
                    private val body = object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("Disconnected")
                        override fun timeout(): Timeout = Timeout.NONE
                        override fun close() = Unit
                    }.buffer()

                    override fun contentType(): MediaType? = null
                    override fun contentLength(): Long = 1
                    override fun source() = body
                })
                .build()
                .also(onResponse)
        }.build()

    private companion object {
        const val KEYS = "first,second"
    }
}
