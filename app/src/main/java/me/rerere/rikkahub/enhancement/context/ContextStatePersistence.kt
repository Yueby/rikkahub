package me.rerere.rikkahub.enhancement.context

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

internal class ContextStatePersistence(private var baseDir: File? = null) {
    @Serializable
    internal data class Snapshot(
        val anchors: ConversationAnchorStore.ConversationState? = null,
        val pruningWatermark: Uuid? = null,
    )

    private val cache = object : LinkedHashMap<String, Snapshot>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Snapshot>?) = size > 64
    }
    private val pending = mutableMapOf<String, Snapshot>()
    private var flushScheduled = false

    @Synchronized
    fun load(conversationId: String): Snapshot? {
        val file = fileFor(conversationId) ?: return null
        return pending[conversationId] ?: cache.getOrPut(conversationId) {
            if (!file.isFile) return@getOrPut Snapshot()
            try {
                Json.decodeFromString<Snapshot>(file.readText())
            } catch (_: IllegalArgumentException) {
                file.delete()
                Snapshot()
            } catch (_: IOException) {
                file.delete()
                Snapshot()
            }
        }
    }

    @Synchronized
    fun save(conversationId: String, snapshot: Snapshot) {
        if (fileFor(conversationId) == null) return
        cache[conversationId] = snapshot
        pending[conversationId] = snapshot
        if (!flushScheduled) {
            flushScheduled = true
            writer.schedule({ flushScheduledWrites() }, 100, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    private fun flushScheduledWrites() {
        flushScheduled = false
        flush()
    }

    @Synchronized
    fun flush() {
        flush(discardOnFailure = false)
    }

    private fun flush(discardOnFailure: Boolean) {
        if (pending.isEmpty()) return
        val entries = pending.iterator()
        while (entries.hasNext()) {
            val (id, snapshot) = entries.next()
            val file = fileFor(id) ?: continue
            val temp = File(file.parentFile, "${file.name}.tmp")
            try {
                file.parentFile?.mkdirs()
                temp.writeText(Json.encodeToString(snapshot))
                if (!temp.renameTo(file)) {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                entries.remove()
            } catch (_: IOException) {
                temp.delete()
                // A failed deletion rewrite must not leave a snapshot containing removed memory.
                if (discardOnFailure) file.delete()
            }
        }
        stateFiles()
            .sortedByDescending { it.lastModified() }
            .drop(128)
            .forEach { it.delete() }
    }

    @Synchronized
    fun updateAllAnchors(update: (ConversationAnchorStore.ConversationState) -> Boolean) {
        val ids = stateFiles().mapTo(mutableSetOf()) { it.nameWithoutExtension.hexToByteArray().decodeToString() }
        ids.addAll(cache.keys)
        ids.addAll(pending.keys)
        ids.forEach { id ->
            val snapshot = load(id) ?: return@forEach
            val anchors = snapshot.anchors?.copyForUpdate() ?: return@forEach
            if (update(anchors)) {
                save(id, snapshot.copy(anchors = anchors))
            }
        }
        flush(discardOnFailure = true)
    }

    @Synchronized
    fun clear(conversationId: String?) {
        if (conversationId == null) {
            cache.clear()
            pending.clear()
            baseDir?.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        } else {
            cache.remove(conversationId)
            pending.remove(conversationId)
            fileFor(conversationId)?.let { file ->
                file.delete()
                File(file.parentFile, "${file.name}.tmp").delete()
            }
        }
    }

    private fun fileFor(conversationId: String): File? =
        baseDir?.takeIf { safeId.matches(conversationId) }?.let {
            File(it, "${conversationId.encodeToByteArray().toHexString()}.json")
        }

    private fun stateFiles(): List<File> = baseDir?.listFiles().orEmpty().filter {
        it.isFile && it.extension == "json" && encodedId.matches(it.nameWithoutExtension)
    }

    companion object {
        val app = ContextStatePersistence()
        private val safeId = Regex("[a-zA-Z0-9_-]{1,120}")
        private val encodedId = Regex("(?:[0-9a-f]{2}){1,120}")
        private val writer by lazy {
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "ContextStatePersistence").apply { isDaemon = true }
            }
        }

        fun clearAfterRestore(baseDir: File) {
            if (!baseDir.exists()) return
            if (!baseDir.deleteRecursively() || baseDir.exists()) {
                throw IOException("Failed to clear context state directory: ${baseDir.path}")
            }
        }

        fun init(baseDir: File?) {
            synchronized(app) {
                app.baseDir = baseDir
            }
        }
    }
}
