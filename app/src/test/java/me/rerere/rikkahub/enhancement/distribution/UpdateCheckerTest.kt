package me.rerere.rikkahub.enhancement.distribution

import com.sun.net.httpserver.HttpServer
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
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class UpdateCheckerTest {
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
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun manualUpdateCheckReturnsReleaseWithoutPublishingStartupPrompt() = runBlocking {
        val startupRequest = CountDownLatch(1)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            val startup = requests.incrementAndGet() == 1
            if (startup) startupRequest.countDown()
            okhttp3.Response.Builder()
                .request(it.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (startup) 404 else 200)
                .message("test")
                .body(releaseJson.replace("v3.4.0-ex.2", "v9999.0.0").toResponseBody())
                .build()
        }.build()
        Dispatchers.setMain(Dispatchers.Default)
        val scope = AppScope()
        val checker = UpdateChecker(client, scope)
        val subscription = launch { checker.updateState.collect {} }
        try {
            assertTrue(withContext(Dispatchers.IO) { startupRequest.await(10, TimeUnit.SECONDS) })
            assertTrue(checker.checkNow() is ManualUpdateCheckResult.UpdateAvailable)
            assertNull(withTimeoutOrNull(500) { checker.updateState.first { it != UiState.Loading } })
        } finally {
            subscription.cancel()
            scope.cancel()
            Dispatchers.resetMain()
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
    fun downloadsVerifiesCachesAndCleansUpInAppApk() = runBlocking {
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
            val checker = UpdateChecker(OkHttpClient(), AppScope())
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
    fun validatesEveryRedirectAndCapsHops() = runBlocking {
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
        val checker = UpdateChecker(client, AppScope())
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
    fun cancelledRunCannotDeleteReplacementPartOrPublishOverIt() = runBlocking {
        val apk = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val client = OkHttpClient.Builder().addInterceptor {
            okhttp3.Response.Builder()
                .request(it.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(apk.toResponseBody()).build()
        }.build()
        val checker = UpdateChecker(client, AppScope())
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
