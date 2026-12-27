package me.rerere.rikkahub.data.export

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import java.io.File
import java.io.IOException
import java.io.Serializable
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal fun createExportShareIntent(
    context: Context,
    file: File,
    mimeType: String,
    displayName: String = file.name,
): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, displayName)
    return Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal suspend fun copyExportToUri(context: Context, source: File, uri: Uri): String? = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { context.getString(R.string.ex_ext_export_open_failed) }
    source.inputStream().use { input ->
        val output = context.contentResolver.openOutputStream(uri)
            ?: throw IOException(context.getString(R.string.ex_ext_export_open_failed))
        output.use { input.copyTo(it) }
    }
    // 系统可能重命名文件。写入成功后，提供方不支持查询名称也不应报保存失败。
    try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

// Only the path and suggested name survive recreation while the document picker is open.
internal data class JsonExport(val file: File, val displayName: String) : Serializable

private val invalidNameCharacters = Regex("""[\\/:*?"<>|\p{Cc}]""")
private val snapshotName = Regex("""snapshot-\d+\.json""")

internal fun jsonExportDisplayName(name: String): String {
    val stem = name.trim().removeSuffix(".json")
        .replace(invalidNameCharacters, "_")
        .trim { it.isWhitespace() || it == '.' }
        .take(80)
        .dropLastWhile { it.isHighSurrogate() || it.isWhitespace() || it == '.' }
    return "${stem.ifBlank { "export" }}.json"
}

internal fun <T> prepareJsonExport(cacheDir: File, serializer: ExportSerializer<T>, data: T): JsonExport {
    val directory = File(cacheDir, "json_exports")
    check(!Files.isSymbolicLink(directory.toPath()))
    check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
    directory.listFiles()?.forEach { file ->
        if (snapshotName.matches(file.name) && !Files.isSymbolicLink(file.toPath()) &&
            file.isFile && file.lastModified() < cutoff
        ) {
            file.delete()
        }
    }

    val displayName = jsonExportDisplayName(serializer.getExportFileName(data))
    val file = File.createTempFile("snapshot-", ".json", directory)
    try {
        file.writeText(serializer.exportToJson(data))
        return JsonExport(file, displayName)
    } catch (error: Throwable) {
        file.delete()
        throw error
    }
}
