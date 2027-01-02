package me.rerere.rikkahub.enhancement.cards

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class CardStaticResourceFetcherTest {
    private val initialUrl = "https://example.org/cards/avatar".toHttpUrl()

    @Test
    fun followsRelativeAndCrossHostRedirectsWithFreshGetRequests() {
        val relative = Reply(302, "../images/avatar")
        val crossHost = Reply(307, "https://cdn.example.org/files/avatar")
        val networkPath = Reply(308, "//images.example.org/avatar")
        val image = Reply(200, mime = "image/png")
        val requestedUrls = mutableListOf<String>()

        val result = fetchCardStaticResource(initialUrl) { request ->
            requestedUrls += request.url.toString()
            assertEquals("GET", request.method)
            assertTrue(request.header("User-Agent").orEmpty().startsWith("RikkaHub-Ex/"))
            assertTrue(request.header("User-Agent").orEmpty().contains("https://github.com/Yueby/rikkahub"))
            for (header in listOf("Authorization", "Proxy-Authorization", "Cookie", "Referer")) {
                assertNull(request.header(header))
            }
            when (requestedUrls.size) {
                1 -> relative.response(request)
                2 -> {
                    assertTrue(relative.closed)
                    crossHost.response(request)
                }
                3 -> {
                    assertTrue(crossHost.closed)
                    networkPath.response(request)
                }
                else -> {
                    assertTrue(networkPath.closed)
                    image.response(request)
                }
            }
        }

        assertEquals(
            listOf(
                initialUrl.toString(),
                "https://example.org/images/avatar",
                "https://cdn.example.org/files/avatar",
                "https://images.example.org/avatar",
            ),
            requestedUrls,
        )
        assertEquals("image/png", result?.body?.contentType().toString())
        assertFalse(image.closed)
        result?.close()
        assertTrue(image.closed)
    }

    @Test
    fun blocksDowngradesPrivateTargetsAndCredentialsBeforeRequestingThem() {
        val blockedLocations = listOf(
            "http://cdn.example.org/avatar",
            "https://127.0.0.1/avatar",
            "//[fd12::1]/avatar",
            "https://cdn.internal/avatar",
            "https://user:secret@cdn.example.org/avatar",
            "https://@cdn.example.org/avatar",
            "https://[invalid/avatar",
        )
        for (location in blockedLocations) {
            val redirect = Reply(302, location)
            assertNull(location, fetchCardStaticResource(initialUrl) { request ->
                assertEquals(initialUrl, request.url)
                redirect.response(request)
            })
            assertTrue(location, redirect.closed)
        }
    }

    @Test
    fun detectsLoopsEvenWhenAFragmentChanges() {
        val first = Reply(301, "other")
        val second = Reply(308, "/cards/avatar#another-fragment")
        val replies = ArrayDeque(listOf(first, second))

        assertNull(fetchCardStaticResource(initialUrl) { replies.removeFirst().response(it) })

        assertTrue(replies.isEmpty())
        assertTrue(first.closed)
        assertTrue(second.closed)
    }

    @Test
    fun stopsAfterThreeRedirects() {
        val redirects = (1..4).map { Reply(303, "/avatar-$it") }
        val replies = ArrayDeque(redirects)

        assertNull(fetchCardStaticResource(initialUrl) { replies.removeFirst().response(it) })

        assertTrue(replies.isEmpty())
        assertTrue(redirects.all { it.closed })
    }

    @Test
    fun rejectsRedirectsWithoutALocationAndOtherThreeHundredResponses() {
        for (reply in listOf(Reply(302), Reply(304, "/avatar"), Reply(305, "/avatar"))) {
            assertNull(fetchCardStaticResource(initialUrl) { request ->
                assertEquals(initialUrl, request.url)
                reply.response(request)
            })
            assertTrue(reply.closed)
        }
    }

    @Test
    fun rejectsEverythingExceptSuccessfulImageResponsesAfterARedirect() {
        val rejectedReplies = listOf(
            Reply(200, mime = "text/css"),
            Reply(200, mime = "font/woff2"),
            Reply(200, mime = "text/html"),
            Reply(200),
            Reply(404, mime = "image/png"),
        )
        for (reply in rejectedReplies) {
            val replies = ArrayDeque(listOf(Reply(302, "/image.png"), reply))
            assertNull(fetchCardStaticResource(initialUrl) { replies.removeFirst().response(it) })
            assertTrue(replies.isEmpty())
            assertTrue(reply.closed)
        }
    }

    @Test
    fun preservesDirectResourceMimeAllowlist() {
        val allowedTypes = listOf(
            "image/svg+xml",
            "text/css",
            "font/woff2",
            "application/font-woff",
            "application/vnd.ms-fontobject",
        )
        for (mime in allowedTypes) {
            val reply = Reply(200, mime = mime)
            val result = fetchCardStaticResource(initialUrl) { reply.response(it) }
            assertNotNull(mime, result)
            result?.close()
            assertTrue(mime, reply.closed)
        }

        val html = Reply(200, mime = "text/html")
        assertNull(fetchCardStaticResource(initialUrl) { html.response(it) })
        assertTrue(html.closed)
    }

    @Test
    fun allowsOnlyEntirelyPublicOrEntirelyFakeIpDnsAnswers() {
        val publicAddresses = listOf("1.1.1.1", "2606:4700:4700::1111").map(InetAddress::getByName)
        val fakeAddresses = listOf("198.18.0.0", "198.19.255.255").map(InetAddress::getByName)
        val privateAddress = InetAddress.getByName("192.168.1.1")

        assertTrue(areCardResourceAddressesAllowed(publicAddresses, allowFakeIp = false))
        assertTrue(areCardResourceAddressesAllowed(publicAddresses, allowFakeIp = true))
        assertFalse(areCardResourceAddressesAllowed(fakeAddresses, allowFakeIp = false))
        assertTrue(areCardResourceAddressesAllowed(fakeAddresses, allowFakeIp = true))
        assertFalse(areCardResourceAddressesAllowed(fakeAddresses + publicAddresses, allowFakeIp = true))
        assertFalse(areCardResourceAddressesAllowed(fakeAddresses + privateAddress, allowFakeIp = true))
        assertFalse(areCardResourceAddressesAllowed(publicAddresses + privateAddress, allowFakeIp = true))
        for (target in listOf("127.0.0.1", "169.254.1.2", "::1", "fe80::1")) {
            assertFalse(
                areCardResourceAddressesAllowed(fakeAddresses + InetAddress.getByName(target), allowFakeIp = true)
            )
        }
        assertFalse(areCardResourceAddressesAllowed(emptyList(), allowFakeIp = true))
    }

    @Test
    fun fakeIpImageFetchRequiresHttpsPort443AndDomainAtEveryHop() {
        val blockedTargets = listOf(
            "http://cdn.example.org/avatar",
            "https://cdn.example.org:8443/avatar",
            "https://1.1.1.1/avatar",
            "https://[2606:4700:4700::1111]/avatar",
            "https://198.18.1.1/avatar",
            "https://cdn.internal/avatar",
            "https://cdn.home.arpa/avatar",
        )
        for (target in blockedTargets) {
            assertNull(target, fetchCardStaticResource(target.toHttpUrl(), allowFakeIp = true) {
                error("Unexpected request to $target")
            })

            val redirect = Reply(302, target)
            assertNull(target, fetchCardStaticResource(initialUrl, allowFakeIp = true) { request ->
                assertEquals(initialUrl, request.url)
                redirect.response(request)
            })
            assertTrue(target, redirect.closed)
        }
    }

    @Test
    fun fakeIpImageFetchAcceptsCrossHostImagesAndRejectsDirectNonImageResponses() {
        val destination = "https://cdn.example.org/avatar"
        val redirect = Reply(302, "https://cdn.example.org:443/avatar")
        val image = Reply(200, mime = "image/png")
        val result = fetchCardStaticResource(initialUrl, allowFakeIp = true) { request ->
            if (request.url == initialUrl) {
                redirect.response(request)
            } else {
                assertTrue(redirect.closed)
                assertEquals(destination, request.url.toString())
                image.response(request)
            }
        }
        assertEquals("image/png", result?.body?.contentType().toString())
        result?.close()
        assertTrue(image.closed)

        for (mime in listOf("text/css", "font/woff2", "text/html")) {
            val reply = Reply(200, mime = mime)
            assertNull(mime, fetchCardStaticResource(initialUrl, allowFakeIp = true) { reply.response(it) })
            assertTrue(mime, reply.closed)
        }
    }

    private class Reply(code: Int, location: String? = null, mime: String? = null) {
        var closed = false
            private set

        private val response = Response.Builder()
            .code(code)
            .protocol(Protocol.HTTP_1_1)
            .message("Test response")
            .apply { if (location != null) header("Location", location) }
            .body(object : ResponseBody() {
                private val source = object : ForwardingSource(Buffer()) {
                    override fun close() {
                        closed = true
                        super.close()
                    }
                }.buffer()

                override fun contentType() = mime?.toMediaType()
                override fun contentLength() = 0L
                override fun source() = source
            })

        fun response(request: Request): Response = response.request(request).build()
    }
}
