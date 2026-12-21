package me.rerere.rikkahub.enhancement.distribution

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.UpdateDownload
import me.rerere.rikkahub.utils.UpdateDownloadState
import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.isAllowedDownloadUrl
import me.rerere.rikkahub.utils.parseGitHubRelease
import me.rerere.rikkahub.utils.sanitizeUpdateApkFileName
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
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
    fun sanitizesApkFileNameAndValidatesDownloadUrls() {
        assertEquals("evil.apk", sanitizeUpdateApkFileName("../../dir/evil.apk"))
        assertEquals("update_1.apk", sanitizeUpdateApkFileName("update 1"))
        assertTrue(isAllowedDownloadUrl("https://github.com/Yueby/rikkahub/releases/download/v3.4.0-ex.1/app.apk"))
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
            )

            checker.startDownloadInto(tempDir, download, allowInsecureLoopback = true).join()
            val ready = checker.downloadState.value as? UpdateDownloadState.ReadyToInstall
            assertTrue("Expected ReadyToInstall but was ${checker.downloadState.value}", ready != null)
            val savedFile = File(ready!!.filePath)
            assertTrue(savedFile.exists())
            assertEquals(fakeApkBytes.size.toLong(), savedFile.length())
            assertFalse("Stale APK should be removed", staleFile.exists())
            assertFalse(File(tempDir, "${download.name}.part").exists())
            assertEquals(1, requestCount.get())

            // Re-running without forceRedownload reuses verified cached APK without hitting network
            checker.startDownloadInto(tempDir, download, allowInsecureLoopback = true).join()
            assertEquals(1, requestCount.get())
            assertTrue(checker.downloadState.value is UpdateDownloadState.ReadyToInstall)

            // Invalid HTML payload must fail APK header validation and leave no .part file
            val badDownload = download.copy(
                name = "bad.apk",
                url = "http://127.0.0.1:$port/html.apk",
                sizeBytes = -1L,
            )
            checker.startDownloadInto(tempDir, badDownload, forceRedownload = true, allowInsecureLoopback = true).join()
            val failed = checker.downloadState.value as? UpdateDownloadState.Failed
            assertTrue("Expected Failed but was ${checker.downloadState.value}", failed != null)
            assertTrue(failed!!.message.contains("APK"))
            assertFalse(File(tempDir, "bad.apk.part").exists())

            // Non-HTTPS URL rejected when loopback bypass is disabled
            checker.startDownloadInto(tempDir, download, forceRedownload = true, allowInsecureLoopback = false).join()
            assertTrue(checker.downloadState.value is UpdateDownloadState.Failed)
        } finally {
            server.stop(0)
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
