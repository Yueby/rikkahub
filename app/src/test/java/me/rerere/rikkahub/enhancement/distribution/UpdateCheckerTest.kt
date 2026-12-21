package me.rerere.rikkahub.enhancement.distribution

import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.parseGitHubRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
