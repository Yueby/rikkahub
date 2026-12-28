package me.rerere.rikkahub.web

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.ktor.util.AttributeKey

val WebServerHostAttributeKey = AttributeKey<String>("WebServerHost")

fun startWebServer(
    port: Int = 8080,
    host: String = "127.0.0.1",
    allowedHosts: List<String> = emptyList(),
    module: suspend Application.() -> Unit
): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
    val normalizedAllowedHosts = allowedHosts
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
    val localAllowedOrigins = buildSet {
        if (port > 0) {
            add("http://127.0.0.1:$port")
            add("http://localhost:$port")
        }
        normalizedAllowedHosts.forEach { allowedHost ->
            add("http://$allowedHost")
            add("https://$allowedHost")
        }
    }

    return embeddedServer(CIO, port = port, host = host, module = {
        attributes.put(WebServerHostAttributeKey, host)
        install(Compression)
        install(
            createApplicationPlugin("StrictOriginGuard") {
                onCall { call ->
                    val origin = call.request.header(HttpHeaders.Origin)?.trim()?.lowercase()
                        ?: return@onCall
                    if (isAllowedOrigin(origin, call.request.header(HttpHeaders.Host), localAllowedOrigins)) {
                        return@onCall
                    }
                    call.respond(HttpStatusCode.Forbidden, "Cross-origin request forbidden")
                }
            }
        )
        install(CORS) {
            allowHeader(HttpHeaders.ContentType)
            allowHeader(HttpHeaders.Authorization)
            allowNonSimpleContentTypes = true
            allowMethod(HttpMethod.Options)
            allowMethod(HttpMethod.Delete)
            if (port > 0) {
                allowHost("127.0.0.1:$port", schemes = listOf("http"))
                allowHost("localhost:$port", schemes = listOf("http"))
            }
            normalizedAllowedHosts.forEach { allowedHost ->
                allowHost(allowedHost, schemes = listOf("http", "https"))
            }
        }
        install(SSE)
        install(DefaultHeaders)
        routing {
            staticResources("/", "static") {
                default("index.html")
                enableAutoHeadResponse()
                singlePageApplication()
            }
        }
        module()
    })
}

private fun isAllowedOrigin(
    origin: String,
    requestHostHeader: String?,
    explicitAllowedOrigins: Set<String>,
): Boolean {
    if (origin in explicitAllowedOrigins) return true
    val hostHeader = requestHostHeader?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    val parsed = runCatching { URLBuilder(origin).build() }.getOrNull() ?: return false
    val scheme = parsed.protocol.name.lowercase()
    if (scheme != "http" && scheme != "https") return false
    val originHost = parsed.host.lowercase()
    val defaultPort = if (scheme == "https") 443 else 80
    val originAuthority = if (parsed.specifiedPort == 0 || parsed.specifiedPort == defaultPort) {
        originHost
    } else {
        "$originHost:${parsed.specifiedPort}"
    }
    return originAuthority == hostHeader
}
