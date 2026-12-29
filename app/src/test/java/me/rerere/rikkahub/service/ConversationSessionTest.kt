package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationSessionTest {
    @Test
    fun `stopped preview persists the tail without restoring deleted or edited replies`() = runBlocking {
        val id = Uuid.random()
        val nodeId = Uuid.random()
        val empty = Conversation.ofId(id)
        val first = UIMessage.assistant("A")
        val tail = first.copy(parts = listOf(UIMessagePart.Text("AB")))
        val initial = empty.upsertMessage(nodeId, first)
        val edited = initial.upsertMessage(nodeId, first.copy(parts = listOf(UIMessagePart.Text("edited"))))
        assertNull(edited.applyStoppedPreview(nodeId, first, true, tail))
        assertNull(empty.applyStoppedPreview(nodeId, first, false, tail))
        assertNull(empty.applyStoppedPreview(nodeId, null, true, tail))
        assertEquals(tail, empty.applyStoppedPreview(nodeId, null, false, tail)?.currentMessages?.single())

        val store = FakeConversationStore(initial)
        val session = ConversationSession(id, empty, this, store, {})
        session.initialize(load = { store.persisted })
        session.tryUpdate { it.applyStoppedPreview(nodeId, first, true, tail) }
        session.finishGeneration()
        assertEquals("AB", store.persisted?.currentMessages?.single()?.toText())
    }

    @Test
    fun `flush keeps previews in memory only and cancellation clears them without losing history`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val completed = UIMessagePart.Tool("done", "read", "{}", output = listOf(UIMessagePart.Text("ok")))
        val preview = UIMessagePart.Tool("new", "save", "", streamingInputChars = 10)
        val reply = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(completed, preview))
        session.update { it.updateCurrentMessages(listOf(reply)) }

        session.flush()
        assertEquals(listOf(completed, preview), session.state.value.currentMessages.single().getTools())
        assertEquals(listOf(completed), store.persisted!!.currentMessages.single().getTools())
        session.finishGeneration()
        assertEquals(listOf(completed), session.state.value.currentMessages.single().getTools())
        assertEquals(listOf(completed), store.persisted!!.currentMessages.single().getTools())
    }

    @Test
    fun `metadata edits survive reopening and final generation save`() = runBlocking {
        val id = Uuid.random()
        val oldAssistant = Uuid.random()
        val targetAssistant = Uuid.random()
        val store =
            FakeConversationStore(Conversation.ofId(id, assistantId = oldAssistant).copy(folderId = Uuid.random()))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val streaming = session.update { it.updateCurrentMessages(listOf(partialReply())) }

        session.updateMetadata(
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { store.persisted = store.persisted!!.copy(isPinned = it.isPinned) },
        )
        session.updateMetadata(
            transform = { it.copy(assistantId = targetAssistant, folderId = null) },
            persist = { store.persisted = store.persisted!!.copy(assistantId = it.assistantId, folderId = null) },
        )

        session.initialize(load = { error("Returning to an active conversation must not reload its messages") })
        assertTrue(session.state.value.isPinned)
        assertEquals(targetAssistant, session.state.value.assistantId)
        assertNull(session.state.value.folderId)
        assertEquals(streaming.messageNodes, session.state.value.messageNodes)
        assertTrue(store.persisted!!.messageNodes.isEmpty())

        session.finishGeneration()
        val persisted = store.persisted!!
        assertTrue(persisted.isPinned)
        assertEquals(targetAssistant, persisted.assistantId)
        assertNull(persisted.folderId)
        assertEquals(streaming.currentMessages.single().id, persisted.currentMessages.single().id)
    }

    @Test
    fun `draft folder follows selection until the first save then stays fixed`() = runBlocking {
        val id = Uuid.random()
        val firstFolder = Uuid.random()
        val secondFolder = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id) })

        assertTrue(session.updateDraft { it.copy(folderId = firstFolder) })
        session.flush()
        assertTrue("An empty draft must not be saved just because its folder changed", store.writes.isEmpty())
        assertTrue(session.updateDraft { it.copy(folderId = secondFolder) })

        session.update { it.updateCurrentMessages(listOf(UIMessage.user("hello"))) }
        session.flush()
        assertEquals(secondFolder, store.persisted!!.folderId)

        assertFalse(session.updateDraft { it.copy(folderId = firstFolder) })
        assertEquals(secondFolder, session.state.value.folderId)
    }

    @Test
    fun `metadata edit loads history when the conversation has no initialized session`() = runBlocking {
        val id = Uuid.random()
        var persisted = Conversation.ofId(id, assistantId = Uuid.random())
            .updateCurrentMessages(listOf(UIMessage.user("existing history")))
        val session = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        session.updateMetadata(
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { persisted = persisted.copy(isPinned = it.isPinned) },
        )
        session.initialize(load = { error("Must keep the initialized session") })
        assertEquals(persisted, session.state.value)
        assertEquals("existing history", session.state.value.currentMessages.single().toText())
    }

    @Test
    fun `concurrent pin toggles persist in order without replacing streamed messages`() = runBlocking {
        val id = Uuid.random()
        var persisted = Conversation.ofId(id)
        val session = ConversationSession(id, persisted, this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        val allowFirstSave = CompletableDeferred<Unit>()
        val writtenPins = mutableListOf<Boolean>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateMetadata(
                transform = { it.copy(isPinned = !it.isPinned) },
                persist = {
                    allowFirstSave.await()
                    persisted = persisted.copy(isPinned = it.isPinned)
                    writtenPins.add(it.isPinned)
                },
            )
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateMetadata(
                transform = { it.copy(isPinned = !it.isPinned) },
                persist = {
                    persisted = persisted.copy(isPinned = it.isPinned)
                    writtenPins.add(it.isPinned)
                },
            )
        }
        // 第二次修改要等第一次落库完成，内存和数据库的先后始终一致
        assertTrue(session.state.value.isPinned)
        assertFalse(second.isCompleted)
        val streaming = session.update { it.updateCurrentMessages(listOf(partialReply())) }
        allowFirstSave.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf(true, false), writtenPins)
        assertFalse(persisted.isPinned)
        assertFalse(session.state.value.isPinned)
        assertEquals(streaming.messageNodes, session.state.value.messageNodes)
    }

    @Test
    fun `returning to a generating conversation retains reasoning and partial reply`() = runBlocking {
        val id = Uuid.random()
        val persisted = Conversation.ofId(id)
        val session = ConversationSession(id, persisted, this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        val streaming = session.update { it.updateCurrentMessages(listOf(partialReply())) }

        val otherId = Uuid.random()
        val other = ConversationSession(otherId, Conversation.ofId(otherId), this, FakeConversationStore(), {})
        other.initialize(load = { Conversation.ofId(otherId, assistantId = Uuid.random()) })

        // Android 重新创建 ViewModel、Web 重连及再次发送都会调用初始化。
        repeat(3) { session.initialize(load = { error("Must not reload an active session") }) }
        assertEquals(streaming, session.state.value)
        assertTrue(other.state.value.currentMessages.isEmpty())
    }

    @Test
    fun `concurrent initialization loads once without blocking another conversation`() = runBlocking {
        val id = Uuid.random()
        val initial = Conversation.ofId(id)
        val session = ConversationSession(id, initial, this, FakeConversationStore(), {})
        val loaded = CompletableDeferred<Conversation>()
        var loads = 0
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = {
                loads++
                loaded.await()
            })
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = {
                loads++
                initial
            })
        }
        val otherId = Uuid.random()
        val other = ConversationSession(otherId, Conversation.ofId(otherId), this, FakeConversationStore(), {})
        other.initialize(load = { Conversation.ofId(otherId) })
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)

        val persisted = initial.updateCurrentMessages(listOf(UIMessage.user("history")))
        loaded.complete(persisted)
        first.join()
        second.join()
        assertEquals(1, loads)
        assertEquals(persisted, session.state.value)
    }

    @Test
    fun `updates are rejected until the conversation is loaded`() = runBlocking {
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        val loaded = CompletableDeferred<Conversation>()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { loaded.await() })
        }
        // 在占位的空会话上修改再落库会覆盖掉数据库里的历史
        assertTrue(runCatching { session.update { it.updateCurrentMessages(listOf(partialReply())) } }
            .exceptionOrNull() is IllegalStateException)

        val persisted = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("history")))
        loaded.complete(persisted)
        loading.join()
        assertEquals(persisted, session.state.value)
        session.update { it.copy(title = "edited") }
        assertEquals("edited", session.state.value.title)
    }

    @Test
    fun `cancelled initial load can be retried`() = runBlocking {
        val id = Uuid.random()
        val initial = Conversation.ofId(id)
        val session = ConversationSession(id, initial, this, FakeConversationStore(), {})
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { awaitCancellation() })
        }
        loading.cancel()
        loading.join()
        val persisted = initial.updateCurrentMessages(listOf(UIMessage.user("history")))
        session.initialize(load = { persisted })
        assertEquals(persisted, session.state.value)
    }

    @Test
    fun `flush writes the latest state and skips when nothing changed`() = runBlocking {
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("history")))
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })

        session.flush()
        assertTrue(store.writes.isEmpty())

        session.update { it.copy(title = "first") }
        session.update { it.copy(title = "second") }
        session.flush()
        session.flush()
        assertEquals(1, store.writes.size)
        val (previous, current) = store.writes.single()
        // 文件回收按上次落库的状态和这次的差集计算
        assertSame(stored, previous)
        assertEquals("second", current.title)
    }

    @Test
    fun `a flush waiting for an earlier write still persists the newest state`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val allowWrite = CompletableDeferred<Unit>()
        store.beforeWrite = { allowWrite.await() }

        session.update { it.copy(title = "first") }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { session.flush() }
        session.update { it.copy(title = "second") }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { session.flush() }
        allowWrite.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf("first", "second"), store.writes.map { it.second.title })
        assertEquals("second", store.persisted?.title)
    }

    @Test
    fun `a failed post commit write forces full sync even after reverting to the previous snapshot`() = runBlocking {
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("original")))
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, stored, this, store, {})
        session.initialize(load = { store.persisted })
        val added = stored.updateCurrentMessages(stored.currentMessages + UIMessage.assistant("discarded"))
        val failure = IllegalStateException("indexing failed after commit")
        store.afterWrite = { throw failure }
        session.update { added }

        assertSame(failure, runCatching { session.flush() }.exceptionOrNull())
        assertEquals(added.messageNodes, store.persisted?.messageNodes)

        store.afterWrite = {}
        session.update { stored }
        session.flush()
        assertEquals(listOf(stored), store.fullSyncWrites)
        assertSame(stored, store.writes.last().first)
        assertEquals(stored.messageNodes, store.persisted?.messageNodes)

        session.update { it.copy(title = "synced") }
        session.flush()
        assertSame(stored, store.writes.last().first)
        assertEquals(1, store.fullSyncWrites.size)
    }

    @Test
    fun `idle flush retries a cancelled first write even when the latest conversation is empty`() = runTest {
        val id = Uuid.random()
        val empty = Conversation.ofId(id, newConversation = true)
        val store = FakeConversationStore()
        var evicted = false
        val session = ConversationSession(id, empty, backgroundScope, store, { evicted = true })
        session.initialize(load = { null }, create = { empty })
        val committed = CompletableDeferred<Unit>()
        store.afterWrite = {
            committed.complete(Unit)
            awaitCancellation()
        }
        session.acquire()
        session.update { it.updateCurrentMessages(listOf(UIMessage.user("discarded"))) }

        val write = launch { session.flush() }
        committed.await()
        write.cancelAndJoin()
        assertEquals(1, store.persisted?.messageNodes?.size)

        store.afterWrite = {}
        session.update { empty }
        session.release()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(evicted)
        assertEquals(2, store.writes.size)
        assertEquals(listOf(empty), store.fullSyncWrites)
        assertNull(store.writes.last().first)
        assertTrue(store.persisted!!.messageNodes.isEmpty())
    }

    @Test
    fun `column updates on a clean session do not leave a full write behind`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })

        session.updateMetadata(transform = { it.copy(title = "generated") }, persist = {})
        session.flush()
        assertTrue(store.writes.isEmpty())

        // 有只改了内存的内容时，按列落库不能把它标记成已写入
        session.update { it.copy(chatSuggestions = listOf("next")) }
        session.updateMetadata(transform = { it.copy(isPinned = true) }, persist = {})
        session.flush()
        assertEquals(listOf("next"), store.writes.single().second.chatSuggestions)
    }

    @Test
    fun `new conversation is not written until it has content`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id, newConversation = true) })

        session.flush()
        assertTrue(store.writes.isEmpty())

        session.update { it.updateCurrentMessages(listOf(UIMessage.user("hello"))) }
        session.flush()
        assertNull(store.writes.single().first)
        session.update { it.copy(title = "named") }
        session.flush()
        assertEquals("hello", store.writes.last().first?.currentMessages?.single()?.toText())
    }

    @Test
    fun `replace waits for jobs and in-flight writes before swapping in a fresh conversation`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a")))
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, Conversation.ofId(id), scope, store, {})
        try {
            session.initialize(load = { store.persisted })
            val generation = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    awaitCancellation()
                } finally {
                    session.update { it.updateCurrentMessages(it.currentMessages + partialReply()) }
                    session.finishGeneration()
                }
            }
            session.setJob(generation)
            val incarnation = session.incarnation
            val deletedSnapshots = mutableListOf<Conversation?>()

            session.replace(Conversation.ofId(id, newConversation = true), existsInDatabase = false) { previous ->
                deletedSnapshots.add(previous)
                store.persisted = null
            }

            assertTrue(generation.isCompleted)
            // 删库拿到的是生成收尾之后的内容，附件可以一起清理
            assertEquals(2, deletedSnapshots.single()?.currentMessages?.size)
            assertTrue(session.state.value.messageNodes.isEmpty())
            assertFalse(session.existsInDatabase)
            assertEquals(incarnation + 1, session.incarnation)

            session.update { it.updateCurrentMessages(listOf(UIMessage.user("fresh"))) }
            session.flush()
            assertNull(store.writes.last().first)
            assertEquals("fresh", store.persisted?.currentMessages?.single()?.toText())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `metadata from before a replace is dropped even if it was waiting for the write lock`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val incarnation = session.incarnation
        val deleting = CompletableDeferred<Unit>()
        val allowDelete = CompletableDeferred<Unit>()

        val replacing = launch(start = CoroutineStart.UNDISPATCHED) {
            session.replace(Conversation.ofId(id), existsInDatabase = false) {
                deleting.complete(Unit)
                allowDelete.await()
                store.persisted = null
            }
        }
        deleting.await()
        // 删库还没完成时代次没变，锁外检查会放行；等锁之后必须在锁内发现会话已经换掉
        assertEquals(incarnation, session.incarnation)
        var written = true
        val titling = launch(start = CoroutineStart.UNDISPATCHED) {
            written = session.updateMetadata(
                transform = { it.copy(title = "stale title") },
                persist = { error("Must not persist into a deleted conversation") },
                expectedIncarnation = incarnation,
            )
        }
        allowDelete.complete(Unit)
        replacing.join()
        titling.join()

        assertFalse(written)
        assertEquals("", session.state.value.title)
        session.flush()
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun `caller cancellation after deletion still replaces state and finishes deletion callbacks`() = runBlocking {
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("deleted history")))
        val replacement = Conversation.ofId(id, newConversation = true)
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, stored, this, store, {})
        session.initialize(load = { store.persisted })
        val incarnation = session.incarnation
        val deleted = CompletableDeferred<Unit>()
        val resumeDelete = CompletableDeferred<Unit>()
        val finishingDraft = CompletableDeferred<Unit>()
        val draftDiscarded = CompletableDeferred<Unit>()
        val notifications = mutableListOf<Uuid>()

        val deleting = launch(start = CoroutineStart.UNDISPATCHED) {
            session.replace(replacement, existsInDatabase = false, onReplaced = {
                assertSame(replacement, session.state.value)
                finishingDraft.complete(Unit)
                draftDiscarded.await()
                notifications.add(id)
            }) {
                store.persisted = null
                deleted.complete(Unit)
                resumeDelete.await()
            }
        }
        deleted.await()
        deleting.cancel()
        resumeDelete.complete(Unit)
        try {
            withTimeout(5_000) { finishingDraft.await() }
            assertFalse(deleting.isCompleted)
        } finally {
            draftDiscarded.complete(Unit)
        }
        deleting.join()

        assertTrue(deleting.isCancelled)
        assertFalse(session.existsInDatabase)
        assertEquals(incarnation + 1, session.incarnation)
        assertEquals(listOf(id), notifications)
        session.flush()
        assertNull(store.persisted)
    }

    @Test
    fun `replace waits for a load in progress so the old row cannot come back`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        val loaded = CompletableDeferred<Conversation>()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { loaded.await() })
        }
        val replacing = launch(start = CoroutineStart.UNDISPATCHED) {
            session.replace(Conversation.ofId(id), existsInDatabase = false) {}
        }
        assertFalse(replacing.isCompleted)
        loaded.complete(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("deleted history"))))
        loading.join()
        replacing.join()
        assertTrue(session.state.value.messageNodes.isEmpty())
        assertFalse(session.existsInDatabase)
    }

    @Test
    fun `idle eviction persists memory-only edits of a stored conversation`() = runTest {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        var evicted = false
        val session = ConversationSession(id, Conversation.ofId(id), backgroundScope, store, { evicted = true })
        session.initialize(load = { store.persisted })
        session.update { it.copy(title = "translated") }
        session.acquire()
        session.release()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(evicted)
        assertEquals("translated", store.persisted?.title)
    }

    @Test
    fun `idle eviction does not create a conversation that was only opened`() = runTest {
        val id = Uuid.random()
        val store = FakeConversationStore()
        var evicted = false
        val session = ConversationSession(id, Conversation.ofId(id), backgroundScope, store, { evicted = true })
        session.initialize(
            load = { null },
            create = { Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.assistant("preset greeting"))) },
        )
        session.update { it.copy(workspaceCwd = "/workspace/project") }
        session.acquire()
        session.release()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(evicted)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun `failed stream persists partial content for a recreated session`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val failure = IllegalStateException("connection lost")
        val result = runCatching {
            flow {
                val reply = partialReply()
                emit(reply.copy(parts = reply.parts + UIMessagePart.Image("data:image/png;base64,invalid!")))
                throw failure
            }.onCompletion {
                session.finishGeneration()
            }.collect { message ->
                session.update { it.updateCurrentMessages(listOf(message)) }
            }
        }
        assertSame(failure, result.exceptionOrNull())
        val reopened = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        reopened.initialize(load = { store.persisted })
        assertFalse(reopened.state.value.currentMessages.single().hasBase64Part())
        val parts = reopened.state.value.currentMessages.single().parts
        assertEquals(3, parts.size)
        assertEquals("thinking so far", (parts[0] as UIMessagePart.Reasoning).reasoning)
        assertNotNull((parts[0] as UIMessagePart.Reasoning).finishedAt)
        assertEquals(UIMessagePart.Text("partial reply"), parts[1])
        val tool = parts[2] as UIMessagePart.Tool
        assertEquals("edit_file", tool.toolName)
        assertEquals(listOf(UIMessagePart.Text("file updated")), tool.output)
    }

    @Test
    fun `cancelled generation waits for partial content to be persisted`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val saving = CompletableDeferred<Unit>()
        val allowSave = CompletableDeferred<Unit>()
        val savedImage = UIMessagePart.Image("file:///upload/preview.png")
        store.saveImage = { savedImage.url }
        store.beforeWrite = {
            saving.complete(Unit)
            allowSave.await()
        }
        val generation = launch(start = CoroutineStart.UNDISPATCHED) {
            flow {
                val reply = partialReply()
                emit(reply.copy(parts = reply.parts + UIMessagePart.Image("data:image/png;base64,AQID")))
                awaitCancellation()
            }.onCompletion {
                session.finishGeneration()
            }.collect { message ->
                session.update { it.updateCurrentMessages(listOf(message)) }
            }
        }
        session.setJob(generation)
        generation.cancel()
        saving.await()
        assertFalse(generation.isCompleted)
        assertTrue(session.isInUse)
        allowSave.complete(Unit)
        generation.join()
        assertNull(session.getJob())
        val persisted = store.persisted!!
        assertEquals(session.state.value, persisted)
        assertEquals("partial reply", (persisted.currentMessages.single().parts[1] as UIMessagePart.Text).text)
        assertEquals(savedImage, persisted.currentMessages.single().parts.last())
        assertFalse(persisted.currentMessages.single().hasBase64Part())
        session.cleanup()
    }

    @Test
    fun `intermediate flush localizes tool images without overwriting a newer stream update`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val localizing = CompletableDeferred<Unit>()
        val allowSave = CompletableDeferred<Unit>()
        val savedImage = UIMessagePart.Image("file:///upload/result.png")
        store.saveImage = {
            localizing.complete(Unit)
            allowSave.await()
            savedImage.url
        }
        val reply = partialReply()
        val tool = (reply.parts.last() as UIMessagePart.Tool).copy(
            output = listOf(UIMessagePart.Image("data:image/png;base64,AQID")),
        )
        val checkpoint = reply.copy(parts = reply.parts.dropLast(1) + tool)
        session.update { it.updateCurrentMessages(listOf(checkpoint)) }
        val flush = launch(start = CoroutineStart.UNDISPATCHED) { session.flush() }
        localizing.await()
        val newer = checkpoint.copy(parts = checkpoint.parts + UIMessagePart.Text("more output"))
        session.update { it.updateCurrentMessages(listOf(newer)) }
        allowSave.complete(Unit)
        flush.join()
        val persisted = store.persisted!!.currentMessages.single()
        assertEquals(listOf(savedImage), (persisted.parts.last() as UIMessagePart.Tool).output)
        assertEquals(newer, session.state.value.currentMessages.single())
    }

    private fun partialReply() = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Reasoning("thinking so far", finishedAt = null),
            UIMessagePart.Text("partial reply"),
            UIMessagePart.Tool(
                toolCallId = "edit-1",
                toolName = "edit_file",
                input = "{}",
                output = listOf(UIMessagePart.Text("file updated")),
            ),
        ),
    )

    @Test
    fun `stop does not resume queued approval when predecessor cancels immediately`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            var saved = false
            val first = scope.launch(start = CoroutineStart.LAZY) { awaitCancellation() }
            session.setJob(first)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { saved = true }
            }
            session.setJob(second, cancelPrevious = false)
            session.cancelJobs().forEach { it.join() }
            assertFalse(saved)
            assertTrue(first.isCancelled)
            assertTrue(second.isCancelled)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `queued approvals preserve a decision while its save is suspended`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val completions = mutableListOf<Throwable?>()
        val session = ConversationSession(
            id,
            Conversation.ofId(id),
            scope,
            FakeConversationStore(),
            {},
            { _, cause -> completions.add(cause) }
        )
        try {
            val save = CompletableDeferred<Unit>()
            val decisions = mutableListOf<String>()
            val first = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(null) {
                    save.await()
                    decisions.add("A")
                }
            }
            session.setJob(first, cancelPrevious = false)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { decisions.add("B") }
            }
            session.setJob(second, cancelPrevious = false)
            assertTrue(first.isActive)
            assertTrue(decisions.isEmpty())
            save.complete(Unit)
            second.join()
            assertEquals(listOf("A", "B"), decisions)
            assertEquals(listOf<Throwable?>(null), completions)
            assertNull(session.getJob())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `stopping queued approvals waits for all predecessors to stop`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            val cleanup = CompletableDeferred<Unit>()
            val first = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(null) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { cleanup.await() }
                    }
                }
            }
            session.setJob(first, cancelPrevious = false)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { error("Must not execute") }
            }
            session.setJob(second, cancelPrevious = false)
            val third = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(second) { error("Must not execute") }
            }
            session.setJob(third, cancelPrevious = false)
            val stopped = session.cancelJobs()
            assertTrue(first.isCancelled)
            assertTrue(second.isCancelled)
            assertFalse(third.isCompleted)
            cleanup.complete(Unit)
            stopped.forEach { it.join() }
            assertTrue(third.isCompleted)
            assertTrue(first.isCompleted)
            assertTrue(second.isCompleted)
            assertNull(session.getJob())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `replaced job finishing late cannot clear successor or advance queue`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val completions = mutableListOf<Throwable?>()
        val id = Uuid.random()
        val session = ConversationSession(
            id,
            Conversation.ofId(id),
            scope,
            FakeConversationStore(),
            {},
            { _, cause -> completions.add(cause) }
        )
        try {
            val releaseOld = CompletableDeferred<Unit>()
            val releaseNew = CompletableDeferred<Unit>()
            val old = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { releaseOld.await() }
                }
            }
            session.setJob(old)
            val successor = scope.launch(start = CoroutineStart.LAZY) { releaseNew.await() }
            session.setJob(successor)

            releaseOld.complete(Unit)
            old.join()
            assertSame(successor, session.getJob())
            assertTrue(completions.isEmpty())

            releaseNew.complete(Unit)
            successor.join()
            assertNull(session.getJob())
            assertEquals(listOf<Throwable?>(null), completions)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `instant completion does not leave a stale generation job`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            session.setJob(scope.launch(start = CoroutineStart.LAZY) {})
            assertNull(session.getJob())
            assertFalse(session.isGenerating)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `generation start time is recorded before the job runs`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            var seenByJob: Long? = null
            // 立刻失败的任务报错时，开始时间必须已经记下，否则这次的错误会被当成上一轮的
            session.setJob(scope.launch(start = CoroutineStart.LAZY) { seenByJob = session.generationStartedAt.value })
            assertNotNull(seenByJob)
            assertTrue(seenByJob!! <= System.currentTimeMillis())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `pending messages retain session even when queue is paused and page has no references`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            assertFalse(session.isInUse)
            session.inbox.enqueue(listOf(UIMessagePart.Text("next")))
            session.inbox.pause()
            assertTrue(session.isInUse)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }
}
