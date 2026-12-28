package me.rerere.rikkahub.enhancement.context

import android.content.Context
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.FavoriteDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.ChatDraft
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FilesRepository
import me.rerere.rikkahub.service.ConversationSessionManager
import me.rerere.rikkahub.utils.JsonInstant
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

data class OrphanAttachment(
    val relativePath: String,
    val file: File,
    val sizeBytes: Long,
    val lastModified: Long,
    val managedId: Long?,
)

data class OrphanScanResult(
    val orphans: List<OrphanAttachment>,
    val scannedFiles: Int,
    val totalOrphanBytes: Long,
)

data class OrphanCleanResult(
    val deletedCount: Int,
    val freedBytes: Long,
    val failedCount: Int,
)

class AttachmentCleaner internal constructor(
    private val filesDir: File,
    private val hasFileReference: suspend (String) -> Boolean = { false },
    private val findManagedId: suspend (String) -> Long? = { null },
    private val deleteManaged: suspend (Long) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val fileUri: (File) -> String = { it.toURI().toASCIIString() },
    private val hasMessageReference: suspend (String) -> Boolean = hasFileReference,
    private val settingsReferencedText: suspend () -> String = { "" },
    private val favoriteReferencedText: suspend () -> List<String> = { emptyList() },
    private val liveReferencedText: () -> List<String> = ::readLiveReferences,
    private val memoryReferencedText: suspend () -> List<String> = { emptyList() },
    private val findReferencedInDb: suspend (Map<String, Set<String>>) -> Set<String> = { candidateTokensByKey ->
        candidateTokensByKey.filterValues { tokens ->
            tokens.any { token ->
                if (hasMessageReference === hasFileReference) {
                    hasFileReference(token)
                } else {
                    hasFileReference(token) || hasMessageReference(token)
                }
            }
        }.keys
    },
) {
    constructor(
        context: Context,
        filesRepository: FilesRepository,
        conversationRepository: ConversationRepository,
        settingsStore: SettingsStore,
        favoriteDAO: FavoriteDAO,
        messageNodeDAO: MessageNodeDAO,
    ) :
        this(
            filesDir = context.filesDir,
            hasFileReference = conversationRepository::hasFileReference,
            findManagedId = { filesRepository.getByPath(it)?.id },
            deleteManaged = { filesRepository.deleteById(it) },
            fileUri = { it.toUri().toString() },
            hasMessageReference = messageNodeDAO::hasFileReference,
            settingsReferencedText = {
                settingsStore.awaitLoaded()
                JsonInstant.encodeToString(settingsStore.settingsFlow.value)
            },
            favoriteReferencedText = {
                favoriteDAO.listAll().first().flatMap { listOfNotNull(it.snapshotJson, it.refJson, it.metaJson) }
            },
            memoryReferencedText = {
                // The DAO only exposes per-assistant queries. Include every row, even orphaned assistant IDs.
                val database = GlobalContext.get().get<AppDatabase>()
                database.openHelper.readableDatabase.query("SELECT path, content FROM memory_file").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(cursor.getString(0))
                            add(cursor.getString(1))
                        }
                    }
                }
            },
            findReferencedInDb = conversationRepository::findReferencedMessageTokens,
        )

    private data class ScanCandidate(
        val file: File,
        val relativePath: String,
        val modified: Long,
        val references: Set<String>,
    )

    private data class CleanCandidate(
        val orphan: OrphanAttachment,
        val directory: File,
        val references: Set<String>,
    )

    suspend fun settingsProtectedFileNames(folder: String): Set<String> = withContext(Dispatchers.IO) {
        val directory = checkedFolder(folder) ?: return@withContext emptySet()
        val settingsText = settingsReferencedText()
        val entries = directory.listFiles()
        if (entries == null) {
            if (!directory.exists()) return@withContext emptySet()
            throw IOException("Cannot list attachment folder: $folder")
        }
        entries.filter { file ->
            isDirectFile(file, directory) && referenceTokens(file, "$folder/${file.name}").any { token ->
                JsonInstant.encodeToString(token) in settingsText
            }
        }.mapTo(mutableSetOf()) { it.name }
    }

    suspend fun scanOrphans(
        folder: String = FileFolders.UPLOAD,
        minAgeMillis: Long = DEFAULT_GRACE_MILLIS,
    ): OrphanScanResult = withContext(Dispatchers.IO) {
        val directory = checkedFolder(folder)
        val files = if (directory == null || !directory.exists()) {
            emptyList()
        } else {
            val entries = directory.listFiles() ?: throw IOException("Cannot list attachment folder: $folder")
            entries.filter { isDirectFile(it, directory) }
        }
        val cutoff = cutoff(minAgeMillis)
        val drafts = readDrafts()
        val staticReferencedText = readStaticReferencedText()
            ?: return@withContext OrphanScanResult(emptyList(), files.size, 0)
        val referencedText = staticReferencedText + liveReferencedText()
        val candidates = buildList {
            for (file in files) {
                val modified = file.lastModified()
                val path = "$folder/${file.name}"
                if (modified <= 0 || modified >= cutoff) continue
                val references = referenceTokens(file, path)
                if (drafts.references(file) || references.appearIn(referencedText)) {
                    continue
                }
                add(ScanCandidate(file, path, modified, references))
            }
        }
        val dbReferencedPaths = if (candidates.isEmpty()) {
            emptySet()
        } else {
            findReferencedInDb(
                candidates.associate { candidate ->
                    candidate.relativePath to dbReferenceTokens(candidate.file, candidate.references)
                }
            )
        }
        val orphans = buildList {
            for (candidate in candidates) {
                if (candidate.relativePath in dbReferencedPaths) continue
                add(
                    OrphanAttachment(
                        relativePath = candidate.relativePath,
                        file = candidate.file,
                        sizeBytes = candidate.file.length(),
                        lastModified = candidate.modified,
                        managedId = findManagedId(candidate.relativePath),
                    )
                )
            }
        }
        OrphanScanResult(orphans, files.size, orphans.sumOf { it.sizeBytes })
    }

    suspend fun cleanOrphans(
        orphans: List<OrphanAttachment>,
        minAgeMillis: Long = DEFAULT_GRACE_MILLIS,
    ): OrphanCleanResult = withContext(Dispatchers.IO) {
        val cutoff = cutoff(minAgeMillis)
        val uniqueOrphans = orphans.distinctBy { it.relativePath }
        if (uniqueOrphans.isEmpty()) return@withContext OrphanCleanResult(0, 0L, 0)
        var deleted = 0
        var freed = 0L
        var failed = 0
        val validCandidates = buildList {
            for (orphan in uniqueOrphans) {
                val file = orphan.file
                try {
                    val directory = checkedFolder(orphan.relativePath.substringBefore('/'))
                    if (directory == null || orphan.relativePath != "${directory.name}/${file.name}" ||
                        !isDirectFile(file, directory) || !matchesScan(orphan, cutoff)
                    ) {
                        failed++
                        continue
                    }
                    add(CleanCandidate(orphan, directory, referenceTokens(file, orphan.relativePath)))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed++
                }
            }
        }
        if (validCandidates.isEmpty()) return@withContext OrphanCleanResult(deleted, freed, failed)

        val drafts = try {
            readDrafts()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext OrphanCleanResult(deleted, freed, failed + validCandidates.size)
        }
        val staticReferencedText = try {
            readStaticReferencedText()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext OrphanCleanResult(deleted, freed, failed + validCandidates.size)
        }
        if (drafts.unreadable || staticReferencedText == null) {
            return@withContext OrphanCleanResult(deleted, freed, failed + validCandidates.size)
        }

        val remainingCandidates = buildList {
            for (candidate in validCandidates) {
                if (drafts.references(candidate.orphan.file) || candidate.references.appearIn(staticReferencedText)) {
                    failed++
                } else {
                    add(candidate)
                }
            }
        }
        if (remainingCandidates.isEmpty()) return@withContext OrphanCleanResult(deleted, freed, failed)

        val dbReferencedPaths = try {
            findReferencedInDb(
                remainingCandidates.associate { candidate ->
                    candidate.orphan.relativePath to dbReferenceTokens(candidate.orphan.file, candidate.references)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext OrphanCleanResult(deleted, freed, failed + remainingCandidates.size)
        }

        for (candidate in remainingCandidates) {
            val orphan = candidate.orphan
            val file = orphan.file
            if (orphan.relativePath in dbReferencedPaths) {
                failed++
                continue
            }
            try {
                val managedId = findManagedId(orphan.relativePath)
                if (candidate.references.appearIn(liveReferencedText()) ||
                    !isDirectFile(file, candidate.directory) ||
                    !matchesScan(orphan, cutoff) ||
                    !file.delete()
                ) {
                    failed++
                    continue
                }
                deleted++
                freed += orphan.sizeBytes
                if (managedId != null) withContext(NonCancellable) { deleteManaged(managedId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        OrphanCleanResult(deleted, freed, failed)
    }

    private fun cutoff(minAgeMillis: Long): Long {
        require(minAgeMillis >= 0)
        return now() - minAgeMillis
    }

    private fun matchesScan(orphan: OrphanAttachment, cutoff: Long): Boolean {
        val modified = orphan.file.lastModified()
        return modified > 0 && modified < cutoff && modified == orphan.lastModified &&
            orphan.file.length() == orphan.sizeBytes
    }

    private fun checkedFolder(folder: String): File? {
        if (folder.isEmpty() || folder == "." || folder == ".." || folder == FileFolders.CHAT_DRAFTS ||
            folder in SNAPSHOT_FOLDERS ||
            '/' in folder || '\\' in folder
        ) {
            return null
        }
        val directory = filesDir.absoluteFile.resolve(folder)
        return directory.takeIf { it.canonicalFile == filesDir.canonicalFile.resolve(folder) }
    }

    private fun isDirectFile(file: File, directory: File?): Boolean =
        directory != null && file.isFile &&
            file.canonicalFile == filesDir.canonicalFile.resolve(directory.name).resolve(file.name) &&
            file.absoluteFile == directory.resolve(file.name)

    private fun referenceTokens(file: File, relativePath: String): Set<String> = setOf(
        file.name,
        relativePath,
        fileUri(file),
        file.absolutePath,
        file.toURI().toASCIIString().substringAfterLast('/'),
        URLEncoder.encode(file.name, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~"),
    )

    private fun dbReferenceTokens(file: File, references: Set<String>): Set<String> = buildSet(references.size + 2) {
        add(JsonInstant.encodeToString(fileUri(file)))
        add(JsonInstant.encodeToString(file.absolutePath))
        addAll(references)
    }

    private suspend fun readStaticReferencedText(): List<String>? {
        val references = favoriteReferencedText() + settingsReferencedText() + memoryReferencedText()
        val snapshots = try {
            SNAPSHOT_FOLDERS.flatMap { name ->
                val directory = filesDir.resolve(name)
                if (!directory.exists()) {
                    emptyList()
                } else {
                    val files = directory.listFiles() ?: return null
                    files.filter { it.name.endsWith(".json") || it.name.endsWith(".tmp") }.map { file ->
                        val raw = file.readText()
                        // Normalize JSON string escapes while retaining the original text for conservative matching.
                        raw + "\n" + JsonInstant.parseToJsonElement(raw).toString()
                    }
                }
            }
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        return references + snapshots
    }

    private fun Set<String>.appearIn(texts: List<String>): Boolean = any { token ->
        val escaped = JsonInstant.encodeToString(token).removeSurrounding("\"")
        texts.any { token in it || escaped in it }
    }

    private inner class DraftReferences(
        val urls: Set<String>,
        val rawDrafts: List<String>,
        val corruptDrafts: List<String>,
        val unreadable: Boolean,
    ) {
        fun references(file: File): Boolean {
            if (unreadable) return true
            val names = listOf(fileUri(file), file.absolutePath, file.name)
            return names.any { it in urls } ||
                rawDrafts.any { raw -> names.any { JsonInstant.encodeToString(it) in raw } } ||
                corruptDrafts.any { raw -> file.name in raw || names.first() in raw }
        }
    }

    private fun readDrafts(): DraftReferences {
        val directory = filesDir.resolve(FileFolders.CHAT_DRAFTS)
        val urls = mutableSetOf<String>()
        val rawDrafts = mutableListOf<String>()
        val corruptDrafts = mutableListOf<String>()
        fun result(unreadable: Boolean) = DraftReferences(urls, rawDrafts, corruptDrafts, unreadable)
        if (!directory.exists()) return result(false)
        val drafts = directory.listFiles { file -> file.name.endsWith(".json") || file.name.endsWith(".json.tmp") }
            ?: return result(true)
        for (file in drafts) {
            val raw = try {
                file.readText()
            } catch (_: IOException) {
                return result(true)
            }
            val draft = runCatching { JsonInstant.decodeFromString<ChatDraft>(raw) }.getOrNull()
            if (draft != null) {
                urls += draft.ownedFileUrls()
                rawDrafts += raw
            } else {
                corruptDrafts += raw
                corruptDrafts += runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            }
        }
        return result(false)
    }

    companion object {
        const val DEFAULT_GRACE_MILLIS = 10L * 60 * 1000
        private val SNAPSHOT_FOLDERS = setOf("settings_snapshots", "settings_agent_snapshots")
    }
}

internal fun readLiveReferences(): List<String> =
    ConversationSessionManager.liveSessionsSnapshot().flatMap { session ->
        val parts = synchronized(session) {
            // Inbox dispatch holds this monitor while moving a message into submittingMessage.
            val queued = session.inbox.state.value.messages
            val submitting = session.submittingMessage
            val conversation = session.state.value
            conversation.messageNodes.flatMap { node -> node.messages.flatMap { it.parts } } +
                queued.flatMap { it.parts } + submitting?.parts.orEmpty()
        }
        // The serialized parts cover the URLs exposed by Conversation.files, including nested tool outputs.
        parts.map { JsonInstant.encodeToString(it) }
    }
