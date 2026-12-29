package me.rerere.rikkahub.data.ai.mcp

import me.rerere.rikkahub.enhancement.cards.CardDocumentBuilder
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")

private data class LoopbackOrigin(
    val scheme: String,
    val host: String,
    val port: Int,
)

internal data class ValidatedMcpOAuthUrl(
    val url: HttpUrl,
    val isLoopback: Boolean,
)

/**
 * 校验 MCP OAuth 发现与端点 URL。
 *
 * 默认仅允许公网 HTTPS URL（基于 [CardDocumentBuilder.isAllowedExternalResourceUrl]）；
 * 仅当用户配置的 [serverUrl] 本身指向本地回环来源时，才额外允许同一回环来源（同协议同主机同端口）的 HTTP/HTTPS URL。
 */
internal fun validateMcpOAuthUrl(
    rawUrl: String,
    serverUrl: String? = null,
): ValidatedMcpOAuthUrl {
    val trimmed = rawUrl.trim()
    val parsed = trimmed.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("MCP OAuth 地址格式有误，请检查服务地址。")

    if (CardDocumentBuilder.isAllowedExternalResourceUrl(trimmed) &&
        CardDocumentBuilder.isAllowedExternalResourceUrl(parsed.toString())
    ) {
        return ValidatedMcpOAuthUrl(url = parsed, isLoopback = false)
    }

    if (serverUrl != null) {
        val allowedOrigin = parseLoopbackOrigin(serverUrl)
        val rawOrigin = parseLoopbackOrigin(trimmed)
        val parsedOrigin = parseLoopbackOrigin(parsed.toString())
        if (allowedOrigin != null && rawOrigin != null && parsedOrigin == rawOrigin && allowedOrigin == rawOrigin) {
            return ValidatedMcpOAuthUrl(url = parsed, isLoopback = true)
        }
    }

    throw IllegalArgumentException(
        "MCP OAuth 需要公网 HTTPS 地址。仅本机回环服务可以使用相同协议、主机和端口的本地地址。",
    )
}

internal fun isAllowedMcpOAuthUrl(
    rawUrl: String,
    serverUrl: String? = null,
): Boolean = runCatching { validateMcpOAuthUrl(rawUrl, serverUrl) }.isSuccess

private fun parseLoopbackOrigin(rawUrl: String): LoopbackOrigin? {
    val trimmed = rawUrl.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null) return null
    val parsed = trimmed.toHttpUrlOrNull() ?: return null
    if (parsed.scheme != "http" && parsed.scheme != "https") return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    val host = parsed.host.lowercase(Locale.ROOT)
    if (host !in LOOPBACK_HOSTS) return null
    return LoopbackOrigin(scheme = parsed.scheme, host = host, port = parsed.port)
}

/** 构建用于公网 MCP OAuth 请求的防 SSRF [OkHttpClient]：禁用自动重定向并校验请求 URL 与解析出的公网 IP。 */
internal fun buildMcpOAuthPublicOkHttpClient(
    baseClient: OkHttpClient = OkHttpClient(),
    dnsLookup: Dns = Dns.SYSTEM,
): OkHttpClient = baseClient.newBuilder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        if (!CardDocumentBuilder.isAllowedExternalResourceUrl(request.url.toString())) {
            throw IOException("MCP OAuth 请求必须使用公网 HTTPS 地址。")
        }
        chain.proceed(request)
    }
    .dns { host ->
        dnsLookup.lookup(host).also { addresses ->
            if (addresses.isEmpty() || addresses.any { !CardDocumentBuilder.isPublicAddress(it) }) {
                throw UnknownHostException("MCP OAuth 地址必须指向公网地址: $host")
            }
        }
    }
    .build()

/** 构建用于同源本地回环 MCP OAuth 请求的 [OkHttpClient]：禁用自动重定向并限制请求与解析结果为回环地址。 */
internal fun buildMcpOAuthLoopbackOkHttpClient(
    baseClient: OkHttpClient = OkHttpClient(),
    dnsLookup: Dns = Dns.SYSTEM,
): OkHttpClient = baseClient.newBuilder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        if (parseLoopbackOrigin(request.url.toString()) == null) {
            throw IOException("本地 MCP OAuth 请求必须指向回环地址。")
        }
        chain.proceed(request)
    }
    .dns { host ->
        dnsLookup.lookup(host).also { addresses ->
            if (addresses.isEmpty() || addresses.any { !it.isLoopbackAddress }) {
                throw UnknownHostException("本地 MCP OAuth 地址必须解析为回环地址: $host")
            }
        }
    }
    .build()
