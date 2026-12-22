package me.rerere.rikkahub.enhancement.context

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.transformMessages
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.PromptInjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationContextAnchorsTest {
    @Test
    fun preservesByteForBytePrefixAcrossTurnsWhenMemoryAndRecallUpdate() {
        val store = ConversationAnchorStore()
        val convId = "conv-monotonic"
        val system = UIMessage.system("static system prompt")
        val u1 = UIMessage.user("configure router wifi")
        val a1 = UIMessage.assistant("Sure, let's check the router.")
        val u2 = UIMessage.user("now check router and vpn")
        val a2 = UIMessage.assistant("Checking VPN settings.")
        val u3 = UIMessage.user("summarize both")

        val memRouter = MemoryFile("/network.md", "- router ip is 192.168.1.1", updatedAt = 1)
        val memVpn = MemoryFile("/vpn.md", "- vpn server uses wireguard", updatedAt = 2)

        // Turn 1: memory state v1 + recall(network) anchored to u1
        val turn1Input = listOf(system, u1)
        assertTrue(store.syncSnapshot(convId, turn1Input, AnchorSlot.MEMORY_STATE, "<memory_system>v1</memory_system>"))
        MemoryPreRecall.recallWithAnchors(
            conversationId = convId,
            messages = turn1Input,
            memories = listOf(memRouter, memVpn),
            queryText = u1.toText(),
            stabilizePrefix = true,
            anchorStore = store,
        )
        val req1 = store.apply(convId, turn1Input)
        assertEquals(2, req1.size)
        assertEquals(system, req1[0])
        assertTrue("<memory_system>v1</memory_system>" in req1[1].toText())
        assertTrue("/network.md" in req1[1].toText())

        // Turn 2: background memory dream updates state v1 -> v2, recall matches network (deduped!) + vpn (new!)
        val turn2Input = listOf(system, u1, a1, u2)
        assertTrue(store.syncSnapshot(convId, turn2Input, AnchorSlot.MEMORY_STATE, "<memory_system>v2</memory_system>"))
        MemoryPreRecall.recallWithAnchors(
            conversationId = convId,
            messages = turn2Input,
            memories = listOf(memRouter, memVpn),
            queryText = u2.toText(),
            stabilizePrefix = true,
            anchorStore = store,
        )
        val req2 = store.apply(convId, turn2Input)
        // Strict byte-for-byte prefix match with Turn 1!
        assertEquals(req1, req2.take(req1.size))
        assertTrue("<memory_system>v2</memory_system>" in req2[3].toText())
        assertTrue("/vpn.md" in req2[3].toText())
        assertFalse("/network.md" in req2[3].toText())

        // Turn 3: memory state unchanged (v2), no new recall -> ZERO extra injection on u3!
        val turn3Input = listOf(system, u1, a1, u2, a2, u3)
        assertTrue(store.syncSnapshot(convId, turn3Input, AnchorSlot.MEMORY_STATE, "<memory_system>v2</memory_system>"))
        MemoryPreRecall.recallWithAnchors(
            conversationId = convId,
            messages = turn3Input,
            memories = listOf(memRouter, memVpn),
            queryText = u3.toText(),
            stabilizePrefix = true,
            anchorStore = store,
        )
        val req3 = store.apply(convId, turn3Input)
        assertEquals(req2, req3.take(req2.size))
        assertEquals("summarize both", req3.last().toText())
    }

    @Test
    fun freezesDynamicLorebookInAnchorAndKeepsSystemPromptUntouched() {
        val store = ConversationAnchorStore()
        val convId = "conv-lorebook"
        val constantEntry = PromptInjection.RegexInjection(
            name = "World Rules",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "Constant rules",
            constantActive = true,
        )
        val keywordEntry = PromptInjection.RegexInjection(
            name = "Dragon Lore",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "Dragons live in the northern peaks.",
            keywords = listOf("dragon"),
            scanDepth = 1,
            constantActive = false,
        )
        val lorebook = Lorebook(name = "Fantasy", entries = listOf(constantEntry, keywordEntry))
        val assistant = Assistant(lorebookIds = setOf(lorebook.id))

        val system = UIMessage.system("Base system")
        val u1 = UIMessage.user("Tell me about the dragon")
        val a1 = UIMessage.assistant("Dragons are fierce.")
        val u2 = UIMessage.user("What is the weather like?")

        // Turn 1: keyword triggers -> anchored to u1, NOT mutated into system prompt
        val t1 = transformMessages(
            messages = listOf(system, u1),
            assistant = assistant,
            modeInjections = emptyList(),
            lorebooks = listOf(lorebook),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        val req1 = store.apply(convId, t1)
        assertTrue("Constant rules" in req1[0].toText())
        assertFalse("Dragons live" in req1[0].toText())
        assertTrue("<lorebook_context>" in req1[1].toText())
        assertTrue("Dragons live" in req1[1].toText())

        // Turn 2: keyword falls out of scanDepth -> system AND u1 remain byte-for-byte identical!
        val t2 = transformMessages(
            messages = listOf(system, u1, a1, u2),
            assistant = assistant,
            modeInjections = emptyList(),
            lorebooks = listOf(lorebook),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        val req2 = store.apply(convId, t2)
        assertEquals(req1, req2.take(req1.size))
        assertEquals("What is the weather like?", req2.last().toText())
    }

    @Test
    fun pinsAtDepthInjectionAcrossMultiStepToolCallsInSameTurn() {
        val store = ConversationAnchorStore()
        val convId = "conv-depth"
        val depthMode = PromptInjection.ModeInjection(
            name = "Depth Steering",
            position = InjectionPosition.AT_DEPTH,
            injectDepth = 1,
            role = MessageRole.USER,
            content = "Stay concise.",
        )
        val assistant = Assistant(modeInjectionIds = setOf(depthMode.id))
        val system = UIMessage.system("System")
        val u1 = UIMessage.user("Check status")
        val toolStep = UIMessage.assistant("").copy(
            parts = listOf(UIMessagePart.Tool("c1", "status", "{}", listOf(UIMessagePart.Text("ok"))))
        )

        // Step 1 of turn: [system, u1] -> depth=1 inserts right before u1 (index 1)
        val step1 = transformMessages(
            messages = listOf(system, u1),
            assistant = assistant,
            modeInjections = listOf(depthMode),
            lorebooks = emptyList(),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        assertEquals(3, step1.size)
        assertEquals("Stay concise.", step1[1].toText())

        // Step 2 of same turn (tool result appended): [system, u1, toolStep] -> stays pinned BEFORE u1!
        val step2 = transformMessages(
            messages = listOf(system, u1, toolStep),
            assistant = assistant,
            modeInjections = listOf(depthMode),
            lorebooks = emptyList(),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        assertEquals(4, step2.size)
        assertEquals(
            step1.map { it.role to it.parts },
            step2.take(step1.size).map { it.role to it.parts },
        )
        assertEquals(u1.id, step2[2].id)
        assertEquals(toolStep.id, step2[3].id)
    }

    @Test
    fun reAnchorsCleanlyAfterCompactionCheckpointDropsOldAnchor() {
        val store = ConversationAnchorStore()
        val convId = "conv-compact"
        val u1 = UIMessage.user("old turn")
        val checkpoint = UIMessage.user("summary checkpoint").copy(isContextCheckpoint = true)
        val u2 = UIMessage.user("new turn after compaction")

        assertTrue(store.syncSnapshot(convId, listOf(u1), AnchorSlot.MEMORY_STATE, "<memory_system>v1</memory_system>"))
        val before = store.apply(convId, listOf(u1))
        assertTrue("<memory_system>v1</memory_system>" in before.single().toText())

        // After compaction, u1 is no longer in window -> anchor invalidates & cleanly re-anchors to u2
        val postWindow = listOf(checkpoint, u2)
        assertTrue(store.syncSnapshot(convId, postWindow, AnchorSlot.MEMORY_STATE, "<memory_system>v1</memory_system>"))
        val after = store.apply(convId, postWindow)
        assertEquals("summary checkpoint", after[0].toText())
        assertTrue("<memory_system>v1</memory_system>" in after[1].toText())
    }

    @Test
    fun avoidsAppendingAnchoredContextIntoUploadFilePart() {
        val upload = UIMessagePart.Text("<UploadFile name=\"report.txt\">" + "x".repeat(5_000) + "</UploadFile>")
        val user = UIMessage.user("").copy(parts = listOf(upload))
        val updated = appendDynamicContextToMessage(user, "<memory_system>profile</memory_system>")
        assertEquals(2, updated.parts.size)
        assertEquals(upload, updated.parts[0])
        assertEquals(UIMessagePart.Text("<memory_system>profile</memory_system>"), updated.parts[1])
    }

    @Test
    fun clearsMemoryAndRecallAnchorsWhenSwitchingAssistantOrMemoryLibrary() {
        val store = ConversationAnchorStore()
        val convId = "conv-scope"
        val u1 = UIMessage.user("tell me my router password")
        val a1 = UIMessage.assistant("Noted.")
        val u2 = UIMessage.user("hello assistant B")

        // Assistant A with private memory library A
        store.ensureAssistantScope(convId, "assistant-A")
        assertTrue(
            store.syncSnapshot(
                convId,
                listOf(u1),
                AnchorSlot.MEMORY_STATE,
                "<memory_system>SECRET_A</memory_system>",
                scopeKey = "mem-A|true",
            )
        )
        MemoryPreRecall.recallWithAnchors(
            conversationId = convId,
            messages = listOf(u1),
            memories = listOf(MemoryFile("/secret_a.md", "- router password is SECRET_PASS_A", 1)),
            queryText = u1.toText(),
            stabilizePrefix = true,
            scopeKey = "mem-A|true",
            anchorStore = store,
        )
        val reqA = store.apply(convId, listOf(u1))
        assertTrue("SECRET_A" in reqA.single().toText())
        assertTrue("SECRET_PASS_A" in reqA.single().toText())

        // Move conversation to Assistant B with memory library B -> A's private memories MUST NOT leak
        store.ensureAssistantScope(convId, "assistant-B")
        val turnB = listOf(u1, a1, u2)
        assertTrue(
            store.syncSnapshot(
                convId,
                turnB,
                AnchorSlot.MEMORY_STATE,
                "<memory_system>PUBLIC_B</memory_system>",
                scopeKey = "mem-B|true",
            )
        )
        MemoryPreRecall.recallWithAnchors(
            conversationId = convId,
            messages = turnB,
            memories = emptyList(),
            queryText = u2.toText(),
            stabilizePrefix = true,
            scopeKey = "mem-B|true",
            anchorStore = store,
        )
        val reqB = store.apply(convId, turnB)
        val allBText = reqB.joinToString("\n") { it.toText() }
        assertFalse("SECRET_A" in allBText)
        assertFalse("SECRET_PASS_A" in allBText)
        assertTrue("PUBLIC_B" in reqB.last().toText())
    }

    @Test
    fun invalidatesDeletedMemoryFileFromRecallAnchors() {
        val store = ConversationAnchorStore()
        val convId = "conv-mem-delete"
        val u1 = UIMessage.user("check router notes")
        val a1 = UIMessage.assistant("Done")
        val u2 = UIMessage.user("continue")
        val fileA = MemoryFile("/secret.md", "- router notes confidential", 1)

        MemoryPreRecall.recallWithAnchors(convId, listOf(u1), listOf(fileA), u1.toText(), true, "mem|true", store)
        assertTrue("confidential" in store.apply(convId, listOf(u1)).single().toText())

        // User deletes /secret.md -> next turn must drop old recall block referencing /secret.md
        MemoryPreRecall.recallWithAnchors(convId, listOf(u1, a1, u2), emptyList(), u2.toText(), true, "mem|true", store)
        assertFalse("confidential" in store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() })
    }

    @Test
    fun reAnchorsSnapshotImmediatelyWhenMidTurnTruncationDropsOldAnchor() {
        val store = ConversationAnchorStore()
        val convId = "conv-mid-turn-trunc"
        val u1 = UIMessage.user("u1")
        val a1 = UIMessage.assistant("a1")
        val u2 = UIMessage.user("u2")
        val a2 = UIMessage.assistant("a2")
        val u3 = UIMessage.user("u3")
        val a3Tool = UIMessage.assistant("tool step")

        // Turn 1: memory anchored on u1
        assertTrue(
            store.syncSnapshot(convId, listOf(u1), AnchorSlot.MEMORY_STATE, "<memory_system>MEM</memory_system>")
        )
        // Turn 3 Step 1: memory still anchored on u1, frozenTurnBySlot becomes u3
        val step1Window = listOf(u1, a1, u2, a2, u3)
        assertTrue(
            store.syncSnapshot(convId, step1Window, AnchorSlot.MEMORY_STATE, "<memory_system>MEM</memory_system>")
        )
        assertTrue("MEM" in store.apply(convId, step1Window)[0].toText())

        // Step 2 on SAME turn u3: a3Tool appended and limitContext drops u1 & a1 -> MUST re-anchor onto u3!
        val step2Window = listOf(u2, a2, u3, a3Tool)
        assertTrue(
            store.syncSnapshot(convId, step2Window, AnchorSlot.MEMORY_STATE, "<memory_system>MEM</memory_system>")
        )
        val applied2 = store.apply(convId, step2Window)
        assertTrue("Memory must be re-anchored onto u3 instead of disappearing", "MEM" in applied2[2].toText())
    }

    @Test
    fun invalidatesLorebookAndExtensionAnchorsOnConfigOrModelChange() {
        val store = ConversationAnchorStore()
        val convId = "conv-config-change"
        val entryId = Uuid.random()
        val entryV1 = PromptInjection.RegexInjection(
            id = entryId,
            name = "Dragon Lore",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "Old dragon lore",
            keywords = listOf("dragon"),
            scanDepth = 2,
            constantActive = false,
        )
        val bookV1 = Lorebook(name = "Book", entries = listOf(entryV1))
        val assistant = Assistant(lorebookIds = setOf(bookV1.id))
        val u1 = UIMessage.user("dragon")
        val a1 = UIMessage.assistant("reply")
        val u2 = UIMessage.user("tell me more")

        transformMessages(
            messages = listOf(u1),
            assistant = assistant,
            modeInjections = emptyList(),
            lorebooks = listOf(bookV1),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
            placeholderScope = "model-a",
        )
        assertTrue("Old dragon lore" in store.apply(convId, listOf(u1)).single().toText())

        // Disable the entry -> old lorebook content MUST be invalidated immediately
        val bookDisabled = bookV1.copy(entries = listOf(entryV1.copy(enabled = false)))
        transformMessages(
            messages = listOf(u1, a1, u2),
            assistant = assistant,
            modeInjections = emptyList(),
            lorebooks = listOf(bookDisabled),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
            placeholderScope = "model-a",
        )
        assertFalse("Old dragon lore" in store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() })

        // Extension scope change A+B -> B invalidates old A+B snapshot
        assertTrue(
            store.syncSnapshot(
                convId,
                listOf(u1),
                AnchorSlot.EXTENSION_PROMPT,
                "<extension_context>A and B</extension_context>",
                scopeKey = "ext-a,ext-b",
            )
        )
        assertTrue(
            store.syncSnapshot(
                convId,
                listOf(u1, a1, u2),
                AnchorSlot.EXTENSION_PROMPT,
                "<extension_context>Only B</extension_context>",
                scopeKey = "ext-b",
            )
        )
        val extApplied = store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() }
        assertFalse("A and B" in extApplied)
        assertTrue("Only B" in extApplied)
    }

    @Test
    fun doesNotMarkUnrenderedBudgetOverflowChunksAsInjected() {
        val store = ConversationAnchorStore()
        val convId = "conv-budget"
        val u1 = UIMessage.user("router")
        val a1 = UIMessage.assistant("ok")
        val u2 = UIMessage.user("router")

        val item1 = MemoryPreRecall.RecallChunk(MemoryFile("/a.md", "router A", 1), "router A " + "a".repeat(200))
        val item2 = MemoryPreRecall.RecallChunk(MemoryFile("/b.md", "router B", 2), "router B " + "b".repeat(200))

        // Tight budget fits only item1, drops item2 -> item2 must NOT be marked as injected
        store.appendDeduped(
            conversationId = convId,
            messages = listOf(u1),
            slot = AnchorSlot.MEMORY_RECALL,
            items = listOf(item1, item2),
            keyOf = { it.dedupKey },
            maxTotalChars = 420,
            render = { fresh, remaining -> MemoryPreRecall.renderChunksWithKeys(fresh, remaining) },
        )
        val firstApplied = store.apply(convId, listOf(u1)).single().toText()
        assertTrue("/a.md" in firstApplied)
        assertFalse("/b.md" in firstApplied)

        // Next turn with larger remaining budget -> item2 CAN now be injected (and item1 stays deduped)
        store.appendDeduped(
            conversationId = convId,
            messages = listOf(u1, a1, u2),
            slot = AnchorSlot.MEMORY_RECALL,
            items = listOf(item1, item2),
            keyOf = { it.dedupKey },
            maxTotalChars = 1200,
            render = { fresh, remaining -> MemoryPreRecall.renderChunksWithKeys(fresh, remaining) },
        )
        val secondApplied = store.apply(convId, listOf(u1, a1, u2))
        assertTrue("/b.md" in secondApplied.last().toText())
        assertFalse("/a.md" in secondApplied.last().toText())
    }

    @Test
    fun ephemeralCompressionSnapshotDoesNotCorruptLiveAnchors() {
        val live = ConversationAnchorStore()
        val convId = "conv-partial-compact"
        val u1 = UIMessage.user("turn 1")
        val a1 = UIMessage.assistant("reply 1")
        val u2 = UIMessage.user("turn 2 kept recent")

        assertTrue(live.syncSnapshot(convId, listOf(u1), AnchorSlot.MEMORY_STATE, "<memory_system>v1</memory_system>"))
        assertTrue(
            live.syncSnapshot(convId, listOf(u1, a1, u2), AnchorSlot.MEMORY_STATE, "<memory_system>v2</memory_system>")
        )

        // Partial compression uses an ephemeral snapshot copy on prefix [u1, a1] (omitting u2)
        val ephemeral = live.snapshotCopy(convId)
        ephemeral.apply(convId, listOf(u1, a1))

        // Live store MUST still preserve u2's v2 anchor untouched!
        val liveAfter = live.apply(convId, listOf(u1, a1, u2))
        assertTrue("<memory_system>v1</memory_system>" in liveAfter[0].toText())
        assertTrue("<memory_system>v2</memory_system>" in liveAfter[2].toText())
    }

    @Test
    fun pinsDepthInjectionToStableNonSyntheticMessageAcrossSteps() {
        val store = ConversationAnchorStore()
        val convId = "conv-stable-depth"
        val depthMode = PromptInjection.ModeInjection(
            name = "Depth",
            position = InjectionPosition.AT_DEPTH,
            injectDepth = 2,
            role = MessageRole.USER,
            content = "Pinned note",
        )
        val assistant = Assistant(modeInjectionIds = setOf(depthMode.id))
        val u1 = UIMessage.user("hello")
        val toolStep = UIMessage.assistant("tool output")

        // Each step rebuilds a fresh synthetic time_reminder with a brand-new random Uuid!
        val step1 = transformMessages(
            messages = listOf(UIMessage.user("<time_reminder/>").copy(isSynthetic = true), u1),
            assistant = assistant,
            modeInjections = listOf(depthMode),
            lorebooks = emptyList(),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        val step2 = transformMessages(
            messages = listOf(UIMessage.user("<time_reminder/>").copy(isSynthetic = true), u1, toolStep),
            assistant = assistant,
            modeInjections = listOf(depthMode),
            lorebooks = emptyList(),
            conversationId = convId,
            stabilizePrefix = true,
            anchorStore = store,
        )
        // Must stay at the EXACT same index relative to u1 across both steps (zero drift across synthetic reminder!)
        val pinnedIndex1 = step1.indexOfFirst { it.toText() == "Pinned note" }
        val u1Index1 = step1.indexOfFirst { it.id == u1.id }
        val pinnedIndex2 = step2.indexOfFirst { it.toText() == "Pinned note" }
        val u1Index2 = step2.indexOfFirst { it.id == u1.id }
        assertEquals(u1Index1 - 1, pinnedIndex1)
        assertEquals(u1Index2 - 1, pinnedIndex2)
    }

    @Test
    fun evictsDeletedMemoryFileFromHistoricalMemoryStateSnapshots() {
        val store = ConversationAnchorStore()
        val convId = "conv-delete-profile"
        val u1 = UIMessage.user("u1")
        val a1 = UIMessage.assistant("a1")
        val u2 = UIMessage.user("u2")

        assertTrue(
            store.syncSnapshot(
                convId,
                listOf(u1),
                AnchorSlot.MEMORY_STATE,
                "<memory_system>PROFILE_SECRET</memory_system>",
                scopeKey = "mem|true",
                sourcePaths = setOf("/profile.md", "/preferences.md"),
            )
        )
        assertTrue("PROFILE_SECRET" in store.apply(convId, listOf(u1)).single().toText())

        // User deletes /profile.md -> retainSourcePaths must evict the old snapshot containing PROFILE_SECRET
        store.retainSourcePaths(convId, AnchorSlot.MEMORY_STATE, setOf("/preferences.md"))
        assertTrue(
            store.syncSnapshot(
                convId,
                listOf(u1, a1, u2),
                AnchorSlot.MEMORY_STATE,
                "<memory_system>PREFS_ONLY</memory_system>",
                scopeKey = "mem|true",
                sourcePaths = setOf("/preferences.md"),
            )
        )
        val applied = store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() }
        assertFalse("PROFILE_SECRET" in applied)
        assertTrue("PREFS_ONLY" in applied)
    }

    @Test
    fun invalidatesLorebookAnchorWhenTriggerKeywordsChange() {
        val store = ConversationAnchorStore()
        val convId = "conv-lore-trigger"
        val entry = PromptInjection.RegexInjection(
            name = "Keyword Entry",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "Secret lore",
            keywords = listOf("dragon"),
            scanDepth = 2,
            constantActive = false,
        )
        val book = Lorebook(name = "Book", entries = listOf(entry))
        val assistant = Assistant(lorebookIds = setOf(book.id))
        val u1 = UIMessage.user("dragon")
        val a1 = UIMessage.assistant("ok")
        val u2 = UIMessage.user("next")

        transformMessages(listOf(u1), assistant, emptyList(), listOf(book), convId, true, store)
        assertTrue("Secret lore" in store.apply(convId, listOf(u1)).single().toText())

        // Clearing trigger keywords makes the entry untriggerable -> stale anchor MUST be cleared
        val updatedBook = book.copy(entries = listOf(entry.copy(keywords = emptyList())))
        transformMessages(listOf(u1, a1, u2), assistant, emptyList(), listOf(updatedBook), convId, true, store)
        assertFalse("Secret lore" in store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() })
    }

    @Test
    fun skipsIncompleteTrailingChunkInsteadOfTruncatingAndLockingItOut() {
        val store = ConversationAnchorStore()
        val convId = "conv-partial-chunk"
        val u1 = UIMessage.user("topic")
        val a1 = UIMessage.assistant("ok")
        val u2 = UIMessage.user("topic")

        // 5 chunks of 480 chars each: 4 fit in 2400 budget, 5th has only ~70 chars left and must be SKIPPED (not truncated)
        val chunks = (1..5).map { idx ->
            MemoryPreRecall.RecallChunk(
                MemoryFile("/f$idx.md", "body", idx.toLong()),
                "chunk-$idx-" + "x".repeat(470),
            )
        }
        store.appendDeduped(
            conversationId = convId,
            messages = listOf(u1),
            slot = AnchorSlot.MEMORY_RECALL,
            items = chunks,
            keyOf = { it.dedupKey },
            maxTotalChars = 2400,
            render = { fresh, remaining -> MemoryPreRecall.renderChunksWithKeys(fresh, remaining) },
        )
        val firstText = store.apply(convId, listOf(u1)).single().toText()
        assertTrue("/f4.md" in firstText)
        assertFalse("/f5.md" in firstText)

        // On Turn 2 with additional conversation budget, chunk 5 must be recalled in full!
        store.appendDeduped(
            conversationId = convId,
            messages = listOf(u1, a1, u2),
            slot = AnchorSlot.MEMORY_RECALL,
            items = chunks,
            keyOf = { it.dedupKey },
            maxTotalChars = 8000,
            render = { fresh, remaining -> MemoryPreRecall.renderChunksWithKeys(fresh, remaining) },
        )
        val secondLastText = store.apply(convId, listOf(u1, a1, u2)).last().toText()
        assertTrue("/f5.md" in secondLastText)
        assertTrue("chunk-5-" + "x".repeat(470) in secondLastText)
    }

    @Test
    fun invalidateMemoryPathPurgesSnapshotsAndRecallsEvenBeforeSamePathRecreation() {
        val store = ConversationAnchorStore()
        val convId = "conv-mem-recreate"
        val memoryId = "mem-lib-1"
        val scope = "$memoryId|true"
        val u1 = UIMessage.user("u1")
        val a1 = UIMessage.assistant("a1")
        val u2 = UIMessage.user("u2")

        // Step 1: anchor MEMORY_STATE and MEMORY_RECALL referencing /profile.md
        assertTrue(
            store.syncSnapshot(
                conversationId = convId,
                messages = listOf(u1),
                slot = AnchorSlot.MEMORY_STATE,
                text = "<memory_system>OLD_SECRET_PROFILE</memory_system>",
                scopeKey = scope,
                sourcePaths = setOf("/profile.md"),
            )
        )
        assertTrue(
            store.appendDeduped(
                conversationId = convId,
                messages = listOf(u1),
                slot = AnchorSlot.MEMORY_RECALL,
                items = listOf("k1"),
                keyOf = { it },
                maxTotalChars = 8000,
                scopeKey = scope,
                render = { _, _ ->
                    RenderedAnchor(
                        text = "<memory_pre_recall>OLD_SECRET_RECALL</memory_pre_recall>",
                        includedKeys = setOf("k1"),
                        sourcePaths = setOf("/profile.md"),
                    )
                },
            )
        )

        // MemoryRepository.deleteFile triggers invalidateMemoryPath immediately (same turn OR before recreate)
        store.invalidateMemoryPath(memoryId, "/profile.md")

        // Even if /profile.md is recreated with new content at the exact same path on the same turn or next turn,
        // the old deleted content MUST NOT survive in historical snapshots or recalls.
        assertTrue(
            store.syncSnapshot(
                conversationId = convId,
                messages = listOf(u1),
                slot = AnchorSlot.MEMORY_STATE,
                text = "<memory_system>NEW_PUBLIC_PROFILE</memory_system>",
                scopeKey = scope,
                sourcePaths = setOf("/profile.md"),
            )
        )
        val sameTurnApplied = store.apply(convId, listOf(u1)).single().toText()
        assertFalse("OLD_SECRET_PROFILE" in sameTurnApplied)
        assertFalse("OLD_SECRET_RECALL" in sameTurnApplied)
        assertTrue("NEW_PUBLIC_PROFILE" in sameTurnApplied)

        val nextTurnApplied = store.apply(convId, listOf(u1, a1, u2)).joinToString("\n") { it.toText() }
        assertFalse("OLD_SECRET_PROFILE" in nextTurnApplied)
        assertFalse("OLD_SECRET_RECALL" in nextTurnApplied)
        assertTrue("NEW_PUBLIC_PROFILE" in nextTurnApplied)
    }

    @Test
    fun dynamicLorebookEvictsOldestInactiveOnOverflowAndFallsBackInlineForOversized() {
        val store = ConversationAnchorStore()
        val convId = "conv-lore-overflow"
        val e1 = PromptInjection.RegexInjection(
            name = "Chapter 1",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "LORE_ONE_" + "a".repeat(13_000),
            keywords = listOf("alpha"),
            scanDepth = 1,
            constantActive = false,
        )
        val e2 = PromptInjection.RegexInjection(
            name = "Chapter 2",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "LORE_TWO_" + "b".repeat(13_000),
            keywords = listOf("beta"),
            scanDepth = 1,
            constantActive = false,
        )
        val eHuge = PromptInjection.RegexInjection(
            name = "Oversized",
            position = InjectionPosition.AFTER_SYSTEM_PROMPT,
            content = "LORE_HUGE_" + "c".repeat(25_000),
            keywords = listOf("gamma"),
            scanDepth = 1,
            constantActive = false,
        )
        val book = Lorebook(name = "Book", entries = listOf(e1, e2, eHuge))
        val assistant = Assistant(lorebookIds = setOf(book.id))
        val sys = UIMessage.system("System")
        val u1 = UIMessage.user("alpha")
        val a1 = UIMessage.assistant("ok")
        val u2 = UIMessage.user("beta")
        val a2 = UIMessage.assistant("ok")
        val u3 = UIMessage.user("gamma")

        // Turn 1: E1 (13K) anchored on U1
        val t1Transformed =
            transformMessages(listOf(sys, u1), assistant, emptyList(), listOf(book), convId, true, store)
        val t1Applied = store.apply(convId, t1Transformed)
        assertTrue("LORE_ONE_" in t1Applied[1].toText())

        // Turn 2: E2 (13K) overflows 24K cap -> evicts inactive E1 and anchors E2 on U2 (system #0 stays clean)
        val t2Transformed = transformMessages(
            listOf(sys, u1, a1, u2),
            assistant,
            emptyList(),
            listOf(book),
            convId,
            true,
            store,
        )
        val t2Applied = store.apply(convId, t2Transformed)
        assertEquals("System", t2Applied[0].toText())
        assertFalse("LORE_ONE_" in t2Applied[1].toText())
        assertTrue("LORE_TWO_" in t2Applied[3].toText())

        // Turn 3: E_huge (25K > 24K cap) cannot fit in anchor -> falls back inline instead of silently dropping
        val t3Transformed = transformMessages(
            listOf(sys, u1, a1, u2, a2, u3),
            assistant,
            emptyList(),
            listOf(book),
            convId,
            true,
            store,
        )
        val t3Applied = store.apply(convId, t3Transformed)
        val t3AllText = t3Applied.joinToString("\n") { it.toText() }
        assertTrue("LORE_HUGE_" in t3AllText)
    }
}
