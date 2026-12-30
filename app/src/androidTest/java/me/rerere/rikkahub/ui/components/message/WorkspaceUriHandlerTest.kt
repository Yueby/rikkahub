package me.rerere.rikkahub.ui.components.message

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.system.Os
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.resolveWorkspaceImageUrl
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.context.isWorkspaceFileLink
import me.rerere.ui.toast.Toaster
import me.rerere.ui.toast.rememberToasterState
import me.rerere.workspace.WorkspaceStorageArea
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid
import androidx.compose.ui.graphics.Color as ComposeColor

/** 消息里指向工作区文件的链接点击后要能打开，打不开时要提示原因 (#2334) */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class WorkspaceUriHandlerTest {
    @get:Rule
    val compose = createComposeRule()

    private val repository: WorkspaceRepository = GlobalContext.get().get()
    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val started = CopyOnWriteArrayList<Intent>()
    private val openedUrls = CopyOnWriteArrayList<String>()
    private var viewerAvailable = true
    private lateinit var workspaceId: String

    @Before
    fun createWorkspace() = runBlocking {
        workspaceId = repository.create("link-test-${Uuid.random()}").id
        repository.writeText(workspaceId, "dir/报告 1.html", "<p>hello</p>", overwrite = true)
        Unit
    }

    @After
    fun deleteWorkspace() = runBlocking {
        repository.delete(workspaceId)
        Unit
    }

    @Test
    fun opensSandboxLink() {
        click("sandbox:/workspace/dir/%E6%8A%A5%E5%91%8A%201.html", workspaceId)
        assertOpenedReport()
    }

    @Test
    fun opensAbsolutePathWithSpaces() {
        click("</workspace/dir/报告 1.html>", workspaceId)
        assertOpenedReport()
    }

    @Test
    fun missingViewerOffersShareFromFloatingContext() {
        viewerAvailable = false
        click("</workspace/dir/报告 1.html>", workspaceId)
        compose.waitUntil(TIMEOUT) { started.isNotEmpty() }
        val chooser = started.single()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue(chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val share = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, share.action)
        assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals("<p>hello</p>", readContent(uri))
    }

    @Test
    fun sameNameExportsKeepTheirOriginalContents() {
        runBlocking {
            repository.writeText(workspaceId, "other/报告 1.html", "second", overwrite = true)
        }
        setMarkdown(
            "[first](</workspace/dir/报告 1.html>)\n\n[second](<sandbox:/workspace/other/报告 1.html>)",
            workspaceId,
        )
        compose.onNodeWithText("first").performClick()
        compose.waitUntil(TIMEOUT) { started.size == 1 }
        compose.onNodeWithText("second").performClick()
        compose.waitUntil(TIMEOUT) { started.size == 2 }
        val first = started[0].data!!
        val second = started[1].data!!
        assertNotEquals(first, second)
        assertEquals("<p>hello</p>", readContent(first))
        assertEquals("second", readContent(second))
    }

    @Test
    fun outsideAbsolutePathShowsErrorWithoutFallback() {
        click("/etc/passwd", workspaceId)
        compose.waitUntilAtLeastOneExists(hasText("/etc/passwd", substring = true), TIMEOUT)
        assertTrue(started.isEmpty())
        assertTrue(openedUrls.isEmpty())
    }

    @Test
    fun encodedTraversalShowsErrorWithoutFallback() {
        click("sandbox:/workspace/%2e%2e/outside.png", workspaceId)
        compose.waitUntilAtLeastOneExists(hasText("outside.png", substring = true), TIMEOUT)
        assertTrue(started.isEmpty())
        assertTrue(openedUrls.isEmpty())
    }

    @Test
    fun missingFileShowsReason() {
        click("sandbox:/workspace/missing.html", workspaceId)
        compose.waitUntilAtLeastOneExists(hasText("/workspace/missing.html", substring = true), TIMEOUT)
        assertEquals(0, started.size)
    }

    @Test
    fun sandboxLinkWithoutWorkspaceShowsReason() {
        click("sandbox:/workspace/dir/a.html", workspaceId = null)
        compose.waitUntilAtLeastOneExists(
            hasText(targetContext.getString(R.string.chat_message_link_no_workspace)),
            TIMEOUT,
        )
        assertEquals(0, started.size)
    }

    @Test
    fun otherLinksKeepDefaultHandler() {
        click("https://example.com/a", workspaceId)
        compose.waitUntil(TIMEOUT) { openedUrls.isNotEmpty() }
        assertEquals(listOf("https://example.com/a"), openedUrls)
        assertEquals(0, started.size)
    }

    @Test
    fun absolutePathIsNotWorkspaceLinkWithoutWorkspace() {
        assertFalse(isWorkspaceFileLink("/workspace/a.html", hasWorkspace = false))
        assertFalse(isWorkspaceFileLink("//example.com/a.html", hasWorkspace = true))
        click("/workspace/a.html", workspaceId = null)
        compose.waitUntil(TIMEOUT) { openedUrls.isNotEmpty() }
        assertEquals(listOf("/workspace/a.html"), openedUrls)
        assertTrue(started.isEmpty())
    }

    @Test
    fun imagePathsCannotEscapeOrFallBackToHostFiles() = runBlocking {
        val report = repository.resolveFile(workspaceId, WorkspaceStorageArea.FILES, "dir/报告 1.html")!!
        val outside = File.createTempFile("outside-", ".png", targetContext.cacheDir)
        val symlink = File(report.parentFile, "outside.png")
        try {
            Os.symlink(outside.absolutePath, symlink.absolutePath)
            listOf(
                outside.absolutePath,
                "file://${outside.absolutePath}",
                "/workspace/%2e%2e/outside.png",
                "sandbox:/workspace/dir/outside.png",
                "/workspace/missing.png",
            ).forEach { url ->
                assertTrue(url, isWorkspaceFileLink(url, hasWorkspace = true))
                assertNull(url, repository.resolveWorkspaceImageUrl(workspaceId, url))
            }
        } finally {
            symlink.delete()
            outside.delete()
        }
    }

    @Test
    fun showsSandboxImage() {
        val png = ByteArrayOutputStream().also {
            createBitmap(4, 4).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        runBlocking {
            repository.importFile(workspaceId, WorkspaceStorageArea.FILES, "", "图 1.png", png.inputStream())
        }
        setMarkdown("![chart](</workspace/图 1.png>)\n\n![chart2](<sandbox:/workspace/图 1.png>)", workspaceId)
        for (alt in listOf("chart", "chart2")) {
            compose.waitUntil(TIMEOUT) {
                val pixels = compose.onNodeWithContentDescription(alt).captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height / 2] == ComposeColor.Red
            }
        }
    }

    private fun click(destination: String, workspaceId: String?) {
        setMarkdown("[link]($destination)", workspaceId)
        compose.onNodeWithText("link").performClick()
    }

    private fun setMarkdown(content: String, workspaceId: String?) {
        compose.setContent {
            val base = LocalContext.current
            val context = object : ContextWrapper(base) {
                override fun startActivity(intent: Intent) {
                    if (!viewerAvailable && intent.action == Intent.ACTION_VIEW) throw ActivityNotFoundException()
                    started += intent
                }
            }
            val fallback = object : UriHandler {
                override fun openUri(uri: String) {
                    openedUrls += uri
                }
            }
            val toaster = rememberToasterState()
            MaterialTheme {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalSettings provides Settings(),
                    LocalToaster provides toaster,
                    LocalUriHandler provides fallback,
                ) {
                    CompositionLocalProvider(
                        LocalWorkspaceId provides workspaceId,
                        LocalUriHandler provides rememberWorkspaceUriHandler(workspaceId),
                    ) {
                        MarkdownBlock(content)
                    }
                    Toaster(toaster)
                }
            }
        }
    }

    private fun assertOpenedReport() {
        compose.waitUntil(TIMEOUT) { started.isNotEmpty() }
        val view = started.single()
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("text/html", view.type)
        assertTrue(view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(view.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val uri: Uri = view.data!!
        assertEquals("报告 1.html", uri.lastPathSegment)
        assertEquals("<p>hello</p>", readContent(uri))
    }

    private fun readContent(uri: Uri): String =
        targetContext.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
