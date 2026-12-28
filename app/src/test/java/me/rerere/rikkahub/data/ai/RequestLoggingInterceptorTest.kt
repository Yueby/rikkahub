package me.rerere.rikkahub.data.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import me.rerere.common.android.Logging
import me.rerere.oauth.OAuthHttpClient
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.LinkedBlockingQueue

class RequestLoggingInterceptorTest {
    @Test
    fun oauthRevokeBypassesHttpLoggingOnSuccessAndFailure() = runBlocking {
        val logcat = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .addInterceptor(HttpLoggingInterceptor { logcat.add(it) }.apply {
                level = HttpLoggingInterceptor.Level.HEADERS
            })
            .addNetworkInterceptor(RequestLoggingInterceptor())
            .addNetworkInterceptor { chain ->
                if (chain.request().url.encodedPath == "/transport-error") throw IOException("connection lost")
                chain.proceed(chain.request())
            }
            .build()
        val oauthHttp = client.withoutRequestLogging()
        assertSame(client.proxy, oauthHttp.proxy)
        val oauth = OAuthHttpClient(oauthHttp)
        val forms = LinkedBlockingQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                forms.add(exchange.requestBody.bufferedReader().use { it.readText() })
                exchange.sendResponseHeaders(if (exchange.requestURI.path == "/http-error") 503 else 200, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()

        val loggingEnabled = Logging.isRequestLoggingEnabled()
        Logging.setRequestLoggingEnabled(true)
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            fun revoke(path: String) = OAuthHttpClient.RevokeTokenRequest(
                revocationEndpoint = "$baseUrl/$path",
                clientId = "test-client",
                token = "test-refresh-token",
                tokenTypeHint = "refresh_token",
            )
            oauth.revokeToken(revoke("success"))
            val httpError = runCatching { oauth.revokeToken(revoke("http-error")) }.exceptionOrNull()
            assertTrue(httpError is IOException && httpError.message.orEmpty().startsWith("HTTP 503 "))
            val transportError = runCatching { oauth.revokeToken(revoke("transport-error")) }.exceptionOrNull()
            assertEquals("connection lost", transportError?.message)
            val expectedForm = "token=test-refresh-token&client_id=test-client&token_type_hint=refresh_token"
            assertEquals(listOf(expectedForm, expectedForm), forms.toList())
            val userInfo = Request.Builder()
                .url("$baseUrl/userinfo")
                .header("Authorization", "Bearer test-access-token")
                .build()
            oauthHttp.newCall(userInfo).execute().use { assertEquals(200, it.code) }
            assertTrue(Logging.getRequestLogs().none { it.url.startsWith("$baseUrl/") })
            assertTrue(logcat.isEmpty())

            val providerUrl = "$baseUrl/provider"
            client.newCall(Request.Builder().url(providerUrl).build()).execute().use { assertEquals(200, it.code) }
            assertEquals(200, Logging.getRequestLogs().single { it.url == providerUrl }.responseCode)
            assertTrue(logcat.any { providerUrl in it })
        } finally {
            Logging.setRequestLoggingEnabled(loggingEnabled)
            server.stop(0)
        }
    }
}
