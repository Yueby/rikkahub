package me.rerere.rikkahub.data.sync

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.enhancement.extensions.extensionIdPattern
import java.io.File

private const val DISABLED_EXTENSIONS_FILE = "disabled_extensions.json"
private const val MAX_DISABLED_EXTENSIONS_BYTES = 256 * 1024

internal fun isExBackupAttachment(folder: String, relative: String): Boolean = when (folder) {
    FileFolders.EXTENSIONS -> relative == DISABLED_EXTENSIONS_FILE ||
        (relative.substringAfter(
            '/',
            ""
        ) == "package.json" && extensionIdPattern.matches(relative.substringBefore('/')))
    FileFolders.EXTENSIONS_KV -> relative.endsWith(".json") &&
        extensionIdPattern.matches(relative.removeSuffix(".json"))
    FileFolders.CARD_STATES -> relative.endsWith(".json") && relative.removeSuffix(".json").isNotBlank() &&
        ".." !in relative && relative.none { it in "/\\:*?\"<>|" || it.isISOControl() }
    else -> false
}

internal fun disableRestoredExtensions(stagedFiles: File, liveFiles: File) {
    val extensions = stagedFiles.resolve(FileFolders.EXTENSIONS)
    val restoredIds = extensions.listFiles().orEmpty().filter {
        it.isDirectory && extensionIdPattern.matches(it.name) && it.resolve("package.json").isFile
    }.mapTo(mutableSetOf()) { it.name }
    stagedFiles.resolve(FileFolders.EXTENSIONS_KV).listFiles().orEmpty().filter {
        it.isFile && isExBackupAttachment(FileFolders.EXTENSIONS_KV, it.name)
    }.mapTo(restoredIds) { it.name.removeSuffix(".json") }
    val stagedDisabled = extensions.resolve(DISABLED_EXTENSIONS_FILE)
    if (restoredIds.isEmpty() && !stagedDisabled.isFile) return
    val liveDisabled = liveFiles.resolve(FileFolders.EXTENSIONS).resolve(DISABLED_EXTENSIONS_FILE)
    val disabled = readDisabled(liveDisabled) + readDisabled(stagedDisabled) + restoredIds
    check(extensions.isDirectory || extensions.mkdirs()) { "Cannot create staged extensions directory" }
    PendingRestore.writeDurably(stagedDisabled, Json.encodeToString(disabled.sorted()))
}

private fun readDisabled(file: File): Set<String> {
    if (!file.isFile) return emptySet()
    val bytes = ByteArray(MAX_DISABLED_EXTENSIONS_BYTES + 1)
    val size = file.inputStream().use { input ->
        var total = 0
        while (total < bytes.size) {
            val count = input.read(bytes, total, bytes.size - total)
            if (count == -1) break
            total += count
        }
        total
    }
    require(size <= MAX_DISABLED_EXTENSIONS_BYTES) { "Disabled extensions file exceeds the size limit" }
    return Json.decodeFromString(bytes.decodeToString(endIndex = size))
}
