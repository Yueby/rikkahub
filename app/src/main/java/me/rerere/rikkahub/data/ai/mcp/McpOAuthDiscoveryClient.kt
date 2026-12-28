package me.rerere.rikkahub.data.ai.mcp

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "McpOAuthDiscovery"

/** MCP 授权规范特有的资源服务器与授权服务器元数据发现。 */
internal class McpOAuthDiscoveryClient(
    private val httpClient: OkHttpClient,
    private val loopbackHttpClient: OkHttpClient = buildMcpOAuthLoopbackOkHttpClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Serializable
    data class ProtectedResourceMetadata(
        val resource: String? = null,
        @SerialName("authorization_servers") val authorizationServers: List<String> = emptyList(),
        @SerialName("scopes_supported") val scopesSupported: List<String>? = null,
    )

    @Serializable
    data class AuthorizationServerMetadata(
        val issuer: String? = null,
        @SerialName("authorization_endpoint") val authorizationEndpoint: String? = null,
        @SerialName("token_endpoint") val tokenEndpoint: String? = null,
        @SerialName("registration_endpoint") val registrationEndpoint: String? = null,
        @SerialName("scopes_supported") val scopesSupported: List<String>? = null,
        @SerialName("code_challenge_methods_supported") val codeChallengeMethodsSupported: List<String>? = null,
        @SerialName("client_id_metadata_document_supported") val clientIdMetadataDocumentSupported: Boolean = false,
    )

    /**
     * 优先根据 MCP Server 401 响应中的 resource_metadata 定位，退回 RFC 9728
     * well-known 路径。
     */
    suspend fun discoverProtectedResource(serverUrl: String): ProtectedResourceMetadata =
        withContext(Dispatchers.IO) {
            validateMcpOAuthUrl(serverUrl, serverUrl)
            val candidates = buildList {
                probeResourceMetadataUrl(serverUrl)?.let { add(it) }
                addAll(wellKnownProtectedResourceUrls(serverUrl))
            }.distinct()
            for (url in candidates) {
                val metadata = runCatching {
                    getJson<ProtectedResourceMetadata>(url, serverUrl)
                }.getOrNull()
                if (metadata != null && metadata.authorizationServers.isNotEmpty()) {
                    logInfo("Protected resource metadata: $url -> ${metadata.authorizationServers}")
                    return@withContext metadata
                }
            }
            error("无法发现受保护资源元数据 (protected resource metadata)")
        }

    /** 依次尝试 RFC 8414 与 OIDC Discovery 的 well-known 路径。 */
    suspend fun discoverAuthorizationServer(
        issuer: String,
        serverUrl: String? = null,
    ): AuthorizationServerMetadata =
        withContext(Dispatchers.IO) {
            validateMcpOAuthUrl(issuer, serverUrl)
            for (url in wellKnownAuthorizationServerUrls(issuer)) {
                val metadata = runCatching {
                    getJson<AuthorizationServerMetadata>(url, serverUrl)
                }.getOrNull()
                if (metadata?.authorizationEndpoint != null && metadata.tokenEndpoint != null) {
                    logInfo("Authorization server metadata: $url")
                    return@withContext metadata
                }
            }
            error("无法发现授权服务器元数据 (authorization server metadata): $issuer")
        }

    private suspend fun probeResourceMetadataUrl(serverUrl: String): String? {
        return runCatching {
            executeGetWithRedirects(
                rawUrl = serverUrl,
                serverUrl = serverUrl,
                acceptHeader = "application/json, text/event-stream",
            ).use { response ->
                if (response.code != 401) return null
                val header = response.header("WWW-Authenticate") ?: return null
                val metadataUrl = RESOURCE_METADATA_REGEX.find(header)?.groupValues?.getOrNull(1)
                    ?: return null
                metadataUrl.takeIf { isAllowedMcpOAuthUrl(it, serverUrl) }
            }
        }.getOrNull()
    }

    private fun wellKnownProtectedResourceUrls(serverUrl: String): List<String> {
        val url = serverUrl.toHttpUrlOrNull() ?: return emptyList()
        val origin = "${url.scheme}://${url.host}${portSuffix(url)}"
        val path = url.encodedPath.trimEnd('/')
        return buildList {
            if (path.isNotEmpty() && path != "/") {
                add("$origin/.well-known/oauth-protected-resource$path")
            }
            add("$origin/.well-known/oauth-protected-resource")
        }.distinct()
    }

    private fun wellKnownAuthorizationServerUrls(issuer: String): List<String> {
        val url = issuer.toHttpUrlOrNull() ?: return emptyList()
        val origin = "${url.scheme}://${url.host}${portSuffix(url)}"
        val path = url.encodedPath.trimEnd('/')
        return buildList {
            if (path.isNotEmpty() && path != "/") {
                add("$origin/.well-known/oauth-authorization-server$path")
                add("$origin/.well-known/openid-configuration$path")
                add("$origin$path/.well-known/openid-configuration")
            }
            add("$origin/.well-known/oauth-authorization-server")
            add("$origin/.well-known/openid-configuration")
        }.distinct()
    }

    private fun portSuffix(url: HttpUrl): String {
        val defaultPort = HttpUrl.defaultPort(url.scheme)
        return if (url.port == defaultPort) "" else ":${url.port}"
    }

    private suspend inline fun <reified T> getJson(url: String, serverUrl: String?): T {
        val text = executeGetWithRedirects(
            rawUrl = url,
            serverUrl = serverUrl,
            acceptHeader = "application/json",
        ).use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} for ${response.request.url}: ${body.take(300)}")
            }
            body
        }
        return json.decodeFromString(text)
    }

    private suspend fun executeGetWithRedirects(
        rawUrl: String,
        serverUrl: String?,
        acceptHeader: String,
    ): Response {
        var currentTarget = validateMcpOAuthUrl(rawUrl, serverUrl)
        repeat(MAX_REDIRECTS + 1) { hop ->
            val request = Request.Builder()
                .url(currentTarget.url)
                .header("Accept", acceptHeader)
                .get()
                .build()
            val client = if (currentTarget.isLoopback) loopbackHttpClient else httpClient
            val response = executeRaw(client, request)
            if (response.code in REDIRECT_STATUS_CODES) {
                val location = response.header("Location")
                response.close()
                if (hop >= MAX_REDIRECTS) {
                    throw IOException("MCP OAuth 发现重定向次数过多")
                }
                val resolved = location?.let { currentTarget.url.resolve(it) }
                    ?: throw IOException("无效的 MCP OAuth 重定向目标")
                currentTarget = validateMcpOAuthUrl(resolved.toString(), serverUrl)
            } else {
                return response
            }
        }
        throw IOException("MCP OAuth 发现重定向次数过多")
    }

    private suspend fun executeRaw(client: OkHttpClient, request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) continuation.resume(response) else response.close()
                }
            })
        }

    private fun logInfo(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: RuntimeException) {
            // JVM 单元测试环境下 android.util.Log 未 mock
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private val RESOURCE_METADATA_REGEX = Regex("resource_metadata=\"([^\"]+)\"")

        /** 服务器 origin，用于未提供受保护资源元数据时作为授权服务器 issuer。 */
        fun serverOrigin(serverUrl: String): String? {
            val url = serverUrl.toHttpUrlOrNull() ?: return null
            val defaultPort = HttpUrl.defaultPort(url.scheme)
            val port = if (url.port == defaultPort) "" else ":${url.port}"
            return "${url.scheme}://${url.host}$port"
        }

        /** RFC 8707 与 MCP 规范使用的 canonical resource URI。 */
        fun canonicalResource(serverUrl: String): String {
            val url = serverUrl.toHttpUrlOrNull() ?: return serverUrl
            val canonical = url.newBuilder().fragment(null).build().toString()
            // 根路径不带尾部斜杠（如 https://mcp.mongodb.com），与资源服务器声明的 resource 保持一致
            return if (url.encodedPath == "/" && url.query == null) canonical.removeSuffix("/") else canonical
        }
    }
}
