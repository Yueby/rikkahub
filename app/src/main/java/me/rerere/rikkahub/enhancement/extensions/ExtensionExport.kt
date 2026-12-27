package me.rerere.rikkahub.enhancement.extensions

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class ExtensionExportFormat(val mimeType: String) {
    JS("text/javascript"),
    ZIP("application/zip"),
}

internal fun extensionExportFileName(extension: InstalledExtension, format: ExtensionExportFormat): String {
    val id = extension.manifest.id
    require(extensionIdPattern.matches(id)) { "Invalid extension ID" }
    return "$id.${format.name.lowercase()}"
}

internal fun exportExtensionBytes(extension: InstalledExtension, format: ExtensionExportFormat): ByteArray {
    val fileName = extensionExportFileName(extension, format)
    val manifest = Json.encodeToString(extension.manifest)
    val source = extension.scriptSource
    val bytes = when (format) {
        ExtensionExportFormat.JS -> {
            // These separators are valid in JSON strings but terminate JavaScript line comments.
            val header = manifest.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
            val script = "// @rikka-ext $header\n$source".encodeToByteArray(throwOnInvalidSequence = true)
            require(script.size <= MAX_ENTRY_BYTES) { "JS 文件加上清单后过大，请改用 ZIP 导出" }
            script
        }

        ExtensionExportFormat.ZIP -> {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.encodeToByteArray(throwOnInvalidSequence = true))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(extension.manifest.entry))
                zip.write(source.encodeToByteArray(throwOnInvalidSequence = true))
                zip.closeEntry()
            }
            output.toByteArray()
        }
    }
    validateExtensionExport(extension, fileName, bytes)
    return bytes
}

internal suspend fun shareExtensionIntent(
    context: Context,
    extension: InstalledExtension,
    format: ExtensionExportFormat,
): Intent = withContext(Dispatchers.IO) {
    val fileName = extensionExportFileName(extension, format)
    val bytes = exportExtensionBytes(extension, format)
    val directory = File(context.cacheDir, "shared_extensions")
    check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
    directory.listFiles()?.forEach { file ->
        if (file.isFile && file.lastModified() < cutoff) file.delete()
    }
    val file = File.createTempFile("extension-", "-$fileName", directory)
    try {
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, fileName)
        Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } catch (error: Throwable) {
        file.delete()
        throw error
    }
}
