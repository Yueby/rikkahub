package me.rerere.rikkahub.enhancement.memory

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.export.ExportData
import me.rerere.rikkahub.data.export.MemorySerializer
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryBatchWrite
import me.rerere.rikkahub.data.repository.MemoryRepository
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val SCHEMA_VERSION = 1
internal const val MAX_MEMORY_BUNDLE_BYTES = 16 * 1024 * 1024
internal const val MAX_MEMORY_BUNDLE_ENTRIES = 1000

private val memoryJson = Json { prettyPrint = true }

@Serializable
internal enum class MemoryScope {
    @kotlinx.serialization.SerialName("global")
    GLOBAL,

    @kotlinx.serialization.SerialName("assistant")
    ASSISTANT,
}

@Serializable
internal data class ExportedMemoryEntry(val path: String, val content: String, val updatedAt: Long = 0)

// 上游读取 data.files，Ex 额外保留记忆库来源。流式编码避免为整份记忆再构造一棵 JSON 树。
@Serializable
private data class MemoryEnvelope(
    @Required val type: String = MemorySerializer.type,
    @Required val version: Int = 1,
    val data: MemoryExportBundle,
)

@Serializable
internal data class MemoryExportBundle(
    @Required val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: String,
    val sourceScope: MemoryScope?,
    val sourceAssistantName: String,
    val files: List<ExportedMemoryEntry>,
)

internal data class MemoryImportResult(
    val added: Int,
    val updated: Int,
    val unchanged: Int,
    val skipped: Int,
)

internal data class PlannedMemoryWrite(
    val path: String,
    val content: String,
    val updatedAt: Long,
    val expectedVersion: String,
    val isUpdate: Boolean,
)

internal data class MemoryImportPlan(
    val writes: List<PlannedMemoryWrite>,
    val unchanged: Int,
    val skipped: Int,
)

internal data class MemoryImportPreview(
    val counts: MemoryImportResult,
    val affectedPaths: List<String>,
    val plan: MemoryImportPlan,
)

@OptIn(ExperimentalSerializationApi::class)
internal fun encodeMemoryBundle(bundle: MemoryExportBundle): ByteArray {
    validateBundle(bundle)
    val output = object : ByteArrayOutputStream() {
        override fun write(value: Int) {
            require(size() < MAX_MEMORY_BUNDLE_BYTES) { "Memory bundle is too large" }
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length <= MAX_MEMORY_BUNDLE_BYTES - size()) { "Memory bundle is too large" }
            super.write(bytes, offset, length)
        }
    }
    memoryJson.encodeToStream(MemoryEnvelope(data = bundle), output)
    return output.toByteArray()
}

internal fun readMemoryBundle(input: InputStream): MemoryExportBundle {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val remaining = MAX_MEMORY_BUNDLE_BYTES - output.size()
        val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count == -1) break
        require(count <= remaining) { "Memory bundle is too large" }
        output.write(buffer, 0, count)
    }
    val json = output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    val root = memoryJson.parseToJsonElement(json).jsonObject
    val bundle = if ("type" !in root) {
        // 旧版 Ex 直接把记忆库放在根节点。
        memoryJson.decodeFromJsonElement<MemoryExportBundle>(root)
    } else {
        val archive = memoryJson.decodeFromJsonElement<ExportData>(root)
        require(archive.type == MemorySerializer.type && archive.version == 1) { "Unsupported memory archive" }
        if ("schemaVersion" in archive.data.jsonObject) {
            memoryJson.decodeFromJsonElement<MemoryExportBundle>(archive.data)
        } else {
            MemoryExportBundle(
                exportedAt = "",
                sourceScope = null,
                sourceAssistantName = "",
                files = MemorySerializer.decode(archive).map { ExportedMemoryEntry(it.path, it.content, it.updatedAt) },
            )
        }
    }
    return bundle.also(::validateBundle)
}

private fun validateBundle(bundle: MemoryExportBundle) {
    require(bundle.schemaVersion == SCHEMA_VERSION) { "Unsupported memory bundle version" }
    require(bundle.files.size <= MAX_MEMORY_BUNDLE_ENTRIES) { "Too many entries in memory bundle" }
}

internal fun previewImport(existing: List<MemoryFile>, bundle: MemoryExportBundle): MemoryImportPreview {
    val plan = planImport(existing, bundle)
    val additions = plan.writes.filterNot { it.isUpdate }
    val updates = plan.writes.filter { it.isUpdate }
    return MemoryImportPreview(
        counts = MemoryImportResult(
            added = additions.size,
            updated = updates.size,
            unchanged = plan.unchanged,
            skipped = plan.skipped,
        ),
        affectedPaths = additions.map { it.path } + updates.map { it.path },
        plan = plan,
    )
}

internal suspend fun importMemories(
    memoryRepository: MemoryRepository,
    targetMemoryId: String,
    bundle: MemoryExportBundle,
): MemoryImportResult = importMemories(
    memoryRepository = memoryRepository,
    targetMemoryId = targetMemoryId,
    plan = previewImport(memoryRepository.getFiles(targetMemoryId), bundle).plan,
)

internal suspend fun importMemories(
    memoryRepository: MemoryRepository,
    targetMemoryId: String,
    plan: MemoryImportPlan,
    shouldCommit: () -> Boolean = { true },
): MemoryImportResult {
    val writtenPaths = memoryRepository.batchWriteFiles(
        assistantId = targetMemoryId,
        shouldCommit = shouldCommit,
        writes = plan.writes.map {
            MemoryBatchWrite(
                path = it.path,
                content = it.content,
                ifVersion = it.expectedVersion,
                updatedAt = it.updatedAt,
            )
        },
    )
    val added = plan.writes.count { !it.isUpdate && it.path in writtenPaths }
    val updated = plan.writes.count { it.isUpdate && it.path in writtenPaths }
    val conflicted = plan.writes.size - (added + updated)
    return MemoryImportResult(
        added = added,
        updated = updated,
        unchanged = plan.unchanged,
        skipped = plan.skipped + conflicted,
    )
}

private fun planImport(existing: List<MemoryFile>, bundle: MemoryExportBundle): MemoryImportPlan {
    validateBundle(bundle)
    val existingByPath = existing.associateBy { it.path }
    val seen = mutableSetOf<String>()
    val additions = mutableListOf<PlannedMemoryWrite>()
    val updates = mutableListOf<PlannedMemoryWrite>()
    var unchanged = 0
    var skipped = 0
    for (entry in bundle.files) {
        val path = MemoryFile.normalizePath(entry.path)
        if (path == null || entry.content.length > MemoryRepository.MAX_IMPORT_BYTES ||
            entry.content.encodeToByteArray().size > MemoryRepository.MAX_IMPORT_BYTES || !seen.add(path)
        ) {
            skipped++
            continue
        }
        val current = existingByPath[path]
        when {
            current == null -> additions += PlannedMemoryWrite(
                path = path,
                content = entry.content,
                updatedAt = entry.updatedAt,
                expectedVersion = MemoryRepository.NEW_FILE_VERSION,
                isUpdate = false,
            )
            current.content == entry.content -> unchanged++
            else -> updates += PlannedMemoryWrite(
                path = path,
                content = entry.content,
                updatedAt = entry.updatedAt,
                expectedVersion = current.version,
                isUpdate = true,
            )
        }
    }
    return MemoryImportPlan(additions + updates, unchanged, skipped)
}
