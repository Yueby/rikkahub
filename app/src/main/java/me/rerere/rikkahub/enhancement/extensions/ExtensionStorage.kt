package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

class ExtensionStorage(private val rootDir: File) {
    private val locks = Array(32) { Mutex() }
    private val conversationLocks = Array(32) { Mutex() }
    private val sessionsDir get() = rootDir.resolve("sessions")

    suspend fun deleteExtension(id: String) = clearExtension(id)

    suspend fun clearExtension(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock {
            Files.deleteIfExists(file(id).toPath())
            clearSessionFiles(id)
        }
    }

    suspend fun clearGlobalStorage(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock {
            Files.deleteIfExists(file(id).toPath())
            ExtensionMessageRenderer.invalidate()
        }
    }

    suspend fun clearSessionStorage(id: String) = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock { clearSessionFiles(id) }
    }

    suspend fun countSessionStorages(id: String): Int = withContext(Dispatchers.IO) {
        locks.lockFor(id).withLock { sessionFiles(id).count(File::isFile) }
    }

    private fun sessionFiles(id: String): Sequence<File> {
        val name = file(id).name
        return sessionsDir.listFiles().orEmpty().asSequence()
            .filter(File::isDirectory).map { it.resolve(name) }
    }

    private fun clearSessionFiles(id: String) {
        try {
            sessionFiles(id).forEach { Files.deleteIfExists(it.toPath()) }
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
        block: suspend (MutableMap<String, JsonElement>, MutableMap<String, JsonElement>?) -> T,
    ): T = withContext(Dispatchers.IO) {
        suspend fun update(): T = locks.lockFor(id).withLock {
            val globalFile = file(id)
            val sessionFile = conversationId?.let { sessionFile(id, it) }
            val global = read(globalFile)
            val session = sessionFile?.let(::read)
            val globalDraft = global.toMutableMap()
            val sessionDraft = session?.toMutableMap()
            val result = block(globalDraft, sessionDraft)
            val globalBytes = globalDraft.takeIf { it != global }?.encodeKv()
            val sessionBytes = sessionDraft?.takeIf { it != session }?.encodeKv()
            if (globalBytes != null) writeSnapshot(globalFile, globalDraft, globalBytes)
            if (sessionBytes != null) writeSnapshot(checkNotNull(sessionFile), checkNotNull(sessionDraft), sessionBytes)
            if (globalBytes != null || sessionBytes != null) ExtensionMessageRenderer.invalidate()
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
        const val MAX_KV_BYTES = 256 * 1024
        val prototypeKeys = setOf("__proto__", "prototype", "constructor")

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
