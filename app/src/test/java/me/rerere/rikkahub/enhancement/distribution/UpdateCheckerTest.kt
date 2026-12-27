package me.rerere.rikkahub.enhancement.distribution

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.utils.ManualUpdateCheckResult
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.UpdateDownload
import me.rerere.rikkahub.utils.UpdateDownloadState
import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.isAllowedDownloadUrl
import me.rerere.rikkahub.utils.parseGitHubRelease
import me.rerere.rikkahub.utils.sanitizeUpdateApkFileName
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UpdateCheckerTest {
    private lateinit var scope: AppScope

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        scope = AppScope()
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun githubOnly(block: suspend CoroutineScope.() -> Unit) {
        assumeFalse("In-app updates are disabled on Play", BuildConfig.IS_PLAY_STORE)
        runBlocking(block = block)
    }

    @Test
    fun parsesPublishedReleaseAndRanksApksByDeviceAbi() {
        val arm64 = "RikkaHub-Ex-3.4.0-ex.2-arm64-v8a.apk"
        val x86 = "RikkaHub-Ex-3.4.0-ex.2-x86_64.apk"
        val universal = "RikkaHub-Ex-3.4.0-ex.2-universal.apk"
        val update = checkNotNull(parseGitHubRelease(releaseJson, listOf("arm64-v8a")))

        assertEquals("3.4.0-ex.2", update.version)
        assertEquals("2026-12-21T12:00:00Z", update.publishedAt)
        assertEquals("Update notes", update.changelog)
        assertEquals(listOf(arm64, universal, x86), update.downloads.map { it.name })
        assertTrue(update.downloads.first().url.endsWith("/$arm64"))
        assertEquals("v3.4.0-ex.2", update.downloads.first().releaseTag)
        assertEquals("42.5 MB", update.downloads.first().size)
        assertEquals(44564480L, update.downloads.first().sizeBytes)
        assertNull(update.downloads.first().digest)

        val exTag = releaseJson.replace("v3.4.0-ex.2", "ex-3.4.0-ex.2")
        val x86Update = checkNotNull(parseGitHubRelease(exTag, listOf("x86_64")))
        assertEquals(update.version, x86Update.version)
        assertEquals(listOf(x86, universal, arm64), x86Update.downloads.map { it.name })
    }

    @Test
    fun skipsDraftsAndPrereleases() {
        assertNull(parseGitHubRelease(releaseJson.replace("\"draft\": false", "\"draft\": true"), emptyList()))
        assertNull(
            parseGitHubRelease(releaseJson.replace("\"prerelease\": false", "\"prerelease\": true"), emptyList())
        )
    }

    @Test
    fun comparesExVersionsInReleaseOrder() {
        assertTrue(Version("3.4.0-ex.2") > Version("3.4.0-ex.1"))
        assertTrue(Version("3.4.1-ex.1") > Version("3.4.0-ex.2"))
    }

    @Test
    fun manualUpdateCheckReturnsReleaseWithoutPublishingStartupPrompt() = runBlocking {
        val startupRequest = CountDownLatch(1)
        val requests = CopyOnWriteArrayList<String>()
        val assetUrl = "https://release-assets.githubusercontent.com/update.json"
        val client = OkHttpClient.Builder().addInterceptor {
            requests += "${it.request().method} ${it.request().url}"
            val reply = when (requests.size) {
                1 -> Reply(503).also { startupRequest.countDown() }
                2 -> Reply(302, location = assetUrl)
                else -> Reply(200, manifest)
            }
            Response.Builder()
                .request(it.request())
                .protocol(Protocol.HTTP_1_1)
                .code(reply.code)
                .message("test")
                .apply { reply.location?.let { header("Location", it) } }
                .body(reply.body.toResponseBody())
                .build()
        }.build()
        val checker = UpdateChecker(client, scope)
        if (BuildConfig.IS_PLAY_STORE) {
            assertEquals(ManualUpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME, null), checker.checkNow())
            assertTrue(requests.isEmpty())
            return@runBlocking
        }
        val subscription = launch { checker.updateState.collect {} }
        try {
            assertTrue(withContext(Dispatchers.IO) { startupRequest.await(10, TimeUnit.SECONDS) })
            val result = checker.checkNow() as ManualUpdateCheckResult.UpdateAvailable
            assertEquals("9999.0.0-ex.1", result.info.version)
            assertEquals(listOf(digest, digest), result.info.downloads.map { it.digest })
            assertNull(withTimeoutOrNull(500) { checker.updateState.first { it != UiState.Loading } })
            assertEquals(listOf(manifestRequest, manifestRequest, "GET $assetUrl"), requests)
        } finally {
            subscription.cancel()
        }
    }

    private data class Reply(val code: Int, val body: String = "", val location: String? = null)

    private suspend fun checkWithResponses(vararg replies: Reply): ManualUpdateCheckResult {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val reply = replies.getOrNull(requests.size) ?: Reply(500)
            requests += "${request.method} ${request.url}"
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(reply.code)
                .message("test")
                .apply { reply.location?.let { header("Location", it) } }
                .body(reply.body.toResponseBody())
                .build()
        }.build()
        val result = UpdateChecker(client, scope).checkNow()
        val expected = if (replies.first().code == 404) {
            listOf(manifestRequest, "HEAD $repo/releases/latest")
        } else {
            listOf(manifestRequest)
        }
        assertEquals(expected, requests)
        return result
    }

    @Test
    fun invalidManifestOrHttpFailureCannotReportUpToDateOrFallBack() = githubOnly {
        val old = manifest.replace("9999.0.0-ex.1", "1.0.0-ex.1")
        assertTrue(checkWithResponses(Reply(200, old)) is ManualUpdateCheckResult.UpToDate)
        val invalidManifests = listOf(
            "{}",
            old.replace("1.0.0-ex.1", "1.0.0"),
            old.replace("2026-12-21T12:00:00Z", ""),
            old.replace("\"draft\": false", "\"draft\": true"),
            old.replace("\"prerelease\": false", "\"prerelease\": true"),
            old.replace("universal", "arm64-v8a"),
            old.replace("arm64-v8a", "x86_64"),
            old.replaceFirst("\"size\": 42", "\"size\": 0"),
            old.replaceFirst("Yueby/rikkahub", "other/rikkahub"),
            old.replaceFirst("download/v1.0.0-ex.1", "download/v1.0.0-ex.2"),
            old.replaceFirst("\"digest\"", "\"other\""),
            old.replaceFirst(digest, digest.uppercase()),
            old.replaceFirst(digest, digest.dropLast(1)),
        )
        for (body in invalidManifests) {
            assertTrue(body, checkWithResponses(Reply(200, body)) is ManualUpdateCheckResult.Failed)
        }
        assertTrue(checkWithResponses(Reply(403)) is ManualUpdateCheckResult.Failed)
        val rest = Reply(302, location = "https://api.github.com/repos/Yueby/rikkahub/releases/latest")
        assertTrue(checkWithResponses(rest) is ManualUpdateCheckResult.Failed)
    }

    @Test
    fun missingManifestOnlyConfirmsSameOrOlderExReleaseInThisRepository() = githubOnly {
        val tagUrl = "$repo/releases/tag/v"
        val current = BuildConfig.VERSION_NAME
        for (version in listOf(current, "1.0.0-ex.1")) {
            val result = checkWithResponses(Reply(404), Reply(302, location = "$tagUrl$version"))
            assertEquals(ManualUpdateCheckResult.UpToDate(current, version), result)
        }
        val old = "${tagUrl}1.0.0-ex.1"
        val invalidRedirects = listOf(
            Reply(200, location = old),
            Reply(301, location = old),
            Reply(404),
            Reply(302),
            Reply(302, location = "${tagUrl}9999.0.0-ex.1"),
            Reply(302, location = "${tagUrl}999999999999999.0.0-ex.1"),
            Reply(302, location = "${tagUrl}1.0.0"),
            Reply(302, location = "$old/extra"),
            Reply(302, location = old.replace("https:", "http:")),
            Reply(302, location = old.replace("github.com", "github.com.example.org")),
            Reply(302, location = old.replace("Yueby", "other")),
        )
        for (reply in invalidRedirects) {
            assertTrue(reply.toString(), checkWithResponses(Reply(404), reply) is ManualUpdateCheckResult.Failed)
        }
    }

    @Test
    fun verifiesDigestBeforeAcceptingDownloadsOrReusingCachedApks() = githubOnly {
        val apk = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            Response.Builder()
                .request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(apk.toResponseBody()).build()
        }.build()
        val checker = UpdateChecker(client, scope)
        val dir = Files.createTempDirectory("update-digest-test").toFile()
        val download = UpdateDownload(
            name = "app.apk",
            url = "$repo/releases/download/v1.0.0-ex.1/app.apk",
            size = "5 B",
            sizeBytes = apk.size.toLong(),
            digest = "sha256:${MessageDigest.getInstance("SHA-256").digest(apk).toHexString()}",
        )
        try {
            checker.startDownloadInto(dir, download.copy(digest = digest)) { true }.join()
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)
            assertTrue(dir.listFiles()!!.isEmpty())

            checker.startDownloadInto(dir, download) { true }.join()
            val ready = checker.downloadState.value as UpdateDownloadState.ReadyToInstall
            val file = File(ready.filePath)
            checker.startDownloadInto(dir, download) { true }.join()
            assertTrue((checker.downloadState.value as UpdateDownloadState.ReadyToInstall).fromCache)
            assertEquals(2, requests.get())

            file.writeBytes(apk.copyOf().apply { this[lastIndex] = 0 })
            checker.startDownloadInto(dir, download) { true }.join()
            assertFalse((checker.downloadState.value as UpdateDownloadState.ReadyToInstall).fromCache)
            assertEquals(3, requests.get())
            assertTrue(file.readBytes().contentEquals(apk))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sanitizesApkFileNameAndValidatesDownloadUrls() {
        assertEquals("evil.apk", sanitizeUpdateApkFileName("../../dir/evil.apk"))
        assertEquals("update_1.apk", sanitizeUpdateApkFileName("update 1"))
        assertTrue(isAllowedDownloadUrl("https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.1/app.apk"))
        assertTrue(isAllowedDownloadUrl("https://release-assets.githubusercontent.com/file"))
        assertTrue(isAllowedDownloadUrl("https://objects.githubusercontent.com/file"))
        assertFalse(isAllowedDownloadUrl("https://github.com.example.com/file"))
        assertFalse(isAllowedDownloadUrl("https://example.com/file"))
        assertFalse(isAllowedDownloadUrl("http://github.com/file"))
        assertFalse(isAllowedDownloadUrl("http://example.com/app.apk"))
        assertFalse(isAllowedDownloadUrl("file:///sdcard/app.apk"))
        assertTrue(isAllowedDownloadUrl("http://127.0.0.1:8080/app.apk", allowInsecureLoopback = true))
    }

    @Test
    fun downloadsVerifiesCachesAndCleansUpInAppApk() = githubOnly {
        val fakeApkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(4096) { (it % 251).toByte() }
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/good.apk") { exchange ->
            requestCount.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            exchange.sendResponseHeaders(200, fakeApkBytes.size.toLong())
            exchange.responseBody.use { it.write(fakeApkBytes) }
        }
        server.createContext("/html.apk") { exchange ->
            val html = "<html><body>Not an APK</body></html>".toByteArray()
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("rikkahub-update-test").toFile()
        try {
            val staleFile = File(tempDir, "old-version.apk").apply { writeBytes(fakeApkBytes) }
            val checker = UpdateChecker(OkHttpClient(), scope)
            val port = server.address.port
            val download = UpdateDownload(
                name = "RikkaHub-Ex-3.4.0-ex.2-arm64-v8a.apk",
                url = "http://127.0.0.1:$port/good.apk",
                size = "4.0 KB",
                sizeBytes = fakeApkBytes.size.toLong(),
                releaseTag = "v3.4.0-ex.2",
            )
            val verify: (File) -> Boolean = { it.readBytes().contentEquals(fakeApkBytes) }
            val openId = checker.currentReadyDownloadId()

            checker.startDownloadInto(tempDir, download, allowInsecureLoopback = true, validateArchive = verify).join()
            val ready = checker.downloadState.value as? UpdateDownloadState.ReadyToInstall
            assertTrue("Expected ReadyToInstall but was ${checker.downloadState.value}", ready != null)
            val savedFile = File(ready!!.filePath)
            assertTrue(savedFile.exists())
            assertEquals(fakeApkBytes.size.toLong(), savedFile.length())
            assertFalse("Stale APK should be removed", staleFile.exists())
            assertTrue(tempDir.listFiles()!!.none { it.extension == "part" })
            assertEquals(1, requestCount.get())
            val info = checkNotNull(parseGitHubRelease(releaseJson, emptyList())).copy(downloads = listOf(download))
            assertFalse(checker.claimAutoInstall(info, ready, ready.completionId))
            assertFalse(
                checker.claimAutoInstall(
                    info.copy(downloads = listOf(download.copy(releaseTag = "other"))),
                    ready,
                    openId
                )
            )
            assertFalse(
                checker.claimAutoInstall(
                    info.copy(downloads = listOf(download.copy(url = "https://github.com/other"))),
                    ready,
                    openId
                )
            )
            assertTrue(checker.claimAutoInstall(info, ready, openId))
            assertFalse(checker.claimAutoInstall(info, ready, openId))

            // Re-running without forceRedownload reuses verified cached APK without hitting network
            checker.startDownloadInto(tempDir, download, allowInsecureLoopback = true, validateArchive = verify).join()
            assertEquals(1, requestCount.get())
            val cached = checker.downloadState.value as UpdateDownloadState.ReadyToInstall
            assertTrue(cached.completionId > ready.completionId)
            assertFalse(checker.claimAutoInstall(info, cached, openId))

            checker.startDownloadInto(
                tempDir,
                download.copy(sizeBytes = download.sizeBytes + 1),
                allowInsecureLoopback = true,
                validateArchive = verify
            ).join()
            assertEquals(2, requestCount.get())
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)

            checker.startDownloadInto(tempDir, download, allowInsecureLoopback = true) { false }.join()
            assertEquals(3, requestCount.get())
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)
            assertTrue(tempDir.listFiles()!!.none { it.extension == "part" })

            // Invalid HTML payload must fail APK header validation and leave no .part file
            val badDownload = download.copy(
                name = "bad.apk",
                url = "http://127.0.0.1:$port/html.apk",
                sizeBytes = -1L,
            )
            checker.startDownloadInto(
                tempDir,
                badDownload,
                allowInsecureLoopback = true,
                validateArchive = verify
            ).join()
            val failed = checker.downloadState.value as? UpdateDownloadState.Failed
            assertTrue("Expected Failed but was ${checker.downloadState.value}", failed != null)
            assertTrue(failed!!.message.contains("APK"))
            assertTrue(tempDir.listFiles()!!.none { it.extension == "part" })

            // Non-HTTPS URL rejected when loopback bypass is disabled
            checker.startDownloadInto(tempDir, download, forceRedownload = true, validateArchive = verify).join()
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun validatesEveryRedirectAndCapsHops() = githubOnly {
        val urls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            urls += url.toString()
            val location = when (url.encodedPath) {
                "/allowed" -> "https://release-assets.githubusercontent.com/apk"
                "/external" -> "https://example.com/apk"
                "/downgrade" -> "http://github.com/apk"
                "/loop" -> "/loop"
                else -> null
            }
            okhttp3.Response.Builder()
                .request(request)
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (location == null) 200 else 302)
                .message("test")
                .apply { if (location != null) header("Location", location) }
                .body(byteArrayOf(0x50, 0x4B, 0x03, 0x04).toResponseBody())
                .build()
        }.build()
        val checker = UpdateChecker(client, scope)
        val tempDir = Files.createTempDirectory("update-redirect-test").toFile()
        try {
            for ((path, expectedRequests) in listOf("allowed" to 2, "external" to 1, "downgrade" to 1, "loop" to 6)) {
                urls.clear()
                val download = UpdateDownload("app.apk", "https://github.com/$path", "4 B", 4L)
                checker.startDownloadInto(tempDir, download) { true }.join()
                assertEquals(expectedRequests, urls.size)
                assertEquals(path == "allowed", checker.downloadState.value is UpdateDownloadState.ReadyToInstall)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cancelledRunCannotDeleteReplacementPartOrPublishOverIt() = githubOnly {
        val apk = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val client = OkHttpClient.Builder().addInterceptor {
            okhttp3.Response.Builder()
                .request(it.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(apk.toResponseBody()).build()
        }.build()
        val checker = UpdateChecker(client, scope)
        val tempDir = Files.createTempDirectory("update-retry-test").toFile()
        val oldStarted = CountDownLatch(1)
        val newStarted = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val releaseNew = CountDownLatch(1)
        val download = UpdateDownload("app.apk", "https://github.com/app.apk", "4 B", 4L)
        try {
            val first = checker.startDownloadInto(tempDir, download) {
                oldStarted.countDown()
                releaseOld.await(10, TimeUnit.SECONDS)
            }
            assertTrue(oldStarted.await(10, TimeUnit.SECONDS))
            checker.cancelDownload()
            val second = checker.startDownloadInto(tempDir, download) {
                newStarted.countDown()
                releaseNew.await(10, TimeUnit.SECONDS)
            }
            assertTrue(newStarted.await(10, TimeUnit.SECONDS))
            assertEquals(2, tempDir.listFiles()!!.count { it.extension == "part" })
            releaseOld.countDown()
            first.join()
            assertEquals(1, tempDir.listFiles()!!.count { it.extension == "part" })
            assertTrue(checker.downloadState.value is UpdateDownloadState.Downloading)
            releaseNew.countDown()
            second.join()
            val ready = checker.downloadState.value as UpdateDownloadState.ReadyToInstall
            assertTrue(File(ready.filePath).readBytes().contentEquals(apk))
            assertTrue(tempDir.listFiles()!!.none { it.extension == "part" })
        } finally {
            releaseOld.countDown()
            releaseNew.countDown()
            tempDir.deleteRecursively()
        }
    }

    private val repo = "https://github.com/Yueby/rikkahub"
    private val manifestRequest = "GET $repo/releases/latest/download/update.json"
    private val digest = "sha256:" + "a".repeat(64)
    private val manifest = """
        {
          "tag_name": "v9999.0.0-ex.1",
          "published_at": "2026-12-21T12:00:00Z",
          "body": "Update notes",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "RikkaHub-Ex-9999.0.0-ex.1-arm64-v8a.apk",
              "browser_download_url": "$repo/releases/download/v9999.0.0-ex.1/RikkaHub-Ex-9999.0.0-ex.1-arm64-v8a.apk",
              "size": 42,
              "digest": "$digest"
            },
            {
              "name": "RikkaHub-Ex-9999.0.0-ex.1-universal.apk",
              "browser_download_url": "$repo/releases/download/v9999.0.0-ex.1/RikkaHub-Ex-9999.0.0-ex.1-universal.apk",
              "size": 43,
              "digest": "$digest"
            }
          ]
        }
    """.trimIndent()

    private val releaseJson = """
        {
          "id": 1234,
          "tag_name": "v3.4.0-ex.2",
          "published_at": "2026-12-21T12:00:00Z",
          "body": "Update notes",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "mapping.zip",
              "browser_download_url": "https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.2/mapping.zip",
              "size": 12345
            },
            {
              "name": "RikkaHub-Ex-3.4.0-ex.2-x86_64.apk",
              "browser_download_url": "https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.2/RikkaHub-Ex-3.4.0-ex.2-x86_64.apk",
              "size": 45088768
            },
            {
              "name": "RikkaHub-Ex-3.4.0-ex.2-universal.apk",
              "browser_download_url": "https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.2/RikkaHub-Ex-3.4.0-ex.2-universal.apk",
              "size": 50331648
            },
            {
              "name": "RikkaHub-Ex-3.4.0-ex.2-arm64-v8a.apk",
              "browser_download_url": "https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.2/RikkaHub-Ex-3.4.0-ex.2-arm64-v8a.apk",
              "size": 44564480
            }
          ]
        }
    """.trimIndent()
}
