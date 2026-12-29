package me.rerere.rikkahub.data.ai.mcp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import me.rerere.oauth.OAuthAuthorizationLauncher
import me.rerere.oauth.OAuthHttpClient
import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList

class McpOAuthSecurityTest {

    @Test
    fun `rejected endpoints describe supported origins without echoing credentials`() {
        val endpoint = "http://192.168.1.20/token?code=private-code"
        val error = runCatching { validateMcpOAuthUrl(endpoint, endpoint) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("HTTPS"))
        assertFalse(error?.message.orEmpty().contains("private-code"))
    }

    @Test
    fun `blocks cross-port loopback SSRF across discovery redirects issuer and registration`() = runBlocking {
        val internalHits = CopyOnWriteArrayList<String>()
        val internalServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                internalHits += "${exchange.requestMethod} ${exchange.requestURI}"
                val body = """{"status":"hit"}""".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val internalPort = internalServer.address.port

        val remoteServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange ->
                exchange.responseHeaders.add(
                    "WWW-Authenticate",
                    """Bearer resource_metadata="http://127.0.0.1:$internalPort/internal-probe"""",
                )
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
            }
            createContext("/redirect") { exchange ->
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:$internalPort/redirect-probe",
                )
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            createContext("/") { exchange ->
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            }
            start()
        }
        val remotePort = remoteServer.address.port

        try {
            val publicClient = buildMcpOAuthPublicOkHttpClient()
            val discoveryClient = McpOAuthDiscoveryClient(publicClient)
            val oauthClient = OAuthHttpClient(publicClient)

            // 1. 401 WWW-Authenticate resource_metadata 指向另一回环端口，不得触达 internalServer
            val prmError = runCatching {
                discoveryClient.discoverProtectedResource("http://127.0.0.1:$remotePort/mcp")
            }.exceptionOrNull()
            assertTrue("Expected discovery failure when resource_metadata is blocked", prmError != null)

            // 2. 302 重定向指向另一回环端口，不得触达 internalServer
            val redirectError = runCatching {
                discoveryClient.discoverProtectedResource("http://127.0.0.1:$remotePort/redirect")
            }.exceptionOrNull()
            assertTrue("Expected discovery failure on cross-port redirect", redirectError != null)

            // 3. discoverAuthorizationServer 指向另一回环端口，直接拒绝
            val asError = runCatching {
                discoveryClient.discoverAuthorizationServer("http://127.0.0.1:$internalPort/internal-as")
            }.exceptionOrNull()
            assertTrue("Expected IllegalArgumentException for internal issuer", asError is IllegalArgumentException)

            val asWithRemoteServerError = runCatching {
                discoveryClient.discoverAuthorizationServer(
                    issuer = "http://127.0.0.1:$internalPort/internal-as",
                    serverUrl = "http://127.0.0.1:$remotePort/mcp",
                )
            }.exceptionOrNull()
            assertTrue(
                "Expected IllegalArgumentException for cross-port issuer",
                asWithRemoteServerError is IllegalArgumentException,
            )

            // 4. 公网防 SSRF OkHttpClient 上的 registerClient 拒绝连接回环地址
            val registerError = runCatching {
                oauthClient.registerClient(
                    registrationEndpoint = "http://127.0.0.1:$internalPort/internal-register",
                    request = OAuthHttpClient.ClientRegistrationRequest(
                        clientName = "RikkaHub",
                        redirectUris = listOf(MCP_OAUTH_REDIRECT_URI),
                    ),
                )
            }.exceptionOrNull()
            assertTrue("Expected IOException for loopback registration, got $registerError", registerError is IOException)

            assertEquals("No request should ever reach internal loopback server", emptyList<String>(), internalHits)
        } finally {
            remoteServer.stop(0)
            internalServer.stop(0)
        }
    }

    @Test
    fun `allows same-origin loopback discovery and bounded redirects`() = runBlocking {
        var port = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp-redirect") { exchange ->
                exchange.responseHeaders.add("Location", "/mcp")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            createContext("/mcp") { exchange ->
                exchange.responseHeaders.add(
                    "WWW-Authenticate",
                    """Bearer resource_metadata="http://127.0.0.1:$port/prm"""",
                )
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
            }
            createContext("/prm") { exchange ->
                val body = """{"resource":"http://127.0.0.1:$port/mcp","authorization_servers":["http://127.0.0.1:$port/as"]}"""
                    .toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            createContext("/.well-known/oauth-authorization-server/as") { exchange ->
                val body = """{
                    "issuer":"http://127.0.0.1:$port/as",
                    "authorization_endpoint":"http://127.0.0.1:$port/authorize",
                    "token_endpoint":"http://127.0.0.1:$port/token",
                    "registration_endpoint":"http://127.0.0.1:$port/register"
                }""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            createContext("/loop") { exchange ->
                exchange.responseHeaders.add("Location", "/loop")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            start()
        }
        port = server.address.port

        try {
            val discoveryClient = McpOAuthDiscoveryClient(buildMcpOAuthPublicOkHttpClient())
            val serverUrl = "http://127.0.0.1:$port/mcp-redirect"

            val prm = discoveryClient.discoverProtectedResource(serverUrl)
            assertEquals(listOf("http://127.0.0.1:$port/as"), prm.authorizationServers)

            val asMeta = discoveryClient.discoverAuthorizationServer(
                issuer = "http://127.0.0.1:$port/as",
                serverUrl = serverUrl,
            )
            assertEquals("http://127.0.0.1:$port/authorize", asMeta.authorizationEndpoint)
            assertEquals("http://127.0.0.1:$port/token", asMeta.tokenEndpoint)

            // 超过 5 跳重定向应失败
            val loopError = runCatching {
                discoveryClient.discoverProtectedResource("http://127.0.0.1:$port/loop")
            }.exceptionOrNull()
            assertTrue("Expected failure on infinite redirect loop", loopError != null)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `url policy rejects private addresses plaintext remote endpoints and cross-origin loopback`() {
        val remoteServer = "https://mcp.example.com/mcp"

        assertTrue(isAllowedMcpOAuthUrl("https://auth.example.com/oauth/authorize", remoteServer))
        assertTrue(isAllowedMcpOAuthUrl("https://auth.example.com:8443/oauth/token", remoteServer))

        val blockedForRemote = listOf(
            "http://auth.example.com/oauth/authorize",
            "http://127.0.0.1:8080/internal",
            "https://127.0.0.1/internal",
            "https://localhost/internal",
            "https://[::1]/internal",
            "https://10.0.0.1/token",
            "https://172.16.0.1/token",
            "https://192.168.1.1/token",
            "https://169.254.169.254/latest/meta-data",
            "https://metadata.internal/token",
            "https://printer.local/token",
            "https://user:pass@auth.example.com/token",
        )
        for (url in blockedForRemote) {
            assertFalse("Expected $url to be rejected for remote MCP", isAllowedMcpOAuthUrl(url, remoteServer))
        }

        val localServer = "http://127.0.0.1:8080/mcp"
        assertTrue(isAllowedMcpOAuthUrl("http://127.0.0.1:8080/oauth/token", localServer))
        assertFalse(isAllowedMcpOAuthUrl("http://127.0.0.1:9090/oauth/token", localServer))
        assertFalse(isAllowedMcpOAuthUrl("http://localhost:8080/oauth/token", localServer))
        assertFalse(isAllowedMcpOAuthUrl("http://10.0.0.1:8080/oauth/token", localServer))
        assertFalse(isAllowedMcpOAuthUrl("http://user:pass@127.0.0.1:8080/oauth/token", localServer))

        val localHttpsServer = "https://localhost:8443/mcp"
        assertTrue(isAllowedMcpOAuthUrl("https://localhost:8443/oauth/authorize", localHttpsServer))
        assertFalse(isAllowedMcpOAuthUrl("http://localhost:8443/oauth/authorize", localHttpsServer))
    }

    @Test
    fun `loopback http authorization selects loopback launcher while remote http and private ip remain blocked`() {
        val publicLauncher = OAuthAuthorizationLauncher { _, _ -> }
        val loopbackLauncher = OAuthAuthorizationLauncher { _, _ -> }

        val localHttpServer = "http://127.0.0.1:8080/mcp"
        val validatedLocalHttp = validateMcpOAuthUrl("http://127.0.0.1:8080/authorize", localHttpServer)
        assertTrue(validatedLocalHttp.isLoopback)
        assertSame(
            loopbackLauncher,
            selectMcpOAuthAuthorizationLauncher(validatedLocalHttp, publicLauncher, loopbackLauncher),
        )

        val oauthClient = OAuthHttpClient(buildMcpOAuthLoopbackOkHttpClient())
        val authUrl = oauthClient.buildAuthorizationUrl(
            OAuthHttpClient.AuthorizationRequest(
                authorizationEndpoint = validatedLocalHttp.url.toString(),
                clientId = "local-client",
                redirectUri = MCP_OAUTH_REDIRECT_URI,
                pkce = OAuthHttpClient.Pkce(verifier = "verifier", challenge = "challenge"),
                state = "state",
                allowLoopbackHttp = validatedLocalHttp.isLoopback && validatedLocalHttp.url.scheme == "http",
            )
        )
        assertTrue(authUrl.startsWith("http://127.0.0.1:8080/authorize?"))

        val localHttpsServer = "https://localhost:8443/mcp"
        val validatedLocalHttps = validateMcpOAuthUrl("https://localhost:8443/authorize", localHttpsServer)
        assertTrue(validatedLocalHttps.isLoopback)
        assertSame(
            publicLauncher,
            selectMcpOAuthAuthorizationLauncher(validatedLocalHttps, publicLauncher, loopbackLauncher),
        )

        val remoteServer = "https://mcp.example.com/mcp"
        val validatedRemote = validateMcpOAuthUrl("https://auth.example.com/authorize", remoteServer)
        assertFalse(validatedRemote.isLoopback)
        assertSame(
            publicLauncher,
            selectMcpOAuthAuthorizationLauncher(validatedRemote, publicLauncher, loopbackLauncher),
        )

        for (blocked in listOf(
            "http://auth.example.com/authorize",
            "http://10.0.0.1:8080/authorize",
            "http://192.168.1.10:8080/authorize",
        )) {
            assertFalse("Expected $blocked to be rejected for remote MCP", isAllowedMcpOAuthUrl(blocked, remoteServer))
            assertFalse("Expected $blocked to be rejected for local MCP", isAllowedMcpOAuthUrl(blocked, localHttpServer))
        }
    }

    @Test
    fun `dns guard blocks rebinding to private and loopback addresses`() {
        val loopbackRebindClient = buildMcpOAuthPublicOkHttpClient(
            dnsLookup = Dns { listOf(InetAddress.getByName("127.0.0.1")) },
        )
        val privateRebindClient = buildMcpOAuthPublicOkHttpClient(
            dnsLookup = Dns { listOf(InetAddress.getByName("10.0.0.5")) },
        )
        val badLocalClient = buildMcpOAuthLoopbackOkHttpClient(
            dnsLookup = Dns { listOf(InetAddress.getByName("10.0.0.5")) },
        )

        val publicRequest = Request.Builder().url("https://rebind.example.com/token").build()
        assertTrue(
            runCatching { loopbackRebindClient.newCall(publicRequest).execute().close() }
                .exceptionOrNull() is UnknownHostException,
        )
        assertTrue(
            runCatching { privateRebindClient.newCall(publicRequest).execute().close() }
                .exceptionOrNull() is UnknownHostException,
        )

        val localRequest = Request.Builder().url("http://localhost:8080/token").build()
        assertTrue(
            runCatching { badLocalClient.newCall(localRequest).execute().close() }
                .exceptionOrNull() is UnknownHostException,
        )
    }

    @Test
    fun `oauth http client does not follow redirects on registration or token calls`() = runBlocking {
        val internalHits = CopyOnWriteArrayList<String>()
        val internalServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                internalHits += "${exchange.requestMethod} ${exchange.requestURI}"
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            start()
        }
        val redirectServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/register") { exchange ->
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:${internalServer.address.port}/redirected-register",
                )
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            start()
        }

        try {
            val loopbackOAuthClient = OAuthHttpClient(buildMcpOAuthLoopbackOkHttpClient())
            val error = runCatching {
                loopbackOAuthClient.registerClient(
                    registrationEndpoint = "http://127.0.0.1:${redirectServer.address.port}/register",
                    request = OAuthHttpClient.ClientRegistrationRequest(
                        clientName = "RikkaHub",
                        redirectUris = listOf(MCP_OAUTH_REDIRECT_URI),
                    ),
                )
            }.exceptionOrNull()

            assertTrue("Expected IOException on 302 redirect", error is IOException)
            assertEquals(emptyList<String>(), internalHits)
        } finally {
            redirectServer.stop(0)
            internalServer.stop(0)
        }
    }
}
