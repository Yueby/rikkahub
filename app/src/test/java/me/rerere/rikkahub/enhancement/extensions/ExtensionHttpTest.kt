package me.rerere.rikkahub.enhancement.extensions

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionHttpTest {
    private val permissions = ExtensionPermissions(allowedDomains = listOf("api.example.org", "cdn.example.org"))
    private val url = "https://api.example.org/start"

    @Test fun extractsRawAndJsonEscapedUrlsFromTrustedInput() {
        val observed = linkedSetOf<String>()
        collectExtensionImageUrls(
            """[avatar](https://cdn.example.org/a), {"url":"https:\/\/cdn.example.org\/b","other":"https://192.168.1.1/b"}""",
            observed,
        )
        assertEquals(listOf("https://cdn.example.org/a", "https://cdn.example.org/b"), observed.toList())
    }

    @Test fun validatesOptionalHeadersBeforeAnyRequest() {
        val headers = parseExtensionHttpHeaders("""{"Authorization":"Bearer secret","X-Trace":"trace"}""")
        assertEquals("Bearer secret", headers["authorization"])
        assertEquals("trace", headers["X-Trace"])
        for (bad in listOf(
            "[]", """{"A":42}""", """{"Bad Header":"x"}""", """{"a":"x\ny"}""", """{"a":"x\u0000y"}""",
            """{"HoSt":"x"}""", """{"Cookie":"x"}""", """{"Content-Length":"0"}""", """{"Proxy-Authorization":"x"}""",
            """{"Sec-Test":"x"}""", """{"a":"${"x".repeat(2049)}"}""",
            (1..17).joinToString(",", "{", "}") { """"X-$it":"v"""" },
        )) {
            assertTrue(bad.take(100), runCatching { parseExtensionHttpHeaders(bad) }.isFailure)
        }
    }

    @Test fun getRedirectsStripAuthenticationAcrossOrigins() {
        val requests = mutableListOf<Request>()
        val result = requestExtensionHttp(
            permissions,
            url,
            null,
            """{"Authorization":"Bearer secret","X-API-Key":"secret","Api-Key":"secret","X-Auth-Token":"secret","Accept":"image/png"}""",
            allowFakeIp = true,
        ) { request ->
            requests += request
            when (requests.size) {
                1 -> ExtensionHttpResponse.Redirect("/same")
                2 -> ExtensionHttpResponse.Redirect("//cdn.example.org/image")
                3 -> ExtensionHttpResponse.Redirect("https://api.example.org/return")
                else -> ExtensionHttpResponse.Body("avatar")
            }
        }
        assertEquals("avatar", result)
        assertEquals(listOf(
            url,
            "https://api.example.org/same",
            "https://cdn.example.org/image",
            "https://api.example.org/return"
        ), requests.map { it.url.toString() })
        for (request in requests) assertEquals("image/png", request.header("Accept"))
        for (header in listOf("Authorization", "X-API-Key", "Api-Key", "X-Auth-Token")) {
            assertTrue(requests.take(2).all { it.header(header) != null })
            requests.drop(2).forEach { assertNull(it.header(header)) }
        }
    }

    @Test fun sameHostDifferentPortKeepsOnlySafeHeaders() {
        val requests = mutableListOf<Request>()
        requestExtensionHttp(
            permissions,
            url,
            null,
            """{"Authorization":"Bearer fixture","X-Custom-Token":"fixture","Accept":"image/png"}""",
            allowFakeIp = false,
        ) { request ->
            requests += request
            if (requests.size == 1) {
                ExtensionHttpResponse.Redirect("https://api.example.org:8443/image")
            } else {
                ExtensionHttpResponse.Body("avatar")
            }
        }
        assertEquals(2, requests.size)
        assertEquals(8443, requests.last().url.port)
        assertEquals("Bearer fixture", requests.first().header("Authorization"))
        assertEquals("fixture", requests.first().header("X-Custom-Token"))
        assertNull(requests.last().header("Authorization"))
        assertNull(requests.last().header("X-Custom-Token"))
        assertEquals("image/png", requests.last().header("Accept"))
    }

    @Test fun rejectsUnsafeRedirectsLoopsAndPostRedirects() {
        for (location in listOf(
            "https://outside.example.org/image",
            "https://cdn.example.org:8443/image",
            "http://cdn.example.org/image",
            "https://@cdn.example.org/image",
            "//127.0.0.1/image",
            "#loop",
        )) {
            var requests = 0
            val result = runCatching {
                requestExtensionHttp(permissions, url, null, null, allowFakeIp = true) {
                    requests++
                    ExtensionHttpResponse.Redirect(location)
                }
            }
            assertTrue(location, result.isFailure)
            assertEquals(1, requests)
        }
        var requests = 0
        assertTrue(runCatching {
            requestExtensionHttp(permissions, url, null, null, allowFakeIp = false) {
                ExtensionHttpResponse.Redirect("/hop-${++requests}")
            }
        }.isFailure)
        assertEquals(4, requests)
        requests = 0
        assertTrue(runCatching {
            requestExtensionHttp(permissions, url, "{}", null, allowFakeIp = false) {
                assertEquals("POST", it.method)
                requests++
                ExtensionHttpResponse.Redirect("/another")
            }
        }.isFailure)
        assertEquals(1, requests)
    }

    @Test fun enforcesTheResponseCapAndNeverTreatsPostAsARedirect() {
        fun response(size: Int, method: String = "GET", code: Int = 200): Response {
            val request = Request.Builder().url(url).apply {
                if (method == "POST") post("{}".toRequestBody())
            }.build()
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("HTTP response")
                .header("Location", "/next")
                .body(ByteArray(size) { 'a'.code.toByte() }.toResponseBody())
                .build()
        }
        val cap = 256 * 1024
        assertEquals(cap, (readExtensionHttpResponse(response(cap)) as ExtensionHttpResponse.Body).text.length)
        assertTrue(runCatching { readExtensionHttpResponse(response(cap + 1)) }.isFailure)
        assertEquals(ExtensionHttpResponse.Redirect("/next"), readExtensionHttpResponse(response(0, code = 302)))
        assertTrue(runCatching { readExtensionHttpResponse(response(0, method = "POST", code = 302)) }.isFailure)
    }
}
