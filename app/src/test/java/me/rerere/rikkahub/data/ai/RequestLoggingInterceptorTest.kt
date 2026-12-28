package me.rerere.rikkahub.data.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import me.rerere.common.android.Logging
import me.rerere.oauth.OAuthHttpClient
import me.rerere.rikkahub.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.LinkedBlockingQueue

class RequestLoggingInterceptorTest {
    @Test
    fun requestLoggingInterceptorRedactsSensitiveHeadersCaseInsensitively() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { exchange ->
            try {
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.responseHeaders.add("set-cookie", "session=INERT-SET-COOKIE-6666; HttpOnly")
                exchange.sendResponseHeaders(200, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()

        val loggingEnabled = Logging.isRequestLoggingEnabled()
        Logging.setRequestLoggingEnabled(true)
        try {
            val client = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .addNetworkInterceptor(RequestLoggingInterceptor())
                .build()
            val url = "http://127.0.0.1:${server.address.port}/v1/models"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer INERT-AUTH-TOKEN-1111")
                .header("x-api-key", "INERT-ANTHROPIC-KEY-2222")
                .header("X-Goog-Api-Key", "INERT-GOOGLE-KEY-3333")
                .header("API-Key", "INERT-API-KEY-5555")
                .header("Cookie", "session=INERT-COOKIE-4444")
                .header("proxy-authorization", "Basic INERT-PROXY-REDACTED")
                .header("Content-Type", "application/json")
                .header("Accept-Language", "zh-CN")
                .header("User-Agent", "RikkaHub-Test")
                .build()

            client.newCall(request).execute().use { assertEquals(200, it.code) }

            val entry = Logging.getRequestLogs().last { it.url == url }
            assertEquals("██", entry.requestHeaders["Authorization"])
            assertEquals("██", entry.requestHeaders["x-api-key"])
            assertEquals("██", entry.requestHeaders["X-Goog-Api-Key"])
            assertEquals("██", entry.requestHeaders["API-Key"])
            assertEquals("██", entry.requestHeaders["Cookie"])
            assertEquals("██", entry.requestHeaders["proxy-authorization"])
            assertEquals("application/json", entry.requestHeaders["Content-Type"])
            assertEquals("zh-CN", entry.requestHeaders["Accept-Language"])
            assertEquals("RikkaHub-Test", entry.requestHeaders["User-Agent"])

            val setCookieValue = entry.responseHeaders.entries
                .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                ?.value
            assertEquals("██", setCookieValue)
            val contentTypeValue = entry.responseHeaders.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
            assertEquals("application/json", contentTypeValue)
        } finally {
            Logging.setRequestLoggingEnabled(loggingEnabled)
            server.stop(0)
        }
    }

    @Test
    fun httpLoggingInterceptorRedactsSensitiveHeadersInDebugAndDisablesInRelease() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { exchange ->
            try {
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.responseHeaders.add("Set-Cookie", "session=INERT-SET-COOKIE-6666; HttpOnly")
                exchange.sendResponseHeaders(200, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()

        try {
            val url = "http://127.0.0.1:${server.address.port}/v1/models"
            fun buildRequest() = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer INERT-AUTH-TOKEN-1111")
                .header("x-api-key", "INERT-ANTHROPIC-KEY-2222")
                .header("x-goog-api-key", "INERT-GOOGLE-KEY-3333")
                .header("api-key", "INERT-API-KEY-5555")
                .header("Cookie", "session=INERT-COOKIE-4444")
                .header("Proxy-Authorization", "Basic INERT-PROXY-REDACTED")
                .header("Content-Type", "application/json")
                .header("Accept-Language", "zh-CN")
                .header("User-Agent", "RikkaHub-Test")
                .build()

            val debugLogs = mutableListOf<String>()
            val debugInterceptor = createHttpLoggingInterceptor(
                isDebug = true,
                logger = { debugLogs.add(it) },
            )
            assertNotNull(debugInterceptor)
            val debugClient = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .apply { debugInterceptor?.let(::addInterceptor) }
                .build()
            debugClient.newCall(buildRequest()).execute().use { assertEquals(200, it.code) }

            val joinedDebugLogs = debugLogs.joinToString("\n")
            val secretMarkers = listOf(
                "INERT-AUTH-TOKEN-1111",
                "INERT-ANTHROPIC-KEY-2222",
                "INERT-GOOGLE-KEY-3333",
                "INERT-API-KEY-5555",
                "INERT-COOKIE-4444",
                "INERT-SET-COOKIE-6666",
                "INERT-PROXY-REDACTED",
            )
            for (marker in secretMarkers) {
                assertFalse("Expected $marker to be redacted from debug logs", marker in joinedDebugLogs)
            }
            assertTrue("Expected redacted Authorization header", "Authorization: ██" in joinedDebugLogs)
            assertTrue("Expected redacted x-api-key header", "x-api-key: ██" in joinedDebugLogs)
            assertTrue("Expected redacted x-goog-api-key header", "x-goog-api-key: ██" in joinedDebugLogs)
            assertTrue("Expected redacted api-key header", "api-key: ██" in joinedDebugLogs)
            assertTrue("Expected redacted Cookie header", "Cookie: ██" in joinedDebugLogs)
            assertTrue("Expected redacted Proxy-Authorization header", "Proxy-Authorization: ██" in joinedDebugLogs)
            assertTrue(
                "Expected redacted Set-Cookie header",
                debugLogs.any { it.equals("Set-Cookie: ██", ignoreCase = true) },
            )
            assertTrue(
                "Expected non-sensitive Content-Type header",
                "Content-Type: application/json" in joinedDebugLogs
            )
            assertTrue("Expected non-sensitive Accept-Language header", "Accept-Language: zh-CN" in joinedDebugLogs)
            assertTrue("Expected non-sensitive User-Agent header", "User-Agent: RikkaHub-Test" in joinedDebugLogs)

            val releaseLogs = mutableListOf<String>()
            val releaseInterceptor = createHttpLoggingInterceptor(
                isDebug = false,
                logger = { releaseLogs.add(it) },
            )
            assertNull(releaseInterceptor)
            val releaseClient = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .apply { releaseInterceptor?.let(::addInterceptor) }
                .build()
            releaseClient.newCall(buildRequest()).execute().use { assertEquals(200, it.code) }
            assertTrue("Expected no HTTP logs in release mode", releaseLogs.isEmpty())

            val buildConfigInterceptor = createHttpLoggingInterceptor(isDebug = BuildConfig.DEBUG)
            assertEquals(BuildConfig.DEBUG, buildConfigInterceptor != null)
        } finally {
            server.stop(0)
        }
    }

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
