package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity
import me.rerere.rikkahub.data.repository.FakeMemoryDAO
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid

class ContextStatePersistenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val conversationId = "conversation"
    private val messages = listOf(
        UIMessage.user("<image_file_ocr>photo</image_file_ocr>"),
        UIMessage.assistant("reply"),
        UIMessage.user("follow-up"),
    )

    @Test
    fun restoresAnchorsScopesDepthAndWatermarkAfterRestart() {
        val initial = ContextStatePersistence(folder.root)
        val anchors = seed(initial)
        val expected = anchors.apply(conversationId, messages)
        assertEquals(1, watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1))
        initial.flush()

        val restarted = ContextStatePersistence(folder.root)
        val stored = checkNotNull(restarted.load(conversationId)?.anchors)
        assertEquals("assistant", stored.assistantScope)
        assertEquals(
            mapOf(
                AnchorSlot.MEMORY_STATE to "library|state",
                AnchorSlot.MEMORY_RECALL to "library|recall",
                AnchorSlot.LOREBOOK_DYNAMIC to "lorebook",
            ),
            stored.slotScopes,
        )
        val restored = ConversationAnchorStore(persistence = restarted)
        restored.ensureAssistantScope(conversationId, "assistant")
        restored.ensureSlotScope(conversationId, AnchorSlot.MEMORY_STATE, "library|state")
        restored.ensureSlotScope(conversationId, AnchorSlot.MEMORY_RECALL, "library|recall")
        restored.ensureSlotScope(conversationId, AnchorSlot.LOREBOOK_DYNAMIC, "lorebook")
        assertEquals(expected, restored.apply(conversationId, messages))
        assertTrue(restored.isTurnFrozen(conversationId, messages, AnchorSlot.MEMORY_STATE))
        assertEquals(setOf("recall"), restored.activeDedupKeys(conversationId, AnchorSlot.MEMORY_RECALL))
        assertEquals(setOf("lore"), restored.activeDedupKeys(conversationId, AnchorSlot.LOREBOOK_DYNAMIC))
        assertEquals(1, restored.resolveTurnDepthIndex(conversationId, messages, "depth", 0))
        assertEquals(1, watermarks(restarted, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))

        restored.ensureSlotScope(conversationId, AnchorSlot.MEMORY_RECALL, "different library")
        assertTrue(restored.activeDedupKeys(conversationId, AnchorSlot.MEMORY_RECALL).isEmpty())
        assertEquals(setOf("lore"), restored.activeDedupKeys(conversationId, AnchorSlot.LOREBOOK_DYNAMIC))
        restored.ensureAssistantScope(conversationId, "different assistant")
        assertEquals(messages, restored.apply(conversationId, messages))
    }

    @Test
    fun snapshotCopiesMutateWithoutChangingDisk() {
        val initial = ContextStatePersistence(folder.root)
        val expected = seed(initial).apply(conversationId, messages)
        watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1)
        initial.flush()

        val restarted = ContextStatePersistence(folder.root)
        val copy = ConversationAnchorStore(persistence = restarted).snapshotCopy(conversationId)
        val watermarkCopy = watermarks(restarted).snapshotCopy(conversationId)
        assertEquals(expected, copy.apply(conversationId, messages))
        assertEquals(1, watermarkCopy.resolveEffectiveCutoff(conversationId, messages, 2))
        copy.ensureAssistantScope(conversationId, "different assistant")
        watermarkCopy.clear(conversationId)
        assertEquals(messages, copy.apply(conversationId, messages))
        assertEquals(0, watermarkCopy.resolveEffectiveCutoff(conversationId, messages.drop(1), 1))
        restarted.flush()

        val restored = ContextStatePersistence(folder.root)
        assertEquals(expected, ConversationAnchorStore(persistence = restored).apply(conversationId, messages))
        assertEquals(1, watermarks(restored, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))
    }

    @Test
    fun corruptJsonIsDiscardedAndReplacedOnNextChange() {
        val initial = ContextStatePersistence(folder.root)
        seed(initial)
        initial.flush()
        val file = folder.root.listFiles()!!.single()
        file.writeText("{broken JSON")

        val restarted = ContextStatePersistence(folder.root)
        assertEquals(messages, ConversationAnchorStore(persistence = restarted).apply(conversationId, messages))
        assertFalse(file.exists())
        val expected = seed(restarted).apply(conversationId, messages)
        restarted.flush()
        val restored = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
        assertEquals(expected, restored.apply(conversationId, messages))
    }

    @Test
    fun invalidationUpdatesUnloadedConversationsOnDisk() {
        val initial = ContextStatePersistence(folder.root)
        seed(initial)
        seed(initial, id = "other", library = "different-library")
        watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1)
        initial.flush()

        val restarted = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
        restarted.invalidateMemoryPath("library", "/deleted.md")
        val afterPath = ContextStatePersistence(folder.root)
        val restored = ConversationAnchorStore(persistence = afterPath)
        val pathResult = restored.apply(conversationId, messages).last().toText()
        assertFalse("deleted state" in pathResult)
        assertTrue("recall" in pathResult)
        assertTrue("deleted state" in restored.apply("other", messages).last().toText())
        assertEquals(1, watermarks(afterPath, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))

        ConversationAnchorStore(persistence = ContextStatePersistence(folder.root)).invalidateMemoryLibrary("library")
        val afterLibrary = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
        val libraryResult = afterLibrary.apply(conversationId, messages).last().toText()
        assertFalse("recall" in libraryResult)
        assertTrue("lore" in libraryResult)
        assertTrue("recall" in afterLibrary.apply("other", messages).last().toText())
    }

    @Test
    fun restartImmediatelyAfterRoomCommitCannotRecoverDeletedMemory() = runBlocking {
        val app = ContextStatePersistence.app
        ContextStatePersistence.init(folder.root)
        try {
            val store = seed(app)
            app.flush()
            val oldRead = store.beginMemoryRead("library")
            val copy = store.snapshotCopy(conversationId)
            val backing = FakeMemoryDAO()
            backing.upsertFile(MemoryFileEntity("library", "/deleted.md"))
            val repository = MemoryRepository(object : MemoryDAO by backing {
                override suspend fun deleteFile(assistantId: String, path: String) {
                    backing.deleteFile(assistantId, path)
                    // The coroutine has not yet returned to the repository to publish the manifest.
                    assertTrue(folder.root.resolve(ContextStatePersistence.PENDING_EPOCHS_FILE_NAME).isFile)
                    val restarted = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
                    assertMemoryAnchorsCleared(restarted, conversationId)
                    assertFalse("deleted state" in copy.apply(conversationId, messages).last().toText())
                    store.syncSnapshot(
                        conversationId,
                        messages,
                        AnchorSlot.MEMORY_STATE,
                        "in flight",
                        scopeKey = "library|state",
                        sourcePaths = setOf(path),
                    )
                }
            })
            assertEquals(MemoryWriteResult.Success(null), repository.deleteFile("library", "/deleted.md"))
            assertFalse(folder.root.resolve(ContextStatePersistence.PENDING_EPOCHS_FILE_NAME).exists())
            store.syncSnapshot(
                conversationId,
                messages,
                AnchorSlot.MEMORY_STATE,
                "old read",
                scopeKey = "library|state",
                sourcePaths = setOf("/deleted.md"),
                memoryRead = oldRead,
            )
            store.appendDeduped(
                conversationId,
                messages + UIMessage.user("next"),
                AnchorSlot.MEMORY_RECALL,
                listOf("late"),
                { it },
                100,
                "library|recall",
                memoryRead = oldRead,
            ) { _, _ -> RenderedAnchor("late", setOf("late"), setOf("/deleted.md")) }
            app.flush()
            val restored = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
            val text = restored.apply(conversationId, messages).last().toText()
            assertFalse("in flight" in text || "old read" in text || "deleted state" in text)
            assertEquals(setOf("recall"), store.activeDedupKeys(conversationId, AnchorSlot.MEMORY_RECALL))
            assertTrue("recall" in text && "lore" in text)
        } finally {
            ContextStatePersistence.init(null)
        }
    }

    @Test
    fun overlappingInvalidationsKeepMarkerThroughFlushUntilLastWriterFinishes() {
        val persistence = ContextStatePersistence(folder.root)
        val store = seed(persistence)
        persistence.flush()
        val marker = folder.root.resolve(ContextStatePersistence.PENDING_EPOCHS_FILE_NAME)
        store.beginMemoryInvalidation("library", setOf("/deleted.md"))
        store.beginMemoryInvalidation("library", setOf("/kept.md"))
        persistence.finishMemoryInvalidation("library")
        store.ensureAssistantScope("another", "assistant")
        persistence.flush()
        assertTrue(marker.isFile)
        assertMemoryAnchorsCleared(
            ConversationAnchorStore(persistence = ContextStatePersistence(folder.root)),
            conversationId
        )
        persistence.finishMemoryInvalidation("library")
        assertFalse(marker.exists())
        val restored = ContextStatePersistence(folder.root)
        assertEquals(1L, restored.currentMemoryEpochs().pathEpoch("library", "/deleted.md"))
        assertEquals(2L, restored.currentMemoryEpochs().pathEpoch("library", "/kept.md"))
        assertMemoryAnchorsCleared(ConversationAnchorStore(persistence = restored), conversationId)
    }

    @Test
    fun failedEpochPublicationRejectsOldMemoryAcrossRestartAndRecovery() {
        val initial = ContextStatePersistence(folder.root)
        val store = seed(initial)
        seed(initial, id = "unloaded")
        watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1)
        store.invalidateMemoryPath("other-library", "/unrelated.md")
        initial.flush()

        val manifest = folder.root.resolve(ContextStatePersistence.EPOCHS_FILE_NAME)
        val previousManifest = manifest.readText()
        val compressionCopy = store.snapshotCopy(conversationId)
        val blockedTemp = folder.newFolder("${manifest.name}.tmp")
        store.invalidateMemoryPath("library", "/deleted.md")
        assertEquals(previousManifest, manifest.readText())
        assertMemoryAnchorsCleared(store, conversationId)
        assertMemoryAnchorsCleared(compressionCopy, conversationId)

        val restarted = ContextStatePersistence(folder.root)
        val restored = ConversationAnchorStore(persistence = restarted)
        assertMemoryAnchorsCleared(restored, conversationId)
        assertMemoryAnchorsCleared(restored, "unloaded")
        assertEquals(1, watermarks(restarted, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))
        assertEquals(1, restored.resolveTurnDepthIndex(conversationId, messages, "depth", 0))

        assertTrue(blockedTemp.delete())
        assertTrue(restored.syncSnapshot(
            conversationId,
            messages,
            AnchorSlot.MEMORY_STATE,
            "fresh memory",
            scopeKey = "library|state",
            sourcePaths = setOf("/deleted.md"),
        ))
        restarted.flush()

        val recovered = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
        assertTrue("fresh memory" in recovered.apply(conversationId, messages).last().toText())
        assertMemoryAnchorsCleared(recovered, "unloaded")
    }

    @Test
    fun corruptManifestKeepsPersistedNonMemoryContextUsableAcrossRestarts() {
        val initial = ContextStatePersistence(folder.root)
        val store = seed(initial)
        watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1)
        store.invalidateMemoryPath("other-library", "/unrelated.md")
        initial.flush()

        val manifest = folder.root.resolve(ContextStatePersistence.EPOCHS_FILE_NAME)
        for (corrupt in listOf("{broken JSON", "{}")) {
            manifest.writeText(corrupt)
            repeat(2) {
                val restarted = ContextStatePersistence(folder.root)
                val restored = ConversationAnchorStore(persistence = restarted)
                assertMemoryAnchorsCleared(restored, conversationId)
                assertEquals(
                    1,
                    watermarks(restarted, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2)
                )
                assertEquals(1, restored.resolveTurnDepthIndex(conversationId, messages, "depth", 0))
            }
        }
    }

    private fun assertMemoryAnchorsCleared(store: ConversationAnchorStore, id: String) {
        val text = store.apply(id, messages).last().toText()
        assertFalse("deleted state" in text)
        assertFalse("recall" in text)
        assertTrue("lore" in text)
        assertFalse(store.isTurnFrozen(id, messages, AnchorSlot.MEMORY_STATE))
        assertFalse(store.isTurnFrozen(id, messages, AnchorSlot.MEMORY_RECALL))
        assertTrue(store.activeDedupKeys(id, AnchorSlot.MEMORY_RECALL).isEmpty())
    }

    @Test
    fun memoryRepositoryInvalidatesDiskSnapshotsOffTheCallerThreadBeforeReturning() = runBlocking {
        val initial = ContextStatePersistence(folder.root)
        seed(initial)
        initial.flush()

        val caller = Thread.currentThread()
        val ioThreads = CopyOnWriteArrayList<Thread>()
        val scanThreads = CopyOnWriteArrayList<Thread>()
        val monitoredDirectory = object : File(folder.root.path) {
            override fun mkdirs(): Boolean {
                ioThreads += Thread.currentThread()
                return super.mkdirs()
            }

            override fun listFiles(): Array<File>? {
                scanThreads += Thread.currentThread()
                return super.listFiles()
            }
        }
        val repository = MemoryRepository(object : MemoryDAO {
            override fun getFilesOfAssistantFlow(assistantId: String) = flowOf(emptyList<MemoryFileEntity>())
            override suspend fun getFilesOfAssistant(assistantId: String) = emptyList<MemoryFileEntity>()
            override suspend fun getFile(assistantId: String, path: String) = MemoryFileEntity(assistantId, path)
            override suspend fun upsertFile(file: MemoryFileEntity) = Unit
            override suspend fun upsertFiles(files: List<MemoryFileEntity>) = Unit
            override suspend fun deleteFile(assistantId: String, path: String) = Unit
            override suspend fun deleteFilesOfAssistant(assistantId: String) = Unit
        })
        ContextStatePersistence.init(monitoredDirectory)
        try {
            repository.deleteFile("library", "/deleted.md")
            assertTrue(ioThreads.isNotEmpty())
            assertTrue(ioThreads.none { it === caller })
            assertTrue(scanThreads.isEmpty())
            val afterPath = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
            assertFalse("deleted state" in afterPath.apply(conversationId, messages).last().toText())

            ioThreads.clear()
            repository.deleteFilesOfAssistant("library")
            assertTrue(ioThreads.isNotEmpty())
            assertTrue(ioThreads.none { it === caller })
            assertTrue(scanThreads.isEmpty())
            val afterLibrary = ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
            assertFalse("recall" in afterLibrary.apply(conversationId, messages).last().toText())
        } finally {
            ConversationContextAnchors.defaultStore.clear(conversationId)
            ContextStatePersistence.init(null)
        }
    }

    @Test
    fun clearDeletesSnapshotAndCancelsPendingWrite() {
        val initial = ContextStatePersistence(folder.root)
        val anchors = seed(initial)
        val watermarks = watermarks(initial)
        watermarks.resolveEffectiveCutoff(conversationId, messages, 1)
        initial.flush()
        val file = folder.root.listFiles()!!.single()
        assertTrue(file.exists())
        anchors.clearSlot(conversationId, AnchorSlot.MEMORY_STATE)
        anchors.clear(conversationId)
        initial.flush()
        assertFalse(file.exists())
        assertEquals(0, watermarks(initial, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))
    }

    @Test
    fun unsafeConversationIdStaysInMemory() {
        val parent = folder.newFolder()
        val persistence = ContextStatePersistence(File(parent, "state"))
        val id = "../escaped"
        val store = seed(persistence, id)
        persistence.flush()
        assertTrue(parent.listFiles()!!.isEmpty())
        assertTrue("deleted state" in store.apply(id, messages).last().toText())
    }

    @Test
    fun restoreClearsSnapshotsBeforeTheyCanBeLoadedAgain() {
        val stateDir = folder.newFolder("context_state")
        val initial = ContextStatePersistence(stateDir)
        seed(initial)
        watermarks(initial).resolveEffectiveCutoff(conversationId, messages, 1)
        initial.flush()

        ContextStatePersistence.clearAfterRestore(stateDir)

        assertFalse(stateDir.exists())
        val restarted = ContextStatePersistence(stateDir)
        assertEquals(messages, ConversationAnchorStore(persistence = restarted).apply(conversationId, messages))
        assertEquals(0, watermarks(restarted, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2))
    }

    @Test
    fun flushRetainsOnlyWritesThatFailed() {
        val persistence = ContextStatePersistence(folder.root)
        val blockedName = "${conversationId.encodeToByteArray().toHexString()}.json.tmp"
        val blocked = folder.newFolder(blockedName)
        val marker = File(blocked, "marker").apply { writeText("block the temporary file") }
        val snapshot = ContextStatePersistence.Snapshot(pruningWatermark = Uuid.random())
        val other = "other"
        persistence.save(conversationId, snapshot)
        persistence.save(other, snapshot)
        persistence.flush()

        val firstRead = ContextStatePersistence(folder.root)
        assertEquals(null, firstRead.load(conversationId)?.pruningWatermark)
        assertEquals(snapshot, firstRead.load(other))

        assertTrue(File(folder.root, "${other.encodeToByteArray().toHexString()}.json").delete())
        assertTrue(marker.delete())
        assertTrue(blocked.delete())
        persistence.flush()

        val secondRead = ContextStatePersistence(folder.root)
        assertEquals(snapshot, secondRead.load(conversationId))
        assertEquals(null, secondRead.load(other)?.pruningWatermark)
    }

    @Test
    fun invalidateMemoryPathWith128SnapshotsWritesOnlyEpochManifestAndPrunesLazilyOnLoad() {
        val stateDir = folder.newFolder("lazy_128")
        val initial = ContextStatePersistence(stateDir)
        val initialWatermarks = watermarks(initial)
        for (i in 0 until 128) {
            val id = "conv-$i"
            seed(initial, id = id, library = "library")
            initialWatermarks.resolveEffectiveCutoff(id, messages, 1)
        }
        initial.flush()

        val snapshotFiles = stateDir.listFiles()!!.filter { it.extension == "json" }
        assertEquals(128, snapshotFiles.size)
        val beforeContent = snapshotFiles.associate { it.name to it.readText() }

        val restarted = ConversationAnchorStore(persistence = ContextStatePersistence(stateDir))
        restarted.invalidateMemoryPath("library", "/deleted.md")

        val manifestFile = File(stateDir, ContextStatePersistence.EPOCHS_FILE_NAME)
        assertTrue(manifestFile.isFile)
        val afterFiles = stateDir.listFiles()!!.filter { it.extension == "json" }
        assertEquals(129, afterFiles.size)
        snapshotFiles.forEach { file ->
            assertEquals(beforeContent[file.name], file.readText())
        }

        val reloadedPersistence = ContextStatePersistence(stateDir)
        val reloaded = ConversationAnchorStore(persistence = reloadedPersistence)
        val applied = reloaded.apply("conv-0", messages).last().toText()
        assertFalse("deleted state" in applied)
        assertTrue("recall" in applied)
        assertTrue("lore" in applied)
        assertFalse(reloaded.isTurnFrozen("conv-0", messages, AnchorSlot.MEMORY_STATE))
        assertTrue(reloaded.isTurnFrozen("conv-0", messages, AnchorSlot.MEMORY_RECALL))
        assertEquals(
            1,
            watermarks(reloadedPersistence, mediaThreshold = 2).resolveEffectiveCutoff("conv-0", messages, 2)
        )

        ContextStatePersistence.clearAfterRestore(stateDir)
        assertFalse(stateDir.exists())
        assertFalse(manifestFile.exists())
    }

    @Test
    fun legacySnapshotWithoutEpochFieldsDefaultsToZeroAndReconcilesOnFirstLoad() {
        val anchorMessageId = messages.last().id
        val watermarkId = messages.first().id
        val legacyJson = """
            {
              "anchors": {
                "assistantScope": "assistant",
                "slotScopes": {
                  "MEMORY_STATE": "library|state",
                  "LOREBOOK_DYNAMIC": "lorebook"
                },
                "blocks": [
                  {
                    "slot": "MEMORY_STATE",
                    "anchorMessageId": "$anchorMessageId",
                    "text": "legacy deleted state",
                    "sourcePaths": ["/deleted.md"]
                  },
                  {
                    "slot": "LOREBOOK_DYNAMIC",
                    "anchorMessageId": "$anchorMessageId",
                    "text": "legacy lore",
                    "dedupKeys": ["lore"]
                  }
                ],
                "frozenTurnBySlot": {
                  "MEMORY_STATE": "$anchorMessageId",
                  "LOREBOOK_DYNAMIC": "$anchorMessageId"
                }
              },
              "pruningWatermark": "$watermarkId"
            }
        """.trimIndent()
        val file = File(folder.root, "${conversationId.encodeToByteArray().toHexString()}.json")
        file.writeText(legacyJson)

        ConversationAnchorStore(persistence = ContextStatePersistence(folder.root))
            .invalidateMemoryPath("library", "/deleted.md")

        val reloadedPersistence = ContextStatePersistence(folder.root)
        val reloaded = ConversationAnchorStore(persistence = reloadedPersistence)
        val text = reloaded.apply(conversationId, messages).last().toText()
        assertFalse("legacy deleted state" in text)
        assertTrue("legacy lore" in text)
        assertFalse(reloaded.isTurnFrozen(conversationId, messages, AnchorSlot.MEMORY_STATE))
        assertTrue(reloaded.isTurnFrozen(conversationId, messages, AnchorSlot.LOREBOOK_DYNAMIC))
        assertEquals(
            1,
            watermarks(reloadedPersistence, mediaThreshold = 2).resolveEffectiveCutoff(conversationId, messages, 2)
        )
    }

    @Test
    fun pathEpochOverflowFoldsOldestEntriesIntoLibraryEpoch() {
        val stateDir = folder.newFolder("fold_epochs")
        val initial = ContextStatePersistence(stateDir, maxPathEpochEntries = 2)
        seed(initial)
        initial.flush()

        val invalidator =
            ConversationAnchorStore(persistence = ContextStatePersistence(stateDir, maxPathEpochEntries = 2))
        invalidator.invalidateMemoryPath("library", "/old1.md")
        invalidator.invalidateMemoryPath("library", "/old2.md")
        invalidator.invalidateMemoryPath("library", "/old3.md")

        val manifest = Json.decodeFromString<MemoryInvalidationEpochs>(
            File(stateDir, ContextStatePersistence.EPOCHS_FILE_NAME).readText(),
        )
        assertTrue(manifest.pathEpochs.values.sumOf { it.size } <= 2)
        assertTrue(manifest.libraryEpoch("library") >= 1L)

        // Pre-existing blocks from epoch 0 are invalidated by the folded library epoch, while lorebook stays intact.
        val reloaded = ConversationAnchorStore(persistence = ContextStatePersistence(stateDir, maxPathEpochEntries = 2))
        val text = reloaded.apply(conversationId, messages).last().toText()
        assertFalse("deleted state" in text)
        assertFalse("recall" in text)
        assertTrue("lore" in text)

        // New memory block anchored after invalidation receives the latest epoch and survives restart.
        assertTrue(
            reloaded.syncSnapshot(
                conversationId,
                messages,
                AnchorSlot.MEMORY_STATE,
                "fresh state",
                scopeKey = "library|state",
                sourcePaths = setOf("/old3.md"),
            ),
        )
        val persistenceAfterSave = ContextStatePersistence(stateDir, maxPathEpochEntries = 2)
        val freshStore = ConversationAnchorStore(persistence = persistenceAfterSave)
        assertTrue(
            freshStore.syncSnapshot(
                conversationId,
                messages,
                AnchorSlot.MEMORY_STATE,
                "fresh state",
                scopeKey = "library|state",
                sourcePaths = setOf("/old3.md"),
            ),
        )
        persistenceAfterSave.flush()

        val afterRestart =
            ConversationAnchorStore(persistence = ContextStatePersistence(stateDir, maxPathEpochEntries = 2))
        assertTrue("fresh state" in afterRestart.apply(conversationId, messages).last().toText())
    }

    private fun seed(
        persistence: ContextStatePersistence,
        id: String = conversationId,
        library: String = "library",
    ): ConversationAnchorStore = ConversationAnchorStore(persistence = persistence).apply {
        ensureAssistantScope(id, "assistant")
        syncSnapshot(
            id,
            messages,
            AnchorSlot.MEMORY_STATE,
            "deleted state",
            scopeKey = "$library|state",
            sourcePaths = setOf("/deleted.md"),
        )
        appendDeduped(
            id,
            messages,
            AnchorSlot.MEMORY_RECALL,
            listOf("recall"),
            { it },
            100,
            "$library|recall"
        ) { _, _ ->
            RenderedAnchor("recall", setOf("recall"), setOf("/kept.md"))
        }
        appendDeduped(id, messages, AnchorSlot.LOREBOOK_DYNAMIC, listOf("lore"), { it }, 100, "lorebook") { _, _ ->
            RenderedAnchor("lore", setOf("lore"))
        }
        resolveTurnDepthIndex(id, messages, "depth", 1)
    }

    private fun watermarks(persistence: ContextStatePersistence, mediaThreshold: Int = 1) =
        SteppedPruningWatermarks(mediaThreshold = mediaThreshold, persistence = persistence)
}
