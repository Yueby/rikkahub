package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.enhancement.cards.publicCardImageUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

class ExtensionStorage(private val rootDir: File) {
    private val locks = Array(32) { Mutex() }
    private val conversationLocks = Array(32) { Mutex() }
    private val sessionsDir get() = rootDir.resolve(SESSIONS_DIRECTORY)

    suspend fun deleteExtension(id: String) = clearExtension(id)

    suspend fun clearExtension(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock {
            clearGlobalFiles(id)
            clearSessionFiles(id)
        }
    }

    suspend fun clearGlobalStorage(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock { clearGlobalFiles(id) }
    }

    private fun clearGlobalFiles(id: String) {
        try {
            Files.deleteIfExists(authorizedImagesFile(id).toPath())
            Files.deleteIfExists(file(id).toPath())
        } finally {
            ExtensionMessageRenderer.invalidate()
        }
    }

    suspend fun clearSessionStorage(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock { clearSessionFiles(id) }
    }

    suspend fun countSessionStorages(id: String): Int = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock {
            val imagesFileName = authorizedImagesFile(id).name
            sessionFiles(id).count { it.isFile || it.resolveSibling(imagesFileName).isFile }
        }
    }

    private fun sessionFiles(id: String): Sequence<File> {
        val name = file(id).name
        return sessionsDir.listFiles().orEmpty().asSequence()
            .filter(File::isDirectory).map { it.resolve(name) }
    }

    private fun clearSessionFiles(id: String) {
        try {
            val imagesFileName = authorizedImagesFile(id).name
            sessionFiles(id).forEach {
                Files.deleteIfExists(it.resolveSibling(imagesFileName).toPath())
                Files.deleteIfExists(it.toPath())
            }
        } finally {
            ExtensionMessageRenderer.invalidate()
        }
    }

    suspend fun clearConversation(conversationId: String) = withContext(Dispatchers.IO) {
        conversationLocks.lockFor(conversationId).withLock {
            val directory = sessionDirectory(conversationId)
            directory.listFiles().orEmpty().forEach { Files.deleteIfExists(it.toPath()) }
            directory.delete()
            ExtensionMessageRenderer.invalidate()
        }
    }

    suspend fun listEntries(id: String): Map<String, JsonElement> = readSnapshot(id).toSortedMap()

    suspend fun removeKey(id: String, key: String): Boolean = transaction(id) {
        it.remove(key) != null
    }

    internal suspend fun <T> transaction(
        id: String,
        block: suspend (MutableMap<String, JsonElement>) -> T,
    ): T = transactionWithSession(id, null) { global, _ -> block(global) }

    internal suspend fun <T> sessionTransaction(
        id: String,
        conversationId: String,
        block: suspend (MutableMap<String, JsonElement>) -> T,
    ): T = transactionWithSession(id, conversationId) { _, session -> block(checkNotNull(session)) }

    internal suspend fun <T> transactionWithSession(
        id: String,
        conversationId: String?,
        observedUrls: Set<String> = emptySet(),
        writtenGlobalKeys: Set<String> = emptySet(),
        useKv: Boolean = true,
        block: suspend (MutableMap<String, JsonElement>, MutableMap<String, JsonElement>?) -> T,
    ): T = withContext(Dispatchers.IO) {
        suspend fun update(): T = locks.lockFor(id).withLock {
            val globalFile = file(id)
            val sessionFile = conversationId?.let { sessionFile(id, it) }
            val global = if (useKv) read(globalFile) else JsonObject(emptyMap())
            val session = sessionFile?.takeIf { useKv }?.let(::read)
            val globalDraft = global.toMutableMap()
            val sessionDraft = session?.toMutableMap()
            val result = block(globalDraft, sessionDraft)
            val globalBytes = globalDraft.takeIf { it != global }?.encodeKv()
            val sessionBytes = sessionDraft?.takeIf { it != session }?.encodeKv()
            val globalImagesFile = authorizedImagesFile(id)
            val sessionImagesFile = conversationId?.let { authorizedImagesFile(id, it) }
            try {
                val canPromote = observedUrls.isNotEmpty() && writtenGlobalKeys.isNotEmpty()
                if (globalBytes != null || canPromote) {
                    val committed = if (globalBytes == null) {
                        global
                    } else {
                        Json.decodeFromString<JsonObject>(globalBytes.decodeToString())
                    }
                    val currentUrls = committed.imageUrls(maxPrimitives = MAX_GLOBAL_PRIMITIVES).toSet()
                    val existing = readImages(globalImagesFile)
                    val retained = existing.filter { it in currentUrls }
                    // Revoke before changing KV so a failed write cannot leave a grant that later reappears.
                    if (retained != existing) writeImages(globalImagesFile, retained)
                    if (globalBytes != null) writeSnapshot(globalFile, globalDraft, globalBytes)
                    if (sessionBytes != null) {
                        writeSnapshot(checkNotNull(sessionFile), checkNotNull(sessionDraft), sessionBytes)
                    }
                    if (canPromote) {
                        val written = JsonObject(committed.filterKeys { it in writtenGlobalKeys })
                            .imageUrls(maxPrimitives = MAX_GLOBAL_PRIMITIVES).toSet()
                        val promoted = observedUrls.filterTo(linkedSetOf()) { it in currentUrls && it in written }
                        val updated = recentImages(retained, promoted)
                        if (updated != retained) {
                            writeImages(globalImagesFile, updated)
                            ExtensionMessageRenderer.invalidate()
                        }
                    }
                } else if (sessionBytes != null) {
                    writeSnapshot(checkNotNull(sessionFile), checkNotNull(sessionDraft), sessionBytes)
                }
                if (sessionImagesFile != null && observedUrls.isNotEmpty()) {
                    val existing = readImages(sessionImagesFile)
                    val updated = recentImages(existing, observedUrls)
                    if (updated != existing) {
                        writeImages(sessionImagesFile, updated)
                        ExtensionMessageRenderer.invalidate()
                    }
                }
            } finally {
                if (globalBytes != null || sessionBytes != null) ExtensionMessageRenderer.invalidate()
            }
            result
        }
        if (conversationId == null) update() else conversationLocks.lockFor(conversationId).withLock { update() }
    }

    internal suspend fun readSnapshot(id: String): JsonObject = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock { read(file(id)) }
    }

    internal suspend fun readSessionSnapshot(id: String, conversationId: String): JsonObject =
        withContext(Dispatchers.IO) {
            conversationLocks.lockFor(conversationId).withLock {
                locks.lockFor(id).withLock { read(sessionFile(id, conversationId)) }
            }
        }

    internal suspend fun authorizedCardImageUrls(
        id: String,
        conversationId: String?,
        permissions: ExtensionPermissions,
    ): Set<String> = withContext(Dispatchers.IO) {
        suspend fun readAuthorized(): Set<String> = locks.lockFor(id).withLock {
            buildSet {
                if (conversationId != null) addAll(readImages(authorizedImagesFile(id, conversationId)))
                if (permissions.kv) {
                    val registered = readImages(authorizedImagesFile(id)).toSet()
                    if (registered.isEmpty() && permissions.allowedImageDomains.isEmpty()) return@buildSet
                    val global = read(file(id))
                    if (registered.isNotEmpty()) {
                        addAll(global.imageUrls(maxPrimitives = MAX_GLOBAL_PRIMITIVES).filter { it in registered })
                    }
                    if (permissions.allowedImageDomains.isNotEmpty()) {
                        fun addDomainGrants(snapshot: JsonObject) {
                            addAll(snapshot.imageUrls().take(MAX_DOMAIN_URLS).filter { url ->
                                val host = url.toHttpUrl().host
                                permissions.allowedImageDomains.any { matchesAllowedImageDomain(host, it) }
                            })
                        }
                        addDomainGrants(global)
                        if (conversationId != null) addDomainGrants(read(sessionFile(id, conversationId)))
                    }
                }
            }
        }
        if (conversationId == null) {
            readAuthorized()
        } else {
            conversationLocks.lockFor(conversationId).withLock { readAuthorized() }
        }
    }

    private fun authorizedImagesFile(id: String, conversationId: String? = null): File {
        val directory = if (conversationId == null) rootDir else sessionDirectory(conversationId)
        return directory.resolve(authorizedImagesFileName(id))
    }

    private fun readImages(file: File): List<String> = if (file.isFile &&
        file.length() <= MAX_AUTHORIZED_IMAGES_BYTES) {
        Json.decodeFromString<List<String>>(
            file.inputStream().use { it.readBounded(MAX_AUTHORIZED_IMAGES_BYTES) }.decodeToString()
        ).filter { it.length <= MAX_AUTHORIZED_IMAGE_URL_LENGTH }
    } else {
        emptyList()
    }

    private fun writeImages(file: File, urls: List<String>) {
        if (urls.isEmpty()) {
            Files.deleteIfExists(file.toPath())
        } else {
            file.writeAtomically(Json.encodeToString(urls).encodeToByteArray())
        }
    }

    private fun recentImages(existing: List<String>, observed: Set<String>): List<String> =
        (existing.filterNot { it in observed } + observed.filter { it.length <= MAX_AUTHORIZED_IMAGE_URL_LENGTH })
            .takeLast(MAX_AUTHORIZED_IMAGES)
            .let { candidates ->
                var remaining = MAX_AUTHORIZED_IMAGES_BYTES - 2 // JSON brackets
                var count = 0
                for (url in candidates.asReversed()) {
                    val bytes = Json.encodeToString(url).encodeToByteArray().size + if (count == 0) 0 else 1
                    if (bytes > remaining) break
                    remaining -= bytes
                    count++
                }
                candidates.takeLast(count)
            }

    private fun writeSnapshot(file: File, snapshot: Map<String, JsonElement>, bytes: ByteArray) {
        if (snapshot.isEmpty()) Files.deleteIfExists(file.toPath()) else file.writeAtomically(bytes)
    }

    private fun sessionFile(id: String, conversationId: String): File =
        sessionDirectory(conversationId).resolve(file(id).name)

    private fun sessionDirectory(conversationId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(conversationId.encodeToByteArray())
        return sessionsDir.resolve(digest.joinToString("") { "%02x".format(it) })
    }

    private fun read(file: File): JsonObject = if (file.exists()) {
        Json.decodeFromString<JsonObject>(
            file.inputStream().use { it.readBounded(MAX_KV_BYTES) }.decodeToString()
        ).withoutPrototypeKeys() as JsonObject
    } else {
        JsonObject(emptyMap())
    }

    private fun file(id: String): File {
        require(extensionIdPattern.matches(id))
        return rootDir.resolve("$id.json")
    }

    private fun Array<Mutex>.lockFor(id: String): Mutex = this[(id.hashCode() and Int.MAX_VALUE) % size]

    internal companion object {
        const val SESSIONS_DIRECTORY = "sessions"
        const val MAX_KV_BYTES = 256 * 1024
        private const val MAX_AUTHORIZED_IMAGES = 256
        internal const val MAX_AUTHORIZED_IMAGE_URL_LENGTH = 2048
        private const val MAX_AUTHORIZED_IMAGES_BYTES = 64 * 1024
        private const val MAX_GLOBAL_PRIMITIVES = 1024
        private const val MAX_DOMAIN_URLS = 512
        val prototypeKeys = setOf("__proto__", "prototype", "constructor")

        fun authorizedImagesFileName(id: String): String {
            require(extensionIdPattern.matches(id))
            return ".authorized-images-$id.json"
        }

        fun Map<String, JsonElement>.encodeKv(): ByteArray =
            JsonObject(this).withoutPrototypeKeys(maxDepth = 16).toString().encodeToByteArray().also {
                require(it.size <= MAX_KV_BYTES) { "Extension storage limit exceeded" }
            }

        fun JsonElement.withoutPrototypeKeys(depth: Int = 0, maxDepth: Int = 64): JsonElement {
            require(depth <= maxDepth) { "Extension storage value is nested too deeply" }
            return when (this) {
                is JsonObject -> JsonObject(
                    filterKeys { it !in prototypeKeys }.mapValues { it.value.withoutPrototypeKeys(depth + 1, maxDepth) }
                )
                is JsonArray -> JsonArray(map { it.withoutPrototypeKeys(depth + 1, maxDepth) })
                else -> this
            }
        }
    }
}

private fun JsonElement.imageUrls(maxPrimitives: Int = Int.MAX_VALUE): Sequence<String> =
    primitives().take(maxPrimitives).mapNotNull {
        if (it.isString && it.content.length <= ExtensionStorage.MAX_AUTHORIZED_IMAGE_URL_LENGTH) {
            publicCardImageUrl(it.content)?.takeIf { url ->
                url.length <=
                    ExtensionStorage.MAX_AUTHORIZED_IMAGE_URL_LENGTH
            }
        } else {
            null
        }
    }

private fun JsonElement.primitives(depth: Int = 0): Sequence<JsonPrimitive> = sequence {
    if (depth > 16) return@sequence
    when (val element = this@primitives) {
        is JsonPrimitive -> yield(element)
        is JsonObject -> element.values.forEach { yieldAll(it.primitives(depth + 1)) }
        is JsonArray -> element.forEach { yieldAll(it.primitives(depth + 1)) }
    }
}

internal fun File.writeAtomically(bytes: ByteArray, preservePermissions: Boolean = false) {
    val directory = checkNotNull(parentFile)
    directory.mkdirs()
    val temporary = File.createTempFile(".extension-", ".tmp", directory)
    try {
        temporary.writeBytes(bytes)
        if (preservePermissions && isFile && File.separatorChar == '/') {
            // 在移动前恢复原文件的权限，避免更新脚本时丢掉执行位或扩大授权。
            Files.setPosixFilePermissions(temporary.toPath(), Files.getPosixFilePermissions(toPath()))
        }
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= limit) { "Extension data exceeds $limit bytes" }
        output.write(buffer, 0, count)
    }
}
