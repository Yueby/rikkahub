package me.rerere.rikkahub.enhancement.settingsagent

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.enhancement.extensions.writeAtomically
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

@Serializable
data class SettingsSnapshotMeta(
    val id: String,
    val createdAt: Long,
    val source: String,
    val summary: String,
    val changedPaths: List<String>,
)

class SettingsSnapshotStore private constructor(private val rootDir: File, eagerLoad: Boolean) {
    constructor(rootDir: File) : this(rootDir, eagerLoad = true)

    private val mutationLock = Mutex()
    private val state = MutableStateFlow<List<SettingsSnapshotMeta>>(emptyList())
    private var loaded = false
    val snapshotsFlow = state.asStateFlow()

    init {
        if (eagerLoad) loadAndPruneIfNeeded()
    }

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) { loadAndPruneIfNeeded() }

    @Synchronized
    private fun loadAndPruneIfNeeded() {
        if (loaded) return
        prune()
        loaded = true
    }

    fun listSnapshots(): List<SettingsSnapshotMeta> {
        loadAndPruneIfNeeded()
        return state.value
    }

    @Synchronized
    fun capture(settings: Settings, source: String, summary: String, changedPaths: List<String>): SettingsSnapshotMeta {
        val meta = record(settings, source, summary, changedPaths)
        prune()
        return meta
    }

    @Synchronized
    private fun record(
        settings: Settings,
        source: String,
        summary: String,
        changedPaths: List<String>
    ): SettingsSnapshotMeta {
        loadAndPruneIfNeeded()
        require(!settings.init) { "Settings are still loading" }
        val latest = state.value.firstOrNull()?.createdAt ?: 0
        val meta = SettingsSnapshotMeta(
            Uuid.random().toString(),
            maxOf(System.currentTimeMillis(), latest + 1),
            source,
            summary,
            changedPaths.toList(),
        )
        val snapshot = Snapshot(meta, encodeSettingsJson(settings))
        file(meta.id).writeAtomically(JsonInstant.encodeToString(snapshot).encodeToByteArray())
        state.value = listOf(meta) + state.value
        return meta
    }

    @Synchronized
    fun readSnapshotSettings(id: String): Pair<SettingsSnapshotMeta, Settings>? {
        loadAndPruneIfNeeded()
        val target = file(id)
        if (!target.isFile) return null
        val snapshot = JsonInstant.decodeFromString<Snapshot>(target.readText())
        require(snapshot.meta.id == id) { "Invalid snapshot metadata" }
        return snapshot.meta to decodeSettingsStrict(snapshot.settings)
    }

    suspend fun restore(id: String, settingsStore: SettingsStore): Result<SettingsSnapshotMeta> =
        restore(id, settingsStore, isAgentRollback = false) { true }

    internal suspend fun restore(
        id: String,
        settingsStore: SettingsStore,
        isAgentRollback: Boolean = true,
        allowSensitiveWrites: () -> Boolean,
    ): Result<SettingsSnapshotMeta> = withContext(Dispatchers.IO) {
        try {
            val (meta, restored) = requireNotNull(readSnapshotSettings(id)) { "Snapshot does not exist" }
            val normalized = restored.normalized()
            updateWithSnapshot(settingsStore, "pre_rollback", "Before restoring snapshot ${meta.id}") { current ->
                if (isAgentRollback) validateEffectiveAgentSettings(current, normalized)
                val before = encodeSettingsJson(current)
                val after = encodeSettingsJson(normalized)
                if (!allowSensitiveWrites() && sensitiveSettingsChanged(before, after) != null) {
                    throw sensitiveWriteError()
                }
                SnapshotUpdate(normalized, before.keys.filter { before[it] != after[it] }.map { "/$it" }, Unit)
            }
            Result.success(meta)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal suspend fun <T> updateWithSnapshot(
        settingsStore: SettingsStore,
        source: String,
        summary: String,
        allowRetryOnConflict: Boolean = true,
        prepare: (Settings) -> SnapshotUpdate<T>,
    ): Pair<SettingsSnapshotMeta, T> = withContext(Dispatchers.IO) {
        mutationLock.withLock {
            repeat(3) {
                val before = settingsStore.awaitLoaded()
                val candidate = prepare(before)
                val snapshot = record(before, source, summary, candidate.paths)
                var applied = false
                try {
                    settingsStore.update { latest ->
                        if (latest !== before) throw SettingsChanged()
                        applied = true
                        candidate.settings
                    }
                    prune()
                    return@withLock snapshot to candidate.result
                } catch (_: SettingsChanged) {
                    delete(snapshot.id)
                    check(allowRetryOnConflict) {
                        "设置已发生并发变更，已中止按数字下标修改以防改错目标，请重新读取或改用 [id=...] 路径后再试"
                    }
                } catch (e: Exception) {
                    if (!applied) {
                        try {
                            delete(snapshot.id)
                        } catch (cleanup: Exception) {
                            e.addSuppressed(cleanup)
                        }
                    }
                    throw e
                }
            }
            error("Settings changed while preparing the snapshot. Try again.")
        }
    }

    @Synchronized
    fun delete(id: String): Boolean {
        loadAndPruneIfNeeded()
        val deleted = Files.deleteIfExists(file(id).toPath())
        state.value = state.value.filterNot { it.id == id }
        return deleted
    }

    @Synchronized
    fun clear() {
        loadAndPruneIfNeeded()
        snapshotFiles().forEach { Files.deleteIfExists(it.toPath()) }
        state.value = emptyList()
    }

    @Synchronized
    private fun prune() {
        val valid = readMetadata()
        val names = valid.mapTo(mutableSetOf()) { "${it.id}.json" }
        snapshotFiles().filterNot { it.name in names }.forEach { Files.deleteIfExists(it.toPath()) }
        valid.drop(MAX_SNAPSHOTS).forEach { Files.deleteIfExists(file(it.id).toPath()) }
        state.value = valid.take(MAX_SNAPSHOTS)
    }

    private fun file(id: String): File {
        require(Uuid.parse(id).toString() == id) { "Invalid snapshot ID" }
        return rootDir.resolve("$id.json")
    }

    private fun snapshotFiles() = rootDir.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }

    private fun readMetadata(): List<SettingsSnapshotMeta> =
        snapshotFiles().mapNotNull { file ->
            runCatching {
                JsonInstant.decodeFromString<Snapshot>(file.readText()).meta.takeIf { file(it.id) == file }
            }.getOrNull()
        }.sortedByDescending { it.createdAt }

    @Serializable
    private data class Snapshot(val meta: SettingsSnapshotMeta, val settings: JsonObject)

    companion object {
        private const val MAX_SNAPSHOTS = 20
        private val stores = ConcurrentHashMap<File, SettingsSnapshotStore>()

        internal fun deferred(rootDir: File) = SettingsSnapshotStore(rootDir, eagerLoad = false)

        fun forContext(context: Context): SettingsSnapshotStore = stores.computeIfAbsent(
            context.applicationContext.filesDir.resolve("settings_snapshots"),
        ) { deferred(it) }
    }
}

internal data class SnapshotUpdate<T>(val settings: Settings, val paths: List<String>, val result: T)

private class SettingsChanged : Exception()
