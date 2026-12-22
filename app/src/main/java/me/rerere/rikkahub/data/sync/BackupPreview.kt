package me.rerere.rikkahub.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.data.files.FileFolders
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class BackupArchiveSummary(
    val hasSettings: Boolean,
    val hasDatabase: Boolean,
    val databaseSizeBytes: Long,
    val attachmentCount: Int,
    val assistantCount: Int?,
    val providerCount: Int?,
    val lorebookCount: Int?,
    val extensionCount: Int,
    val isExBackup: Boolean,
    internal val hasReadableSettings: Boolean = hasSettings,
)

data class LocalDataSnapshot(
    val assistantCount: Int,
    val providerCount: Int,
    val lorebookCount: Int,
    val extensionCount: Int,
)

private const val MAX_SETTINGS_BYTES = 16 * 1024 * 1024

/** Reads archive metadata and bounded settings content without extracting files. */
fun inspectBackupArchive(archive: File): BackupArchiveSummary = ZipFile(archive).use { zip ->
    var settingsEntry: ZipEntry? = null
    var databaseEntry: ZipEntry? = null
    var attachmentCount = 0
    var extensionCount = 0

    for (entry in zip.entries()) {
        if (entry.isDirectory) continue
        val name = entry.name
        val parts = name.split('/')
        if ('\\' in name || '\u0000' in name || ':' in parts.first() ||
            parts.any { it.isBlank() || it == "." || it == ".." }
        ) {
            continue
        }

        when (name) {
            "settings.json" -> settingsEntry = entry
            DatabaseBackup.ARCHIVE_DATABASE -> databaseEntry = entry
            DatabaseBackup.WAL, DatabaseBackup.SHM -> Unit
            else -> if (isBackupAttachment(name)) {
                if (parts.size == 3 && parts.first() == FileFolders.EXTENSIONS && parts.last() == "package.json") {
                    extensionCount++
                } else {
                    attachmentCount++
                }
            }
        }
    }

    val settings = settingsEntry?.let { zip.readPreviewSettings(it) }
    BackupArchiveSummary(
        hasSettings = settingsEntry != null,
        hasDatabase = databaseEntry != null,
        databaseSizeBytes = databaseEntry?.size?.coerceAtLeast(0) ?: 0,
        attachmentCount = attachmentCount,
        assistantCount = (settings?.get("assistants") as? JsonArray)?.size,
        providerCount = (settings?.get("providers") as? JsonArray)?.size,
        lorebookCount = (settings?.get("lorebooks") as? JsonArray)?.size,
        extensionCount = extensionCount,
        isExBackup = settings?.get("exDistribution") == JsonPrimitive(true),
        hasReadableSettings = settings != null,
    )
}

private fun isBackupAttachment(name: String): Boolean = try {
    BackupManager.isAttachment(name)
} catch (_: IllegalArgumentException) {
    false
}

private fun ZipFile.readPreviewSettings(entry: ZipEntry): JsonObject? {
    if (entry.size > MAX_SETTINGS_BYTES) return null
    return try {
        val bytes = ByteArrayOutputStream()
        getInputStream(entry).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_SETTINGS_BYTES - bytes.size() + 1))
                if (count == -1) break
                if (count > MAX_SETTINGS_BYTES - bytes.size()) return null
                bytes.write(buffer, 0, count)
            }
        }
        Json.parseToJsonElement(bytes.toString(Charsets.UTF_8.name())) as? JsonObject
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        // Malformed or excessively nested settings should not prevent metadata preview.
        null
    }
}
