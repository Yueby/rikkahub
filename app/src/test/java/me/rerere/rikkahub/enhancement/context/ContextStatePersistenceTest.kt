package me.rerere.rikkahub.enhancement.context

import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
