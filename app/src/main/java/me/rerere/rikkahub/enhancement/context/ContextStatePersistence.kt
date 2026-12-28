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

@Serializable
internal data class MemoryInvalidationEpochs(
    val latestEpoch: Long = 0L,
    val libraryEpochs: Map<String, Long> = emptyMap(),
    val pathEpochs: Map<String, Map<String, Long>> = emptyMap(),
) {
    fun libraryEpoch(memoryId: String): Long = libraryEpochs[memoryId] ?: 0L

    fun pathEpoch(memoryId: String, path: String): Long = pathEpochs[memoryId]?.get(path) ?: 0L

    fun isEmpty(): Boolean = latestEpoch == 0L && libraryEpochs.isEmpty() && pathEpochs.isEmpty()
}

internal class ContextStatePersistence(
    private var baseDir: File? = null,
    private val maxPathEpochEntries: Int = MAX_PATH_EPOCH_ENTRIES,
) {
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
    private var epochs = MemoryInvalidationEpochs()
    private var epochsLoaded = false

    @Synchronized
    fun currentInvalidationEpoch(): Long = ensureEpochsLoaded().latestEpoch

    @Synchronized
    fun load(conversationId: String): Snapshot? {
        val file = fileFor(conversationId) ?: return null
        return pending[conversationId] ?: cache.getOrPut(conversationId) {
            if (!file.isFile) return@getOrPut Snapshot()
            val decoded = try {
                Json.decodeFromString<Snapshot>(file.readText())
            } catch (_: IllegalArgumentException) {
                file.delete()
                return@getOrPut Snapshot()
            } catch (_: IOException) {
                file.delete()
                return@getOrPut Snapshot()
            }
            reconcileSnapshot(decoded, ensureEpochsLoaded())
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
    fun recordMemoryInvalidation(memoryId: String, paths: Set<String>?) {
        val current = ensureEpochsLoaded()
        val nextEpoch = current.latestEpoch + 1L
        val updatedLibraries = current.libraryEpochs.toMutableMap()
        val updatedPaths = current.pathEpochs.mapValuesTo(mutableMapOf()) { (_, map) -> map.toMutableMap() }
        if (paths == null) {
            updatedLibraries[memoryId] = nextEpoch
            updatedPaths.remove(memoryId)
        } else {
            val libPaths = updatedPaths.getOrPut(memoryId) { mutableMapOf() }
            for (path in paths) {
                libPaths[path] = nextEpoch
            }
            foldOverflowPathEpochs(updatedLibraries, updatedPaths, maxPathEpochEntries)
        }
        epochs = MemoryInvalidationEpochs(
            latestEpoch = nextEpoch,
            libraryEpochs = updatedLibraries,
            pathEpochs = updatedPaths,
        )
        persistEpochs(epochs)
        reconcileLoadedSnapshots(epochs)
    }

    @Synchronized
    fun clear(conversationId: String?) {
        if (conversationId == null) {
            cache.clear()
            pending.clear()
            epochs = MemoryInvalidationEpochs()
            epochsLoaded = true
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

    private fun ensureEpochsLoaded(): MemoryInvalidationEpochs {
        if (epochsLoaded) return epochs
        epochsLoaded = true
        val file = epochsFile() ?: return epochs
        if (!file.isFile) return epochs
        epochs = try {
            Json.decodeFromString<MemoryInvalidationEpochs>(file.readText())
        } catch (_: IllegalArgumentException) {
            file.delete()
            MemoryInvalidationEpochs()
        } catch (_: IOException) {
            file.delete()
            MemoryInvalidationEpochs()
        }
        return epochs
    }

    private fun persistEpochs(manifest: MemoryInvalidationEpochs) {
        val dir = baseDir ?: return
        val file = File(dir, EPOCHS_FILE_NAME)
        val temp = File(dir, "${file.name}.tmp")
        try {
            dir.mkdirs()
            temp.writeText(Json.encodeToString(manifest))
            if (!temp.renameTo(file)) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: IOException) {
            temp.delete()
        }
    }

    private fun reconcileSnapshot(snapshot: Snapshot, currentEpochs: MemoryInvalidationEpochs): Snapshot {
        val anchors = snapshot.anchors ?: return snapshot
        if (currentEpochs.isEmpty()) return snapshot
        val updated = anchors.copyForUpdate()
        return if (reconcileMemoryAnchors(updated, currentEpochs)) {
            snapshot.copy(anchors = updated)
        } else {
            snapshot
        }
    }

    private fun reconcileLoadedSnapshots(currentEpochs: MemoryInvalidationEpochs) {
        if (currentEpochs.isEmpty()) return
        for (id in cache.keys.toList()) {
            val snapshot = cache[id] ?: continue
            val reconciled = reconcileSnapshot(snapshot, currentEpochs)
            if (reconciled !== snapshot) {
                cache[id] = reconciled
            }
        }
        for (id in pending.keys.toList()) {
            val snapshot = pending[id] ?: continue
            val reconciled = reconcileSnapshot(snapshot, currentEpochs)
            if (reconciled !== snapshot) {
                pending[id] = reconciled
                cache[id] = reconciled
            }
        }
    }

    private fun foldOverflowPathEpochs(
        libraryEpochs: MutableMap<String, Long>,
        pathEpochs: MutableMap<String, MutableMap<String, Long>>,
        maxEntries: Int,
    ) {
        val total = pathEpochs.values.sumOf { it.size }
        if (total <= maxEntries) return
        val entries = mutableListOf<Triple<String, String, Long>>()
        for ((memId, paths) in pathEpochs) {
            for ((path, epoch) in paths) {
                entries += Triple(memId, path, epoch)
            }
        }
        entries.sortBy { it.third }
        val overflowCount = total - maxEntries
        val touchedLibraries = mutableSetOf<String>()
        for (i in 0 until overflowCount) {
            val (memId, path, epoch) = entries[i]
            val libPaths = pathEpochs[memId]
            libPaths?.remove(path)
            if (libPaths != null && libPaths.isEmpty()) {
                pathEpochs.remove(memId)
            }
            libraryEpochs[memId] = maxOf(libraryEpochs[memId] ?: 0L, epoch)
            touchedLibraries += memId
        }
        for (memId in touchedLibraries) {
            val libEpoch = libraryEpochs[memId] ?: continue
            val libPaths = pathEpochs[memId] ?: continue
            libPaths.entries.removeIf { (_, epoch) -> epoch <= libEpoch }
            if (libPaths.isEmpty()) {
                pathEpochs.remove(memId)
            }
        }
    }

    private fun epochsFile(): File? = baseDir?.let { File(it, EPOCHS_FILE_NAME) }

    private fun fileFor(conversationId: String): File? =
        baseDir?.takeIf { safeId.matches(conversationId) }?.let {
            File(it, "${conversationId.encodeToByteArray().toHexString()}.json")
        }

    private fun stateFiles(): List<File> = baseDir?.listFiles().orEmpty().filter {
        it.isFile && it.extension == "json" && encodedId.matches(it.nameWithoutExtension)
    }

    companion object {
        val app = ContextStatePersistence()
        internal const val EPOCHS_FILE_NAME = "memory-invalidation-epochs.json"
        internal const val MAX_PATH_EPOCH_ENTRIES = 512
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
                app.cache.clear()
                app.pending.clear()
                app.epochs = MemoryInvalidationEpochs()
                app.epochsLoaded = false
            }
        }
    }
}
