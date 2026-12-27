package me.rerere.rikkahub.data.export

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ExportFileIntentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val authority = "${context.packageName}.fileprovider"

    @Test
    fun shareJsonUsesChineseDisplayName() = withTempFile(".json") { source ->
        val bytes = """{"title":"聊天记录"}""".toByteArray()
        source.writeBytes(bytes)
        val intent = createExportShareIntent(context, source, "application/json", "聊天记录.json")
        assertShare(intent, "application/json", "聊天记录.json", bytes)
    }

    @Test
    fun shareBinaryDefaultsToSourceName() = withTempFile(".bin") { source ->
        val bytes = byteArrayOf(0, -1, 42, -128, 127)
        source.writeBytes(bytes)
        val intent = createExportShareIntent(context, source, "application/octet-stream")
        assertShare(intent, "application/octet-stream", source.name, bytes)
    }

    @Test
    fun copyReplacesLongerDestination() = runBlocking {
        withTempFile(".bin") { source ->
            withTempFile(".bin") { destination ->
                val bytes = byteArrayOf(0, -1, 42)
                source.writeBytes(bytes)
                destination.writeBytes(ByteArray(32) { 1 })
                val uri = FileProvider.getUriForFile(context, authority, destination)
                assertEquals(destination.name, copyExportToUri(context, source, uri))
                assertArrayEquals(bytes, destination.readBytes())
            }
        }
    }

    @Test
    fun copyReturnsFinalProviderNameAfterRenameOrDeduplication() = runBlocking {
        withTempFile(".json") { source ->
            source.writeText("{}")
            withTempFile(".json") { destination ->
                for (name in listOf("改名后的世界书.json", "世界书 (1).json")) {
                    val uri = FileProvider.getUriForFile(context, authority, destination, name)
                    assertEquals(name, copyExportToUri(context, source, uri))
                    assertEquals("{}", destination.readText())
                }
            }
        }
    }

    @Test
    fun copyToMissingProviderFails() = runBlocking {
        withTempFile(".bin") { source ->
            source.writeBytes(byteArrayOf(1))
            val uri = Uri.parse("content://$authority.missing.${source.name}/export")
            val result = runCatching { copyExportToUri(context, source, uri) }
            assertTrue(result.isFailure)
        }
    }

    private fun assertShare(intent: Intent, mimeType: String, displayName: String, bytes: ByteArray) {
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(mimeType, intent.type)
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags and grants)

        val uri = requireNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("content", uri.scheme)
        assertEquals(authority, uri.authority)
        val clip = requireNotNull(intent.clipData)
        assertEquals(1, clip.itemCount)
        assertEquals(uri, clip.getItemAt(0).uri)

        val resolver = context.contentResolver
        assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        requireNotNull(resolver.query(uri, projection, null, null, null)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(displayName, cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
        }
    }

    private inline fun withTempFile(suffix: String, block: (File) -> Unit) {
        val file = File.createTempFile("export-test-", suffix, context.cacheDir)
        try {
            block(file)
        } finally {
            file.delete()
        }
    }
}
