package me.rerere.rikkahub.enhancement.cards

import me.rerere.rikkahub.BuildConfig
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.Response
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException

private const val MAX_CARD_RESOURCE_REDIRECTS = 3
private val cardResourceRedirectCodes = setOf(301, 302, 303, 307, 308)
private val directCardResourceMimeTypes = setOf("text/css", "application/font-woff", "application/vnd.ms-fontobject")
private val nonPublicCardImageSuffixes = setOf("alt", "corp", "example", "home", "invalid", "lan", "onion", "test")

internal fun fetchCardStaticResource(
    initialUrl: HttpUrl,
    allowFakeIp: Boolean = false,
    execute: (Request) -> Response,
): Response? {
    var url = initialUrl
    val visited = mutableSetOf<String>()
    repeat(MAX_CARD_RESOURCE_REDIRECTS + 1) { redirects ->
        val target = url.toString().substringBefore('#')
        if (!CardDocumentBuilder.isAllowedExternalResourceUrl(target)) return null
        if (allowFakeIp && !isAllowedFakeIpImageTarget(url)) return null
        if (!visited.add(target)) return null

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RikkaHub-Ex/${BuildConfig.VERSION_NAME} (https://github.com/Yueby/rikkahub)")
            .build()
        val response = execute(request)
        if (response.code !in cardResourceRedirectCodes) {
            if (response.isSuccessful &&
                allowsCardResourceType(response.body.contentType(), allowFakeIp || redirects > 0)) {
                return response
            }
            response.close()
            return null
        }

        url = response.use {
            if (redirects == MAX_CARD_RESOURCE_REDIRECTS) return null
            val location = it.header("Location") ?: return null
            url.resolveCardResourceRedirect(location) ?: return null
        }
    }
    return null
}

internal fun areCardResourceAddressesAllowed(addresses: List<InetAddress>, allowFakeIp: Boolean): Boolean {
    if (addresses.isEmpty()) return false
    if (addresses.all(CardDocumentBuilder::isPublicAddress)) return true
    return allowFakeIp && addresses.all { address ->
        val bytes = address.address
        bytes.size == 4 && (bytes[0].toInt() and 255) == 198 && bytes[1].toInt() in 18..19
    }
}

private fun isAllowedFakeIpImageTarget(url: HttpUrl): Boolean {
    val host = url.host.trimEnd('.')
    return url.port == 443 && ':' !in host && !host.all { it == '.' || it.isDigit() } &&
        host.substringAfterLast('.') !in nonPublicCardImageSuffixes &&
        host != "home.arpa" && !host.endsWith(".home.arpa")
}

private fun HttpUrl.resolveCardResourceRedirect(location: String): HttpUrl? {
    val reference = try {
        URI(location)
    } catch (_: URISyntaxException) {
        return null
    }
    // Validate absolute targets before OkHttp normalizes their host or strips empty user info.
    val absoluteTarget = when {
        reference.isAbsolute -> location
        location.startsWith("//") -> "https:$location"
        else -> null
    }
    if (absoluteTarget != null && !CardDocumentBuilder.isAllowedExternalResourceUrl(absoluteTarget)) return null
    return resolve(location)
}

private fun allowsCardResourceType(type: MediaType?, imageOnly: Boolean): Boolean {
    if (type == null) return false
    if (type.type == "image") return true
    return !imageOnly && (type.type == "font" || "${type.type}/${type.subtype}" in directCardResourceMimeTypes)
}
