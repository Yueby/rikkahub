package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.deleteAttachmentFiles
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.ChatDraft
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.service.ConversationSessionManager
import me.rerere.rikkahub.service.FakeConversationStore
import me.rerere.rikkahub.service.QueuedMessage
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.uuid.Uuid

class AttachmentCleanerTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val now = 2_000_000L
    private val references = mutableSetOf<String>()

    private fun attachment(name: String, modified: Long = 1_000_000): File =
        temporary.root.resolve(FileFolders.UPLOAD).apply { mkdirs() }.resolve(name).apply {
            writeText("data")
            check(setLastModified(modified))
        }

    private fun draft(name: String, text: String) {
        temporary.root.resolve(FileFolders.CHAT_DRAFTS).apply { mkdirs() }.resolve("$name.json").writeText(text)
    }

    @Test
    fun protectsSnapshotAndMemoryReferencesAtScanAndDeletion() = runBlocking {
        val snapshot = attachment("snapshot fixture")
        val memory = attachment("memory fixture")
        val lateSnapshot = attachment("later snapshot")
        val lateMemory = attachment("later memory")
        val memoryText = mutableListOf(memory.absolutePath)
        val snapshotDir = temporary.newFolder("settings_snapshots")
        snapshotDir.resolve("one.json").writeText(JsonInstant.encodeToString(snapshot.toURI().toASCIIString()))
        val cleaner = AttachmentCleaner(
            temporary.root,
            { false },
            now = { now },
            memoryReferencedText = { memoryText.toList() },
        )
        val scan = cleaner.scanOrphans()
        assertEquals(setOf(lateSnapshot, lateMemory), scan.orphans.map { it.file }.toSet())
        temporary.newFolder("settings_agent_snapshots").resolve("two.json")
            .writeText(JsonInstant.encodeToString(lateSnapshot.absolutePath))
        memoryText += lateMemory.name
        assertEquals(OrphanCleanResult(0, 0, 2), cleaner.cleanOrphans(scan.orphans))
        assertTrue(listOf(snapshot, memory, lateSnapshot, lateMemory).all(File::exists))
    }

    @Test
    fun skipsCleanupWhenSnapshotsCannotBeRead() = runBlocking {
        val file = attachment("orphan")
        val cleaner = AttachmentCleaner(temporary.root, { false }, now = { now })
        val scan = cleaner.scanOrphans()
        temporary.newFolder("settings_snapshots").resolve("unreadable.json").mkdir()
        assertTrue(cleaner.scanOrphans().orphans.isEmpty())
        assertEquals(OrphanCleanResult(0, 0, 1), cleaner.cleanOrphans(scan.orphans))
        assertTrue(file.exists())
    }

    @Test
    fun protectsRecentDatabaseAndDraftAttachmentsWhileDeletingUntrackedFiles() = runBlocking {
        val recent = attachment("recent", now)
        val uri = attachment("uri")
        val absolute = attachment("absolute")
        val valid = attachment("valid draft")
        val corrupt = attachment("corrupt draft")
        val orphan = attachment("orphan")
        references += uri.toURI().toASCIIString()
        references += absolute.absolutePath
        draft(
            "valid",
            JsonInstant.encodeToString(ChatDraft(parts = listOf(UIMessagePart.Image(valid.toURI().toASCIIString()))))
        )
        draft("broken", """{"url":"${corrupt.toURI().toASCIIString()}""")
        val cleaner = AttachmentCleaner(temporary.root, { it in references }, now = { now })

        val scan = cleaner.scanOrphans()
        assertEquals(6, scan.scannedFiles)
        assertEquals(listOf(orphan), scan.orphans.map { it.file })
        assertEquals(4L, scan.totalOrphanBytes)
        assertEquals(OrphanCleanResult(1, 4L, 0), cleaner.cleanOrphans(scan.orphans))
        assertFalse(orphan.exists())
        assertTrue(listOf(recent, uri, absolute, valid, corrupt).all(File::exists))
    }

    @Test
    fun detectsReferencesAddedAfterScanAndDeletesCurrentManagedRecord() = runBlocking {
        val sent = attachment("sent")
        val drafted = attachment("drafted")
        val managed = attachment("managed")
        val deletedIds = mutableListOf<Long>()
        val cleaner = AttachmentCleaner(
            temporary.root,
            { it in references },
            findManagedId = { if (it.endsWith("/managed")) 17L else null },
            deleteManaged = { deletedIds += it },
            now = { now },
        )
        val scan = cleaner.scanOrphans()
        assertEquals(17L, scan.orphans.single { it.file == managed }.managedId)
        references += sent.absolutePath
        draft(
            "new",
            JsonInstant.encodeToString(ChatDraft(parts = listOf(UIMessagePart.Image(drafted.toURI().toASCIIString()))))
        )

        assertEquals(OrphanCleanResult(1, 4L, 2), cleaner.cleanOrphans(scan.orphans))
        assertEquals(listOf(17L), deletedIds)
        assertTrue(sent.exists() && drafted.exists())
        assertFalse(managed.exists())
    }

    @Test
    fun protectsSettingsAssetsAndFavoriteFieldsAtScanAndDeletion() = runBlocking {
        val assistantAvatar = attachment("assistant portrait.png")
        val userAvatar = attachment("user-avatar.png")
        val background = attachment("chat-background.png")
        val snapshot = attachment("favorite-snapshot.png")
        val ref = attachment("favorite-ref.png")
        val meta = attachment("favorite-meta.png")
        var settings = Settings()
        var favorites = emptyList<String>()
        val cleaner = AttachmentCleaner(
            temporary.root,
            { false },
            now = { now },
            settingsReferencedText = { JsonInstant.encodeToString(settings) },
            favoriteReferencedText = { favorites },
        )
        val initial = cleaner.scanOrphans()
        assertEquals(6, initial.orphans.size)
        settings = settings.copy(
            assistants = listOf(Assistant(
                avatar = Avatar.Image(assistantAvatar.toURI().toASCIIString()),
                background = background.absolutePath,
            )),
            displaySetting = DisplaySetting(userAvatar = Avatar.Image("upload/${userAvatar.name}")),
        )
        favorites = listOf(snapshot.toURI().toASCIIString(), "upload/${ref.name}", meta.absolutePath)

        assertTrue(cleaner.scanOrphans().orphans.isEmpty())
        assertEquals(OrphanCleanResult(0, 0, 6), cleaner.cleanOrphans(initial.orphans))
        assertTrue(initial.orphans.all { it.file.exists() })
    }

    @Test
    fun bulkCleanupProtectsCurrentSettingsAssets() = runBlocking {
        val assistantAvatar = attachment("assistant portrait.png")
        val background = attachment("chat-background.png")
        val userAvatar = attachment("user-avatar.png")
        val replacedAvatar = attachment("portrait.png")
        val oldAttachment = attachment("old-attachment.png")
        val recent = attachment("recent.png", now)
        var settings = Settings(
            assistants = listOf(Assistant(
                avatar = Avatar.Image(replacedAvatar.toURI().toASCIIString()),
                background = background.absolutePath,
            )),
            displaySetting = DisplaySetting(userAvatar = Avatar.Image("upload/${userAvatar.name}")),
        )
        val cleaner = AttachmentCleaner(
            temporary.root,
            { false },
            settingsReferencedText = { JsonInstant.encodeToString(settings) },
        )
        assertTrue(replacedAvatar.name in cleaner.settingsProtectedFileNames(FileFolders.UPLOAD))
        settings = settings.copy(
            assistants = settings.assistants.map {
                it.copy(
                    avatar = Avatar.Image(assistantAvatar.toURI().toASCIIString())
                )
            },
        )

        val directory = assistantAvatar.parentFile!!
        val managed = listOf(assistantAvatar, background, userAvatar, replacedAvatar, recent)
            .mapIndexed { index, file ->
                file to ManagedFileEntity(
                    id = index.toLong() + 1,
                    folder = FileFolders.UPLOAD,
                    relativePath = "upload/${file.name}",
                    displayName = file.name,
                    mimeType = "image/png",
                    sizeBytes = file.length(),
                    createdAt = file.lastModified(),
                    updatedAt = file.lastModified(),
                )
            }.toMap().toMutableMap()
        val removeRecord: suspend (Long) -> Unit = { id -> managed.values.removeAll { it.id == id } }
        val protected = cleaner.settingsProtectedFileNames(FileFolders.UPLOAD)
        val active = setOf(assistantAvatar, background, userAvatar)
        assertEquals(active.map { it.name }.toSet(), protected)

        assertTrue(deleteAttachmentFiles(directory, managed, protected, now, removeRecord))
        assertEquals(active + recent, directory.listFiles()!!.toSet())
        assertEquals(active + recent, managed.keys)
        assertFalse(oldAttachment.exists())

        assertTrue(deleteAttachmentFiles(directory, managed, protected, null, removeRecord))
        assertEquals(active, directory.listFiles()!!.toSet())
        assertEquals(active, managed.keys)
    }

    @Test
    fun protectsLiveAlternativesQueuedMessagesAndSubmittingMessages() = runBlocking {
        val live = attachment("live-alternative.png")
        val queued = attachment("queued image.png")
        val submitting = attachment("submitting.png")
        val cleaner = AttachmentCleaner(temporary.root, { false }, now = { now })
        val initial = cleaner.scanOrphans()
        assertEquals(3, initial.orphans.size)
        val manager = ConversationSessionManager(this, FakeConversationStore(), { Conversation.ofId(it) }, { _, _ -> })
        try {
            val id = Uuid.random()
            val session = manager.acquire(id)
            val alternative = UIMessage.user("").copy(parts = listOf(UIMessagePart.Image(live.toURI().toASCIIString())))
            session.initialize(load = {
                Conversation.ofId(
                    id
                ).copy(messageNodes = listOf(MessageNode(messages = listOf(UIMessage.user("active"), alternative))))
            })
            session.inbox.enqueue(listOf(UIMessagePart.Image(queued.toURI().toASCIIString())))
            session.submittingMessage =
                QueuedMessage(parts = listOf(UIMessagePart.Text("See upload/${submitting.name}")))

            assertTrue(cleaner.scanOrphans().orphans.isEmpty())
            assertEquals(OrphanCleanResult(0, 0, 3), cleaner.cleanOrphans(initial.orphans))
            assertTrue(initial.orphans.all { it.file.exists() })
        } finally {
            manager.cleanup()
        }
    }

    @Test
    fun checksUnquotedDatabaseReferencesIncludingEncodedNamesAndToolText() = runBlocking {
        val relative = attachment("relative.png")
        attachment("my file.png")
        val embedded = attachment("tool-output.png")
        val storedMessages = mutableListOf<String>()
        val cleaner = AttachmentCleaner(
            temporary.root,
            { false },
            now = { now },
            hasMessageReference = { token -> storedMessages.any { token in it } },
        )
        val initial = cleaner.scanOrphans()
        assertEquals(3, initial.orphans.size)
        storedMessages +=
            listOf(
                "upload/${relative.name}",
                "file:///elsewhere/my%20file.png",
                "Tool saved file to upload/${embedded.name}."
            )

        assertTrue(cleaner.scanOrphans().orphans.isEmpty())
        assertEquals(OrphanCleanResult(0, 0, 3), cleaner.cleanOrphans(initial.orphans))
        assertTrue(initial.orphans.all { it.file.exists() })
    }

    @Test
    fun scanPropagatesReferenceErrorsAndDeletionFailsClosed() = runBlocking {
        val candidate = attachment("orphan.png")
        var referenceError = false
        val error = IOException("Reference lookup failed")
        val cleaner = AttachmentCleaner(
            temporary.root,
            { if (referenceError) throw error else false },
            now = { now },
        )
        val initial = cleaner.scanOrphans()
        referenceError = true
        val failure = runCatching { cleaner.scanOrphans() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(error.message, failure?.message)
        assertEquals(OrphanCleanResult(0, 0, 1), cleaner.cleanOrphans(initial.orphans))
        assertTrue(candidate.exists())
    }
}
