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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.enhancement.cards.CardDocumentBuilder
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class UpdateExtensionResult { UPDATED, UP_TO_DATE }

internal class ExtensionRevisionMismatch : IllegalArgumentException("Extension project changed. Read it again.")

class ExtensionRepository(
    private val rootDir: File,
    val storage: ExtensionStorage,
    allowFakeIp: () -> Boolean = { false },
) {
    private val lock = Mutex()
    private val imageGrantLock = Mutex()
    private val imageGrants = LinkedHashMap<ImageGrantKey, Map<String, Set<String>>>(16, 0.75f, true)
    private var imageGrantRevision = -1L
    private val installed = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensionsFlow = installed.asStateFlow()
    internal val runtime = ExtensionJsRuntime(storage, allowFakeIp = allowFakeIp, isCurrent = { it in installed.value })
    private var loaded = false

    suspend fun listInstalled(): List<InstalledExtension> = access {
        if (!loaded) refresh()
        installed.value
    }

    suspend fun project(id: String): InstalledExtension = access {
        requireNotNull(installedWithId(id)) { "Unknown extension: $id" }
    }

    // Keep grant/revision checks and the binding write in one critical section.
    // The callback must not re-enter this repository.
    internal suspend fun <T> withBindingSnapshot(block: suspend (List<InstalledExtension>) -> T): T = access {
        if (!loaded) refresh()
        block(installed.value)
    }

    suspend fun dependents(libraryId: String): List<InstalledExtension> =
        listInstalled().filter { libraryId in it.lockedLibraries }

    suspend fun authorizedCardImageUrls(extensionIds: Set<String>, conversationId: String?): Set<String> =
        authorizedCardImageUrlsByExtension(extensionIds, conversationId).values.flatten().toSet()

    internal suspend fun authorizedCardImageUrlsByExtension(
        extensionIds: Set<String>,
        conversationId: String?,
    ): Map<String, Set<String>> {
        if (extensionIds.isEmpty()) return emptyMap()
        val key = ImageGrantKey(extensionIds.toSet(), conversationId)
        return imageGrantLock.withLock {
            var revision: Long
            var snapshot: ImageGrantSnapshot
            do {
                revision = ExtensionMessageRenderer.revisionFlow.value
                if (revision != imageGrantRevision) {
                    imageGrants.clear()
                    imageGrantRevision = revision
                }
                imageGrants[key]?.let { return@withLock it }
                snapshot = loadImageGrants(key.extensionIds, key.conversationId)
            } while (revision != ExtensionMessageRenderer.revisionFlow.value)
            if (snapshot.complete) {
                imageGrants[key] = snapshot.grants
                if (imageGrants.size > MAX_IMAGE_GRANT_SNAPSHOTS) imageGrants.remove(imageGrants.keys.first())
            }
            snapshot.grants
        }
    }

    private data class ImageGrantKey(val extensionIds: Set<String>, val conversationId: String?)

    private data class ImageGrantSnapshot(val grants: Map<String, Set<String>>, val complete: Boolean)

    private suspend fun loadImageGrants(extensionIds: Set<String>, conversationId: String?): ImageGrantSnapshot {
        val extensions = try {
            selectInstalled(extensionIds, ExtensionCapability.RENDER)
        } catch (_: IOException) {
            return ImageGrantSnapshot(emptyMap(), complete = false)
        } catch (_: IllegalArgumentException) {
            return ImageGrantSnapshot(emptyMap(), complete = false)
        }
        var complete = true
        val grants = buildMap {
            for (extension in extensions) {
                val manifest = extension.manifest
                try {
                    val urls = storage.authorizedCardImageUrls(manifest.id, conversationId, manifest.permissions)
                    if (urls.isNotEmpty() && extension in installed.value) put(manifest.id, urls)
                } catch (_: IOException) {
                    complete = false
                } catch (_: IllegalArgumentException) {
                    complete = false
                }
            }
        }
        return ImageGrantSnapshot(grants, complete)
    }

    suspend fun previewImport(fileName: String, bytes: ByteArray): InstalledExtension = withContext(Dispatchers.IO) {
        readImport(fileName, bytes).frozen().also { validateProject(it) }
    }

    suspend fun previewFromUrl(url: String): InstalledExtension {
        val (name, bytes) = downloadExtension(url)
        return previewImport(name, bytes)
    }

    suspend fun importFromBytes(fileName: String, bytes: ByteArray): InstalledExtension {
        val preview = previewImport(fileName, bytes)
        val permissions = preview.manifest.permissions
        require(
            preview.lockedLibraries.isEmpty() &&
                (permissions == ExtensionPermissions() ||
                    (!preview.requiresZip && preview.manifest.moduleMode == ExtensionModuleMode.CLASSIC &&
                        permissions.allowedImageDomains.isEmpty() && !permissions.allowBackgroundHttp))
        ) { "请先确认扩展权限和锁定的依赖" }
        return installReviewed(preview, preview.contentDigest)
    }

    suspend fun installReviewed(preview: InstalledExtension, confirmedDigest: String): InstalledExtension = access {
        val candidate = preview.frozen()
        val manifest = candidate.manifest
        val existing = installedWithId(manifest.id)
        if (existing != null) {
            throw IllegalArgumentException("已存在同 ID 扩展「${existing.manifest.name}」（${manifest.id}），请先删除旧版本后再导入")
        }
        require(candidate.contentDigest == confirmedDigest) { "扩展内容已变化，请重新确认" }
        save(candidate.copy(
            installedAt = System.currentTimeMillis(),
            installationId = UUID.randomUUID().toString(),
            enabled = manifest.kind == ExtensionKind.SCRIPT && manifest.id !in readDisabled(),
        ))
    }

    suspend fun installFromUrl(url: String): InstalledExtension {
        val preview = previewFromUrl(url)
        require(preview.lockedLibraries.isEmpty() && preview.manifest.permissions == ExtensionPermissions()) {
            "请先确认扩展权限和锁定的依赖"
        }
        return installReviewed(preview, preview.contentDigest)
    }

    suspend fun updateReviewed(
        id: String,
        expectedRevision: String,
        preview: InstalledExtension,
        confirmedDigest: String,
    ): InstalledExtension = access {
        val current = requireNotNull(installedWithId(id)) { "Unknown extension: $id" }
        require(current.revision == expectedRevision) { "项目已变化，请重新载入后再编辑" }
        val candidate = preview.frozen()
        require(candidate.manifest.id == id && candidate.manifest.kind == current.manifest.kind)
        require(candidate.contentDigest == confirmedDigest) { "扩展内容已变化，请重新确认" }
        require(!current.requiresZip || candidate.requiresZip) { "项目更新需要保留多文件结构" }
        replaceProject(current, candidate)
    }

    private suspend fun replaceProject(current: InstalledExtension, candidate: InstalledExtension) =
        save(candidate.copy(
            installedAt = current.installedAt,
            installationId = current.installationId,
            enabled = current.enabled,
        ))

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
            val candidate = readImport(fileName, bytes)
            validateProject(candidate)
            val manifest = candidate.manifest
            require(manifest.id == id) { "更新包的扩展 ID 与当前扩展不一致" }
            require(manifest.kind == baseline.manifest.kind) { "扩展类型不一致" }
            if (candidate.contentDigest == baseline.contentDigest) {
                return@access UpdateExtensionResult.UP_TO_DATE
            }
            require(candidate.lockedLibraries == baseline.lockedLibraries) { "更新包更改了锁定依赖，请先确认" }
            require(!baseline.requiresZip || fileName.endsWith(".zip", ignoreCase = true)) { "项目更新需要 ZIP" }
            require(!manifest.permissions.addsGrantsComparedTo(baseline.manifest.permissions)) {
                "更新包请求了额外权限，请先检查并授权"
            }
            val added = manifest.capabilities - baseline.manifest.capabilities
            require(added.isEmpty()) { "Extension update requests new capabilities: ${added.joinToString()}" }
            replaceProject(baseline, candidate)
            UpdateExtensionResult.UPDATED
        }
    }

    suspend fun installSampleExtension(): InstalledExtension = access {
        installedWithId(SampleRpgExtension.manifest.id)
            ?: save(newProject(SampleRpgExtension.manifest, SampleRpgExtension.scriptSource, enabled = true))
    }

    suspend fun refreshSampleExtension(): InstalledExtension =
        upsertExtension(SampleRpgExtension.manifest, SampleRpgExtension.scriptSource)

    suspend fun createExtension(manifest: ExtensionManifest, source: String): InstalledExtension =
        createProject(manifest, source)

    private fun newProject(manifest: ExtensionManifest, source: String, enabled: Boolean) = InstalledExtension(
        manifest,
        enabled && manifest.kind == ExtensionKind.SCRIPT,
        source,
        System.currentTimeMillis(),
        installationId = UUID.randomUUID().toString(),
    )

    suspend fun createProject(
        manifest: ExtensionManifest,
        source: String,
        edit: ExtensionProjectEditor.() -> Unit = {},
    ): InstalledExtension = access {
        validateManifest(manifest)
        require(installedWithId(manifest.id) == null) { "Extension ID already exists: ${manifest.id}" }
        val initial = newProject(manifest, source, manifest.id !in readDisabled())
        val draft = ExtensionProjectEditor(initial, installed.value).apply(edit).finish()
        require(
            draft.manifest.permissions == manifest.permissions && draft.manifest.capabilities == manifest.capabilities
        )
        save(draft)
    }

    suspend fun mutateProject(
        id: String,
        expectedRevision: String,
        confirmedPermissions: ExtensionPermissions? = null,
        confirmedCapabilities: Set<ExtensionCapability>? = null,
        edit: ExtensionProjectEditor.() -> Unit,
    ): InstalledExtension = access {
        val current = requireNotNull(installedWithId(id)) { "Unknown extension: $id" }
        if (current.revision != expectedRevision) throw ExtensionRevisionMismatch()
        val draft = ExtensionProjectEditor(current, installed.value).apply(edit).finish()
        require(
            draft.manifest.permissions == current.manifest.permissions ||
                draft.manifest.permissions == confirmedPermissions
        ) { "请确认更改后的权限" }
        require(
            draft.manifest.capabilities == current.manifest.capabilities ||
                draft.manifest.capabilities == confirmedCapabilities
        ) { "请确认更改后的能力" }
        save(draft)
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
        save(existing.copy(scriptSource = newSource))
    }

    suspend fun upsertExtension(
        manifest: ExtensionManifest,
        source: String,
        enabled: Boolean? = null,
    ): InstalledExtension = upsertExtension(manifest.id, enabled) { manifest to source }

    internal suspend fun upsertExtension(
        id: String,
        enabled: Boolean? = null,
        confirmedGrantChanges: Boolean = false,
        build: (InstalledExtension?) -> Pair<ExtensionManifest, String>,
    ): InstalledExtension = access {
        val existing = installedWithId(id)
        val (manifest, source) = build(existing)
        require(manifest.id == id) { "Extension IDs disagree" }
        require(enabled != true || manifest.kind == ExtensionKind.SCRIPT) { "公共库不能单独启用" }
        if (existing == null) {
            save(newProject(manifest, source, enabled ?: (id !in readDisabled())))
        } else {
            require(manifest.kind == existing.manifest.kind && manifest.dependencies == existing.manifest.dependencies)
            require(confirmedGrantChanges || !manifest.addsGrantsComparedTo(existing.manifest)) {
                "更改扩展权限或能力需要确认"
            }
            save(existing.copy(manifest = manifest, scriptSource = source, enabled = enabled ?: existing.enabled))
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = access {
        require(extensionIdPattern.matches(id))
        val current = requireNotNull(installedWithId(id)) { "Unknown extension: $id" }
        require(!enabled || current.manifest.kind == ExtensionKind.SCRIPT) { "公共库不能单独启用" }
        if (enabled) validateCode(current)
        writeEnabled(id, enabled)
        refresh()
    }

    suspend fun delete(id: String, validate: ((InstalledExtension?) -> Unit)? = null) = access {
        if (validate != null) validate(installedWithId(id))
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

    internal suspend fun runReviewedTool(
        extension: InstalledExtension,
        name: String,
        args: JsonObject,
        conversationId: String?,
        assistantId: String?,
    ): String = access {
        val current = installedWithId(extension.manifest.id)
        if (current != extension) {
            """{"error":"Extension changed or was disabled. Request a new tool approval.","code":"stale_tool_approval"}"""
        } else {
            runtime.runTool(extension, name, args, conversationId, assistantId)
        }
    }

    internal suspend fun selected(ids: Set<String>, capability: ExtensionCapability): List<InstalledExtension> {
        if (ids.isEmpty()) return emptyList()
        return try {
            selectInstalled(ids, capability)
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private suspend fun selectInstalled(ids: Set<String>, capability: ExtensionCapability): List<InstalledExtension> =
        listInstalled().filter { it.enabled && it.manifest.id in ids && capability in it.manifest.capabilities }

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
        installed.value = Collections.unmodifiableList(extensions)
        loaded = true
        ExtensionMessageRenderer.invalidate()
    }

    private suspend fun validateCode(project: InstalledExtension) {
        runtime.validateSyntax(project)?.let { throw IllegalArgumentException(it) }
    }

    private suspend fun save(draft: InstalledExtension): InstalledExtension {
        val project = draft.frozen()
        validateProject(project)
        validateCode(project)
        val id = project.manifest.id
        val record = with(project) {
            PackageRecord(manifest, scriptSource, installedAt, files, directories, lockedLibraries, installationId)
        }
        val encoded = Json.encodeToString(record).encodeToByteArray(throwOnInvalidSequence = true)
        require(encoded.size <= MAX_EXTENSION_PACKAGE_BYTES) { "Extension package is too large" }
        val file = rootDir.resolve(id).resolve(PACKAGE_FILE)
        val changeEnabled = project.manifest.kind == ExtensionKind.SCRIPT && (id in readDisabled()) == project.enabled
        val previous = if (changeEnabled && project.enabled && file.isFile) {
            file.inputStream().use { it.readBounded(MAX_EXTENSION_PACKAGE_BYTES) }
        } else {
            null
        }
        currentCoroutineContext().ensureActive()
        val disableFirst = changeEnabled && !project.enabled
        if (disableFirst) writeEnabled(id, false)
        try {
            file.writeAtomically(encoded)
        } catch (failure: Exception) {
            if (disableFirst && installedWithId(id) != null) writeEnabled(id, true)
            throw failure
        }
        try {
            if (changeEnabled && project.enabled) writeEnabled(id, true)
        } catch (failure: Exception) {
            if (previous == null) Files.deleteIfExists(file.toPath()) else file.writeAtomically(previous)
            throw failure
        }
        val updated = installed.value.filterNot { it.manifest.id == id } + project
        installed.value = Collections.unmodifiableList(updated.sortedBy { it.manifest.id })
        ExtensionMessageRenderer.invalidate()
        return project
    }

    companion object {
        private const val PACKAGE_FILE = "package.json"
        private const val MAX_IMAGE_GRANT_SNAPSHOTS = 16
        private val repositories = ConcurrentHashMap<File, ExtensionRepository>()

        fun forContext(context: Context): ExtensionRepository {
            val files = context.applicationContext.filesDir
            return repositories.computeIfAbsent(files.resolve("extensions")) {
                ExtensionRepository(it, ExtensionStorage(files.resolve("extensions_kv"))) {
                    GlobalContext.getOrNull()?.getOrNull<SettingsStore>()?.settingsFlow?.value?.displaySetting?.let {
                        it.enableHtmlCards && it.allowHtmlCardExternalResources && it.allowHtmlCardFakeIp
                    } == true
                }
            }
        }
    }
}

@Serializable
internal data class PackageRecord(
    val manifest: ExtensionManifest,
    val source: String,
    val installedAt: Long,
    val files: Map<String, String> = emptyMap(),
    val directories: Set<String> = emptySet(),
    val lockedLibraries: Map<String, LockedLibrary> = emptyMap(),
    val installationId: String = installedAt.toString(),
) {
    fun installed(enabled: Boolean) = InstalledExtension(
        manifest,
        enabled && manifest.kind == ExtensionKind.SCRIPT,
        source,
        installedAt,
        files,
        directories,
        lockedLibraries,
        installationId,
    ).frozen()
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

internal fun decodeExtensionPackage(id: String, text: String): PackageRecord {
    val payload = Json.parseToJsonElement(text)
    val record = Json.decodeFromJsonElement<PackageRecord>(payload)
    require(record.manifest.id == id) { "Extension IDs disagree" }
    val manifest = record.manifest
    if ((payload as? JsonObject)?.keys == setOf("manifest", "source", "installedAt") &&
        manifest.kind == ExtensionKind.SCRIPT && manifest.moduleMode == ExtensionModuleMode.CLASSIC &&
        manifest.dependencies.isEmpty()
    ) {
        // Old records stored only the classic script body and allowed a larger manifest.
        validateEntryPath(manifest.entry)
        require(manifest.entry.endsWith(".js", ignoreCase = true))
        require(record.source.isNotBlank() && record.source.encodeToByteArray().size <= MAX_ENTRY_BYTES)
        val entry = runCatching { validateProjectPath(manifest.entry) }.fold(
            onSuccess = { manifest.entry },
            onFailure = { "main.js" },
        )
        val migrated = manifest.copy(entry = entry)
        validateManifest(migrated)
        return record.copy(manifest = migrated)
    }
    validateProject(record.installed(false))
    return record
}

const val MAX_ENTRY_BYTES = 256 * 1024
const val MAX_TOTAL_BYTES = 1024 * 1024
const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 128 * 1024
const val MAX_ENTRIES = 32
const val MAX_PROJECT_PATH_LENGTH = 512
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

private fun readImport(fileName: String, bytes: ByteArray): InstalledExtension {
    require(bytes.size <= importLimit(fileName)) { "扩展包过大" }
    return if (fileName.endsWith(".zip", ignoreCase = true)) readZip(bytes) else readScript(bytes)
}

internal fun validateExtensionExport(extension: InstalledExtension, fileName: String, bytes: ByteArray) {
    val parsed = readImport(fileName, bytes)
    validateProject(parsed)
    require(parsed == extension.copy(enabled = false, installedAt = 0, installationId = "0")) { "导出后扩展内容不一致" }
}

internal fun ExtensionManifest.addsGrantsComparedTo(previous: ExtensionManifest): Boolean =
    permissions.addsGrantsComparedTo(previous.permissions) || !previous.capabilities.containsAll(capabilities)

private fun ExtensionPermissions.addsGrantsComparedTo(previous: ExtensionPermissions): Boolean =
    (kv && !previous.kv) ||
        !previous.allowedDomains.containsAll(allowedDomains) ||
        !previous.allowedImageDomains.containsAll(allowedImageDomains) ||
        (allowBackgroundHttp && !previous.allowBackgroundHttp)

internal fun matchesAllowedImageDomain(host: String, pattern: String): Boolean {
    if (!pattern.startsWith("*.")) return host == pattern
    val suffix = pattern.removePrefix("*.")
    return host.endsWith(".$suffix") && host.length > suffix.length + 1
}

private fun isAllowedImageDomainPattern(pattern: String): Boolean {
    val host = pattern.removePrefix("*.")
    val labels = host.split('.')
    return pattern.length <= 253 && labels.size >= 2 && labels.all(domainLabel::matches) &&
        !labels.last().all(Char::isDigit) && host != "home.arpa" && !host.endsWith(".home.arpa") &&
        CardDocumentBuilder.isAllowedExternalResourceUrl("https://$host")
}

internal fun validateManifest(manifest: ExtensionManifest) {
    require(extensionIdPattern.matches(manifest.id)) { "Invalid extension ID" }
    require(manifest.name.isNotBlank() && manifest.version.isNotBlank())
    validateProjectPath(manifest.entry)
    require(manifest.entry.endsWith(".js", ignoreCase = true))
    if (manifest.kind == ExtensionKind.LIBRARY) {
        require(
            manifest.moduleMode == ExtensionModuleMode.ESM && manifest.dependencies.isEmpty() &&
                manifest.tools.isEmpty() && manifest.commands.isEmpty() && manifest.capabilities.isEmpty() &&
                manifest.permissions == ExtensionPermissions()
        ) { "公共库必须是无权限、无钩子、无依赖的 ES 模块" }
    }
    require(manifest.dependencies.isEmpty() || manifest.moduleMode == ExtensionModuleMode.ESM)
    require(manifest.dependencies.keys.all(extensionIdPattern::matches))
    require(manifest.tools.all { extensionToolNamePattern.matches(it.name) }) { "Invalid extension tool name" }
    require(manifest.tools.map { it.name }.distinct().size == manifest.tools.size) { "Duplicate tool name" }
    require(manifest.commands.all { extensionCommandPattern.matches(it.name) }) { "Invalid extension command name" }
    require(manifest.commands.map { it.name }.distinct().size == manifest.commands.size) { "Duplicate command name" }
    require(manifest.permissions.allowedDomains.all { domain ->
        domain.length <= 253 && domain.split('.').all(domainLabel::matches)
    }) { "Expected lowercase, exact domain names" }
    require(manifest.permissions.allowedImageDomains.all(::isAllowedImageDomainPattern)) {
        "Expected lowercase public image domains or leading wildcard patterns"
    }
}

private fun readScript(bytes: ByteArray): InstalledExtension {
    require(bytes.size <= MAX_ENTRY_BYTES)
    val source = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    val header = lineHeader.find(source) ?: blockHeader.find(source)
        ?: throw IllegalArgumentException("Missing @rikka-ext manifest header")
    return InstalledExtension(
        Json.decodeFromString<ExtensionManifest>(header.groupValues[1]),
        false,
        source.substring(header.range.last + 1),
        0,
    )
}

private fun validateEntryPath(name: String) {
    require('\\' !in name && ':' !in name && name.none(Char::isISOControl))
    require(name.removeSuffix("/").split('/').none { it.isEmpty() || it == "." || it == ".." }) {
        "Invalid extension archive path"
    }
}

private fun readZip(bytes: ByteArray): InstalledExtension {
    require(bytes.size <= MAX_ARCHIVE_BYTES) { "Extension archive is too large" }
    val names = readCentralDirectory(bytes)
    val entries = mutableMapOf<String, String>()
    var total = 0
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            require(entry.name in names && entry.name !in entries) { "Inconsistent extension archive" }
            val data = zip.readBounded(minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - total))
            require(!entry.isDirectory || data.isEmpty())
            total += data.size
            entries[entry.name] = data.decodeToString(throwOnInvalidSequence = true)
        }
    }
    require(entries.keys == names) { "Inconsistent extension archive" }
    fun takeTree(prefix: String): InstalledExtension {
        val manifest = Json.decodeFromString<ExtensionManifest>(
            requireNotNull(entries.remove(prefix + "manifest.json")) { "Missing ${prefix}manifest.json" }
        )
        validateManifest(manifest)
        val source = requireNotNull(entries.remove(prefix + manifest.entry)) { "Missing extension entry script" }
        val files = mutableMapOf<String, String>()
        val dirs = mutableSetOf<String>()
        for (name in entries.keys.filter { it.startsWith(prefix) }) {
            val path = name.removePrefix(prefix)
            val content = entries.remove(name)!!
            if (path.endsWith('/')) dirs.add(path.dropLast(1)) else files[path] = content
        }
        return InstalledExtension(manifest, false, source, 0, files, dirs)
    }
    val locks = entries.remove(LOCK_FILE)?.let { json ->
        val digests = Json.decodeFromString<Map<String, String>>(json)
        require(digests.isNotEmpty() && digests.keys.all(extensionIdPattern::matches))
        digests.mapValues { (id, digest) ->
            val library = takeTree("$LIBRARY_PREFIX$id/")
            LockedLibrary(library.manifest, library.scriptSource, digest, library.files, library.directories)
        }
    }.orEmpty()
    return takeTree("").copy(lockedLibraries = locks)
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
        require(name.length <= MAX_PROJECT_PATH_LENGTH + 80)
        validateEntryPath(name)
        require(names.add(name)) { "Duplicate extension archive path" }
        offset = next
    }
    require(offset == end)
    return names
}
