package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.export.createExportShareIntent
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
            require(!extension.requiresZip) { "多文件、目录或依赖需要使用 ZIP 导出" }
            // These separators are valid in JSON strings but terminate JavaScript line comments.
            val header = manifest.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
            val script = "// @rikka-ext $header\n$source".encodeToByteArray(throwOnInvalidSequence = true)
            require(script.size <= MAX_ENTRY_BYTES) { "JS 文件加上清单后过大，请改用 ZIP 导出" }
            script
        }

        ExtensionExportFormat.ZIP -> {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                for ((name, text) in extension.archiveEntries()) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.encodeToByteArray(throwOnInvalidSequence = true))
                    zip.closeEntry()
                }
            }
            output.toByteArray()
        }
    }
    validateExtensionExport(extension, fileName, bytes)
    return bytes
}

internal const val LOCK_FILE = ".rikka/locks.json"
internal const val LIBRARY_PREFIX = ".rikka/libs/"

internal fun InstalledExtension.archiveEntries(): Map<String, String> = buildMap {
    fun addTree(
        prefix: String,
        manifest: ExtensionManifest,
        source: String,
        files: Map<String, String>,
        directories: Set<String>,
    ) {
        put(prefix + "manifest.json", Json.encodeToString(manifest))
        put(prefix + manifest.entry, source)
        for ((path, text) in files) put(prefix + path, text)
        for (dir in directories) put("$prefix$dir/", "")
    }
    addTree("", manifest, scriptSource, files, directories)
    if (lockedLibraries.isNotEmpty()) {
        put(LOCK_FILE, Json.encodeToString(lockedLibraries.mapValues { it.value.digest }))
        for ((id, lock) in lockedLibraries) {
            addTree("$LIBRARY_PREFIX$id/", lock.manifest, lock.source, lock.files, lock.directories)
        }
    }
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
        createExportShareIntent(context, file, format.mimeType, fileName)
    } catch (error: Throwable) {
        file.delete()
        throw error
    }
}
