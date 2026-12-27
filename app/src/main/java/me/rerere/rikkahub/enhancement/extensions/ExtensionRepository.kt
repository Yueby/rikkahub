package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.enhancement.cards.CardDocumentBuilder
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class UpdateExtensionResult { UPDATED, UP_TO_DATE }

class ExtensionRepository(private val rootDir: File, val storage: ExtensionStorage) {
    private val lock = Mutex()
    private val installed = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensionsFlow = installed.asStateFlow()
    internal val runtime = ExtensionJsRuntime(storage) { it in installed.value }
    private var loaded = false

    suspend fun listInstalled(): List<InstalledExtension> = access {
        if (!loaded) refresh()
        installed.value
    }

    suspend fun importFromBytes(fileName: String, bytes: ByteArray): InstalledExtension = access {
        val (manifest, source) = readImport(fileName, bytes)
        val existing = installedWithId(manifest.id)
        if (existing != null) {
            throw IllegalArgumentException("已存在同 ID 扩展「${existing.manifest.name}」（${manifest.id}），请先删除旧版本后再导入")
        }
        validateSource(source)
        install(manifest, source)
    }

    suspend fun installFromUrl(url: String): InstalledExtension {
        val (fileName, bytes) = downloadExtension(url)
        return importFromBytes(fileName, bytes)
    }

    suspend fun checkAndUpdateFromUrl(id: String): UpdateExtensionResult = checkAndUpdateFromUrl(
        id,
        ::downloadExtension
    )

    internal suspend fun checkAndUpdateFromUrl(
        id: String,
        download: suspend (String) -> Pair<String, ByteArray>,
    ): UpdateExtensionResult {
        val baseline = access { requireNotNull(installedWithId(id)) { "Unknown extension: $id" } }
        val (fileName, bytes) = download(baseline.manifest.updateUrl)
        return access {
            val current = installedWithId(id)
            check(current == baseline) { "检查期间扩展已发生变化，请重试" }
            val (manifest, source) = readImport(fileName, bytes)
            require(manifest.id == id) { "更新包的扩展 ID 与当前扩展不一致" }
            if (manifest == baseline.manifest && source == baseline.scriptSource) {
                return@access UpdateExtensionResult.UP_TO_DATE
            }
            val granted = baseline.manifest.permissions
            require(
                (!manifest.permissions.kv || granted.kv) &&
                    granted.allowedDomains.containsAll(manifest.permissions.allowedDomains)
            ) { "更新包请求了额外权限，请先检查并授权" }
            val added = manifest.capabilities - baseline.manifest.capabilities
            require(added.isEmpty()) { "Extension update requests new capabilities: ${added.joinToString()}" }
            validateManifest(manifest)
            validateSource(source)
            install(manifest, source, baseline.installedAt)
            UpdateExtensionResult.UPDATED
        }
    }

    suspend fun installSampleExtension(): InstalledExtension = access {
        installedWithId(SampleRpgExtension.manifest.id)
            ?: install(SampleRpgExtension.manifest, SampleRpgExtension.scriptSource, enableOnInstall = true)
    }

    suspend fun refreshSampleExtension(): InstalledExtension = access {
        install(SampleRpgExtension.manifest, SampleRpgExtension.scriptSource)
    }

    suspend fun createExtension(manifest: ExtensionManifest, source: String): InstalledExtension = access {
        validateManifest(manifest)
        require(installedWithId(manifest.id) == null) { "Extension ID already exists: ${manifest.id}" }
        validateSource(source)
        install(manifest, source, enableOnInstall = manifest.id !in readDisabled())
    }

    suspend fun updateSource(
        id: String,
        newSource: String,
        baselineSource: String? = null,
    ): InstalledExtension = access {
        val existing = requireNotNull(installedWithId(id)) { "Unknown extension: $id" }
        require(baselineSource == null || existing.scriptSource == baselineSource) {
            "脚本源码已被其他操作修改，请重新载入后再编辑"
        }
        validateSource(newSource)
        install(existing.manifest, newSource, existing.installedAt)
    }

    suspend fun upsertExtension(
        manifest: ExtensionManifest,
        source: String,
        enabled: Boolean? = null,
    ): InstalledExtension = upsertExtension(manifest.id, enabled) { manifest to source }

    suspend fun upsertExtension(
        id: String,
        enabled: Boolean? = null,
        build: (InstalledExtension?) -> Pair<ExtensionManifest, String>,
    ): InstalledExtension = access {
        val existing = installedWithId(id)
        val (manifest, source) = build(existing)
        require(manifest.id == id) { "Extension IDs disagree" }
        validateManifest(manifest)
        validateSource(source)
        install(
            manifest = manifest,
            source = source,
            installedAt = existing?.installedAt ?: System.currentTimeMillis(),
            enabled = enabled ?: existing?.enabled ?: (id !in readDisabled()),
        )
    }

    private suspend fun validateSource(source: String) {
        validateSourceSize(source)
        runtime.validateSyntax(source)?.let { throw IllegalArgumentException(it) }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = access {
        require(extensionIdPattern.matches(id))
        require(rootDir.resolve(id).resolve(PACKAGE_FILE).isFile) { "Unknown extension: $id" }
        writeEnabled(id, enabled)
        refresh()
    }

    suspend fun delete(id: String) = access {
        withContext(NonCancellable) {
            require(extensionIdPattern.matches(id))
            writeEnabled(id, enabled = false)
            val directory = rootDir.resolve(id)
            Files.deleteIfExists(directory.resolve(PACKAGE_FILE).toPath())
            directory.delete()
            refresh()
            try {
                storage.deleteExtension(id)
            } finally {
                ExtensionLogStore.clear(id)
            }
        }
    }

    internal suspend fun selected(ids: Set<String>, capability: ExtensionCapability): List<InstalledExtension> {
        if (ids.isEmpty()) return emptyList()
        val extensions = try {
            listInstalled()
        } catch (_: IOException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        return extensions.filter { it.enabled && it.manifest.id in ids && capability in it.manifest.capabilities }
    }

    private suspend fun <T> access(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { block() }
    }

    private val disabledFile get() = rootDir.resolve("disabled_extensions.json")

    private fun installedWithId(id: String): InstalledExtension? {
        if (!loaded) refresh()
        return installed.value.firstOrNull { it.manifest.id == id }
    }

    private fun readDisabled(): Set<String> =
        if (disabledFile.exists()) {
            decodeDisabledExtensions(disabledFile.readExtensionText(MAX_DISABLED_EXTENSIONS_BYTES))
        } else {
            emptySet()
        }

    private fun writeEnabled(id: String, enabled: Boolean) {
        val disabled = readDisabled()
        val updated = if (enabled) disabled - id else disabled + id
        if (updated != disabled) {
            val encoded = Json.encodeToString(updated).encodeToByteArray()
            require(encoded.size <= MAX_DISABLED_EXTENSIONS_BYTES) { "Disabled extensions file is too large" }
            disabledFile.writeAtomically(encoded)
        }
    }

    private fun refresh() {
        val disabled = readDisabled()
        val directories = if (rootDir.exists()) {
            rootDir.listFiles() ?: throw IOException("Unable to list extensions")
        } else {
            emptyArray()
        }
        val extensions = directories
            .filter { it.isDirectory && extensionIdPattern.matches(it.name) }
            .sortedBy { it.name }
            .mapNotNull { directory ->
                runCatching {
                    val record = decodeExtensionPackage(
                        directory.name,
                        directory.resolve(PACKAGE_FILE).readExtensionText(MAX_EXTENSION_PACKAGE_BYTES),
                    )
                    record.installed(record.manifest.id !in disabled)
                }.getOrNull()
            }
        installed.value = extensions
        loaded = true
        ExtensionMessageRenderer.invalidate()
    }

    private fun install(
        manifest: ExtensionManifest,
        source: String,
        installedAt: Long = System.currentTimeMillis(),
        enableOnInstall: Boolean? = null,
        enabled: Boolean? = enableOnInstall,
    ): InstalledExtension {
        validateManifest(manifest)
        validateSourceSize(source)
        val record = PackageRecord(manifest, source, installedAt)
        val encoded = Json.encodeToString(record).encodeToByteArray()
        require(encoded.size <= MAX_EXTENSION_PACKAGE_BYTES) { "Extension package is too large" }
        if (enabled == false) writeEnabled(manifest.id, false)
        rootDir.resolve(manifest.id).resolve(PACKAGE_FILE)
            .writeAtomically(encoded)
        if (enabled == true) writeEnabled(manifest.id, true)
        refresh()
        return installed.value.first { it.manifest.id == manifest.id }
    }

    companion object {
        private const val PACKAGE_FILE = "package.json"
        private val repositories = ConcurrentHashMap<File, ExtensionRepository>()

        fun forContext(context: Context): ExtensionRepository {
            val files = context.applicationContext.filesDir
            return repositories.computeIfAbsent(files.resolve("extensions")) {
                ExtensionRepository(it, ExtensionStorage(files.resolve("extensions_kv")))
            }
        }
    }
}

@Serializable
internal data class PackageRecord(
    val manifest: ExtensionManifest,
    val source: String,
    val installedAt: Long,
) {
    fun installed(enabled: Boolean) = InstalledExtension(manifest, enabled, source, installedAt)
}

internal const val MAX_EXTENSION_PACKAGE_BYTES = 2 * 1024 * 1024
internal const val MAX_DISABLED_EXTENSIONS_BYTES = 256 * 1024

internal fun File.readExtensionText(limit: Int): String {
    require(length() <= limit) { "Extension data exceeds $limit bytes" }
    return inputStream().use { it.readBounded(limit) }.decodeToString(throwOnInvalidSequence = true)
}

internal fun decodeDisabledExtensions(text: String): Set<String> =
    Json.decodeFromString<Set<String>>(text).also { ids ->
        require(ids.all(extensionIdPattern::matches)) { "Invalid disabled extension ID" }
    }

internal fun decodeExtensionPackage(id: String, text: String): PackageRecord =
    Json.decodeFromString<PackageRecord>(text).also { record ->
        validateManifest(record.manifest)
        require(record.manifest.id == id) { "Extension IDs disagree" }
        validateSourceSize(record.source)
    }

private fun validateSourceSize(source: String) {
    require(source.isNotBlank()) { "Extension entry is empty" }
    require(source.encodeToByteArray().size <= MAX_ENTRY_BYTES) { "Extension entry is too large" }
}

internal const val MAX_ENTRY_BYTES = 256 * 1024
private const val MAX_TOTAL_BYTES = 1024 * 1024
private const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 128 * 1024
private const val MAX_ENTRIES = 32
private const val MAX_REDIRECTS = 5
private val lineHeader = Regex("""\A\s*//\s*@rikka-ext[ \t]+([^\r\n]+)(?:\r\n|\n|\r|\z)""")
private val blockHeader = Regex("""\A\s*/\*\s*@rikka-ext\s+([\s\S]*?)\*/""")
private val domainLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

private val extensionDownloadClient = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .callTimeout(10, TimeUnit.SECONDS)
    .dns { host ->
        Dns.SYSTEM.lookup(host).also { addresses ->
            if (addresses.isEmpty() || addresses.any { !CardDocumentBuilder.isPublicAddress(it) }) {
                throw UnknownHostException("扩展链接必须指向公网地址")
            }
        }
    }
    .build()

internal fun validateExtensionDownloadUrl(url: String): HttpUrl {
    require(CardDocumentBuilder.isAllowedExternalResourceUrl(url)) { "扩展链接必须使用 HTTPS 公网地址" }
    return url.toHttpUrl().also {
        require(CardDocumentBuilder.isAllowedExternalResourceUrl(it.toString())) {
            "扩展链接必须使用 HTTPS 公网地址"
        }
    }
}

private fun importLimit(fileName: String): Int = when (fileName.substringAfterLast('.').lowercase(Locale.ROOT)) {
    "zip" -> MAX_ARCHIVE_BYTES
    "js" -> MAX_ENTRY_BYTES
    else -> throw IllegalArgumentException("请选择 .js 或 .zip 扩展")
}

private suspend fun downloadExtension(rawUrl: String): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
    var url = validateExtensionDownloadUrl(rawUrl.trim())
    val fileName = url.pathSegments.last()
    val limit = importLimit(fileName)
    repeat(MAX_REDIRECTS + 1) { hop ->
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(url).build()
        extensionDownloadClient.newCall(request).execute().use { response ->
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                require(hop < MAX_REDIRECTS) { "扩展下载重定向次数过多" }
                val location = response.header("Location")
                val target = requireNotNull(location?.let(url::resolve)) { "无效的扩展下载重定向" }
                url = validateExtensionDownloadUrl(target.toString())
            } else {
                check(response.isSuccessful) { "扩展下载失败（HTTP ${response.code}）" }
                val body = checkNotNull(response.body) { "扩展下载内容为空" }
                require(body.contentLength() <= limit) { "扩展下载文件过大" }
                return@withContext fileName to body.byteStream().readBounded(limit)
            }
        }
    }
    error("扩展下载重定向次数过多")
}

private fun readImport(fileName: String, bytes: ByteArray): Pair<ExtensionManifest, String> {
    require(bytes.size <= importLimit(fileName)) { "扩展包过大" }
    return if (fileName.endsWith(".zip", ignoreCase = true)) readZip(bytes) else readScript(bytes)
}

internal fun validateExtensionExport(extension: InstalledExtension, fileName: String, bytes: ByteArray) {
    val (manifest, source) = readImport(fileName, bytes)
    validateManifest(manifest)
    validateSourceSize(source)
    require(manifest == extension.manifest && source == extension.scriptSource) { "导出后扩展内容不一致" }
}

private fun validateManifest(manifest: ExtensionManifest) {
    require(extensionIdPattern.matches(manifest.id)) { "Invalid extension ID" }
    require(manifest.name.isNotBlank() && manifest.version.isNotBlank())
    validateEntryPath(manifest.entry)
    require(manifest.entry.endsWith(".js", ignoreCase = true))
    require(manifest.tools.all { extensionToolNamePattern.matches(it.name) }) { "Invalid extension tool name" }
    require(manifest.tools.map { it.name }.distinct().size == manifest.tools.size) { "Duplicate tool name" }
    require(manifest.commands.all { extensionCommandPattern.matches(it.name) }) { "Invalid extension command name" }
    require(manifest.commands.map { it.name }.distinct().size == manifest.commands.size) { "Duplicate command name" }
    require(manifest.permissions.allowedDomains.all { domain ->
        domain.length <= 253 && domain.split('.').all(domainLabel::matches)
    }) { "Expected lowercase, exact domain names" }
}

private fun readScript(bytes: ByteArray): Pair<ExtensionManifest, String> {
    require(bytes.size <= MAX_ENTRY_BYTES)
    val source = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    val header = lineHeader.find(source) ?: blockHeader.find(source)
        ?: throw IllegalArgumentException("Missing @rikka-ext manifest header")
    return Json.decodeFromString<ExtensionManifest>(header.groupValues[1]) to source.substring(header.range.last + 1)
}

private fun validateEntryPath(name: String) {
    require('\\' !in name && ':' !in name && name.none(Char::isISOControl))
    require(name.removeSuffix("/").split('/').none { it.isEmpty() || it == "." || it == ".." }) {
        "Invalid extension archive path"
    }
}

private fun readZip(bytes: ByteArray): Pair<ExtensionManifest, String> {
    require(bytes.size <= MAX_ARCHIVE_BYTES) { "Extension archive is too large" }
    val names = readCentralDirectory(bytes)
    val entries = mutableMapOf<String, ByteArray>()
    var total = 0
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            require(entry.name in names && entry.name !in entries) { "Inconsistent extension archive" }
            val data = zip.readBounded(minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - total))
            require(!entry.isDirectory || data.isEmpty())
            total += data.size
            entries[entry.name] = data
        }
    }
    require(entries.keys == names) { "Inconsistent extension archive" }
    val manifest = Json.decodeFromString<ExtensionManifest>(
        requireNotNull(
            entries["manifest.json"]
        ) { "Missing manifest.json" }.decodeToString(throwOnInvalidSequence = true)
    )
    validateManifest(manifest)
    val source = requireNotNull(entries[manifest.entry]) { "Missing extension entry script" }
    return manifest to source.decodeToString(throwOnInvalidSequence = true)
}

// ZipInputStream omits external file attributes, which carry the Unix file type.
private fun readCentralDirectory(bytes: ByteArray): Set<String> {
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun unsignedShort(offset: Int) = buffer.getShort(offset).toInt() and 0xffff
    val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 65535)).firstOrNull {
        buffer.getInt(it) == 0x06054b50 && it + 22 + unsignedShort(it + 20) == bytes.size
    } ?: throw IllegalArgumentException("Missing ZIP directory")
    val count = unsignedShort(end + 10)
    require(buffer.getInt(end + 4) == 0 && unsignedShort(end + 8) == count && count in 1..MAX_ENTRIES)
    var offset = buffer.getInt(end + 16)
    require(offset in 0..end && buffer.getInt(end + 12) == end - offset)
    val names = mutableSetOf<String>()
    repeat(count) {
        require(offset <= end - 46 && buffer.getInt(offset) == 0x02014b50)
        require(unsignedShort(offset + 34) == 0)
        val fileType = unsignedShort(offset + 40) and 0xf000
        require(fileType in setOf(0, 0x4000, 0x8000)) { "ZIP links and special files are forbidden" }
        val nameEnd = offset + 46 + unsignedShort(offset + 28)
        val next = nameEnd + unsignedShort(offset + 30) + unsignedShort(offset + 32)
        require(next <= end)
        val name = bytes.decodeToString(offset + 46, nameEnd, throwOnInvalidSequence = true)
        validateEntryPath(name)
        require(names.add(name)) { "Duplicate extension archive path" }
        offset = next
    }
    require(offset == end)
    return names
}
