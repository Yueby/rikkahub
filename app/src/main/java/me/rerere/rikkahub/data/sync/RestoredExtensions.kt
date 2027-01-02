package me.rerere.rikkahub.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.enhancement.cards.MAX_VARS_BYTES
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage.Companion.withoutPrototypeKeys
import me.rerere.rikkahub.enhancement.extensions.MAX_DISABLED_EXTENSIONS_BYTES
import me.rerere.rikkahub.enhancement.extensions.MAX_EXTENSION_PACKAGE_BYTES
import me.rerere.rikkahub.enhancement.extensions.decodeDisabledExtensions
import me.rerere.rikkahub.enhancement.extensions.decodeExtensionPackage
import me.rerere.rikkahub.enhancement.extensions.extensionIdPattern
import me.rerere.rikkahub.enhancement.extensions.readBounded
import me.rerere.rikkahub.enhancement.extensions.readExtensionText
import java.io.File
import java.io.InputStream

private const val DISABLED_EXTENSIONS_FILE = "disabled_extensions.json"
private const val MAX_CARD_STORE_BYTES = 512 * 1024
private const val MAX_CARD_STATE_BYTES = 64 * 1024
internal const val MAX_RESTORED_EX_BYTES = 64 * 1024 * 1024
internal const val MAX_RESTORED_EX_FILES = 4096
private val conversationIdPattern = Regex("[A-Za-z0-9_-]{1,128}")

internal fun isExBackupAttachment(folder: String, relative: String): Boolean = when (folder) {
    FileFolders.EXTENSIONS -> relative == DISABLED_EXTENSIONS_FILE ||
        (relative.substringAfter(
            '/',
            ""
        ) == "package.json" && extensionIdPattern.matches(relative.substringBefore('/')))
    FileFolders.EXTENSIONS_KV -> relative.endsWith(".json") &&
        extensionIdPattern.matches(relative.removeSuffix(".json"))
    FileFolders.CARD_STATES -> relative.endsWith(".json") &&
        conversationIdPattern.matches(relative.removeSuffix(".json"))
    else -> false
}

internal fun restoredExtensionImageSidecars(stagedPaths: List<String>, liveFiles: File): List<String> {
    val sidecarNames = stagedPaths.mapNotNullTo(mutableSetOf()) { path ->
        val folder = path.substringBefore('/')
        val relative = path.substringAfter('/')
        val id = when {
            folder == FileFolders.EXTENSIONS && relative != DISABLED_EXTENSIONS_FILE &&
                isExBackupAttachment(folder, relative) -> relative.substringBefore('/')
            folder == FileFolders.EXTENSIONS_KV &&
                isExBackupAttachment(folder, relative) -> relative.removeSuffix(".json")
            else -> return@mapNotNullTo null
        }
        ExtensionStorage.authorizedImagesFileName(id)
    }
    if (sidecarNames.isEmpty()) return emptyList()

    fun entries(directory: File): Array<File> = if (directory.isDirectory) {
        checkNotNull(directory.listFiles()) { "Cannot enumerate extension image grants" }
    } else {
        emptyArray()
    }

    val kv = liveFiles.resolve(FileFolders.EXTENSIONS_KV)
    val sessions = kv.resolve(ExtensionStorage.SESSIONS_DIRECTORY)
    return buildList {
        for (directory in listOf(kv) + entries(sessions).filter(File::isDirectory)) {
            for (file in entries(directory)) {
                if (file.name in sidecarNames && file.isFile) add(file.relativeTo(liveFiles).invariantSeparatorsPath)
            }
        }
    }.sorted()
}

internal fun readRestoredExAsset(path: String, input: InputStream, remainingBytes: Int): ByteArray? {
    val folder = path.substringBefore('/')
    val relative = path.substringAfter('/')
    if (!isExBackupAttachment(folder, relative)) return null
    val limit = when (folder) {
        FileFolders.EXTENSIONS -> if (relative == DISABLED_EXTENSIONS_FILE) {
            MAX_DISABLED_EXTENSIONS_BYTES
        } else {
            MAX_EXTENSION_PACKAGE_BYTES
        }
        FileFolders.EXTENSIONS_KV -> ExtensionStorage.MAX_KV_BYTES
        else -> MAX_CARD_STORE_BYTES
    }
    val bytes = input.readBounded(minOf(limit, remainingBytes))
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    when (folder) {
        FileFolders.EXTENSIONS -> if (relative == DISABLED_EXTENSIONS_FILE) {
            decodeDisabledExtensions(text)
        } else {
            decodeExtensionPackage(relative.substringBefore('/'), text)
        }
        FileFolders.EXTENSIONS_KV -> Json.decodeFromString<JsonObject>(text).withoutPrototypeKeys()
        FileFolders.CARD_STATES -> validateCardStore(Json.decodeFromString<JsonObject>(text))
    }
    return bytes
}

private fun validateCardStore(store: JsonObject) {
    val cards = requireNotNull(store["cards"] as? JsonObject) { "Invalid restored cards" }
    val vars = requireNotNull(store["vars"] as? JsonObject) { "Invalid restored card variables" }
    vars.withoutPrototypeKeys(maxDepth = 17)
    require(cards.size <= 64 && vars.toString().encodeToByteArray().size <= MAX_VARS_BYTES)
    for ((id, state) in cards) {
        require(id.isNotBlank() && id.length <= 256 && id !in ExtensionStorage.prototypeKeys)
        require(state is JsonObject)
        state.withoutPrototypeKeys(maxDepth = 17)
        require(state.toString().encodeToByteArray().size <= MAX_CARD_STATE_BYTES)
    }
}

internal fun disableRestoredExtensions(stagedFiles: File, liveFiles: File) {
    val extensions = stagedFiles.resolve(FileFolders.EXTENSIONS)
    val restoredIds = mutableSetOf<String>()
    for (directory in extensions.listFiles().orEmpty()) {
        val packageFile = directory.resolve("package.json")
        if (!directory.isDirectory || !extensionIdPattern.matches(directory.name) || !packageFile.isFile) continue
        val record = decodeExtensionPackage(directory.name, packageFile.readExtensionText(MAX_EXTENSION_PACKAGE_BYTES))
        val permissions = record.manifest.permissions
        if (permissions.allowedImageDomains.isNotEmpty() || permissions.allowBackgroundHttp) {
            val updated = record.copy(
                manifest = record.manifest.copy(
                    permissions = permissions.copy(allowedImageDomains = emptyList(), allowBackgroundHttp = false),
                ),
            )
            PendingRestore.writeDurably(packageFile, Json.encodeToString(updated))
        }
        restoredIds.add(directory.name)
    }
    stagedFiles.resolve(FileFolders.EXTENSIONS_KV).listFiles().orEmpty().filter {
        it.isFile && isExBackupAttachment(FileFolders.EXTENSIONS_KV, it.name)
    }.mapTo(restoredIds) { it.name.removeSuffix(".json") }
    val stagedDisabled = extensions.resolve(DISABLED_EXTENSIONS_FILE)
    if (restoredIds.isEmpty() && !stagedDisabled.isFile) return
    val liveDisabled = liveFiles.resolve(FileFolders.EXTENSIONS).resolve(DISABLED_EXTENSIONS_FILE)
    val disabled = readDisabled(liveDisabled) + readDisabled(stagedDisabled) + restoredIds
    check(extensions.isDirectory || extensions.mkdirs()) { "Cannot create staged extensions directory" }
    val encoded = Json.encodeToString(disabled.sorted())
    require(encoded.encodeToByteArray().size <= MAX_DISABLED_EXTENSIONS_BYTES)
    PendingRestore.writeDurably(stagedDisabled, encoded)
}

private fun readDisabled(file: File): Set<String> {
    if (!file.isFile) return emptySet()
    return decodeDisabledExtensions(file.readExtensionText(MAX_DISABLED_EXTENSIONS_BYTES))
}
