package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.eligibleHistoryMessageIds
import me.rerere.rikkahub.data.ai.transformers.MISSING_OCR_MODEL
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class TransientContextPrunerTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun foldsOldAttachmentsAndKeepsToolPairingAndTwoRecentTurns() {
        val image = UIMessagePart.Image("file:///image.png")
        val document = UIMessagePart.Text("<UploadFile name=\"notes.txt\">" + "d".repeat(5_000))
        val tool = UIMessagePart.Tool(
            "call-id",
            "scrape_web",
            """{"url":"https://example.com"}""",
            listOf(UIMessagePart.Text("t".repeat(2_000)))
        )
        val old = UIMessage.user("old").copy(parts = listOf(image, document))
        val oldReply = UIMessage.assistant("").copy(parts = listOf(tool))
        val recent = listOf(
            UIMessage.user("prior").copy(parts = listOf(image)),
            UIMessage.assistant("").copy(parts = listOf(tool)),
            UIMessage.user("latest").copy(parts = listOf(document)),
        )
        val messages = listOf(old, oldReply) + recent
        val model = Model(abilities = listOf(ModelAbility.TOOL))
        val result = TransientContextPruner.prune(messages, true, model)
        assertEquals(recent, result.drop(2))
        assertTrue(result[0].parts.all { it is UIMessagePart.Text && old.id.toString() in it.text })
        val folded = result[1].getTools().single()
        assertEquals(tool, folded.copy(output = tool.output))
        assertTrue("https://example.com" in (folded.output.single() as UIMessagePart.Text).text)
        assertSame(messages, TransientContextPruner.prune(messages, false, model))
        assertSame(messages, TransientContextPruner.prune(messages, true, Model()))
        val oneTurn = recent.takeLast(2)
        assertSame(oneTurn, TransientContextPruner.prune(oneTurn, true, model))
    }

    @Test
    fun foldsAttachmentsBeforeConversionAndKeepsUnsupportedMedia() {
        val image = UIMessagePart.Image("file:///fixture.png")
        val document = UIMessagePart.Document("file:///fixture.txt", "fixture.txt")
        val video = UIMessagePart.Video("file:///fixture.mp4")
        val audio = UIMessagePart.Audio("file:///fixture.wav")
        val old = UIMessage.user("").copy(parts = listOf(image, document, video, audio))
        val recent = UIMessage.user("").copy(parts = listOf(image, document))
        val messages = listOf(old, recent, UIMessage.user("latest"))
        val model = Model(abilities = listOf(ModelAbility.TOOL))
        val folded = TransientContextPruner.foldAttachments(messages, true, model)

        assertTrue(folded.first().parts.take(2).all { it is UIMessagePart.Text })
        assertEquals(listOf(video, audio), folded.first().parts.drop(2))
        assertEquals(messages.drop(1), folded.drop(1))
        assertEquals(folded, TransientContextPruner.prune(folded, true, model))
    }

    @Test
    fun pagesThroughAllImagesInFoldedMessages() = runBlocking {
        val images = List(6) { UIMessagePart.Image("https://example.com/image-$it.png") }
        val old = UIMessage.user("").copy(parts = images)
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(MessageNode(messages = listOf(old))),
        )
        val tool = createReadHistoryMessageTool(conversation.id, true, files.root, { setOf(old.id) }) { conversation }
        suspend fun read(offset: Int) = tool.execute(buildJsonObject {
            put("messageId", old.id.toString())
            put("mediaOffset", offset)
        })

        val first = read(0)
        assertEquals(images.take(4), first.filterIsInstance<UIMessagePart.Image>())
        assertTrue("Next mediaOffset: 4" in (first.first() as UIMessagePart.Text).text)
        assertEquals(images.drop(4), read(4).filterIsInstance<UIMessagePart.Image>())
    }

    @Test
    fun historyToolOnResumeRespectsCheckpointAndContextLimit() = runBlocking {
        val beforeCheckpoint = UIMessage.user("outside checkpoint")
        val checkpoint = UIMessage.user("summary").copy(isContextCheckpoint = true)
        val beforeWindow = UIMessage.user("outside limit")
        val latest = UIMessage.user("latest")
        val messages = listOf(beforeCheckpoint, checkpoint, beforeWindow, latest)
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = messages.map { MessageNode(messages = listOf(it)) },
        )
        val tool = createReadHistoryMessageTool(
            conversation.id,
            true,
            files.root,
            { eligibleHistoryMessageIds(messages, 1) },
        ) { conversation }
        suspend fun read(message: UIMessage) = tool.execute(buildJsonObject { put("messageId", message.id.toString()) })

        assertEquals(listOf(UIMessagePart.Text("latest")), read(latest))
        assertTrue("not found" in (read(beforeCheckpoint).single() as UIMessagePart.Text).text)
        assertTrue("not found" in (read(beforeWindow).single() as UIMessagePart.Text).text)
    }

    @Test
    fun historyToolOnlyReturnsMessagesFromItsBoundConversation() = runBlocking {
        val own = UIMessage.user("abcdef data:image/png;base64," + "A".repeat(10_000))
        val foreign = UIMessage.user("private")
        val conversation =
            Conversation(assistantId = Uuid.random(), messageNodes = listOf(MessageNode(messages = listOf(own))))
        val other = conversation.copy(
            id = Uuid.random(),
            messageNodes = listOf(MessageNode(messages = listOf(foreign)))
        )
        val tool =
            createReadHistoryMessageTool(conversation.id, false, files.root, { setOf(own.id, foreign.id) }) { id ->
                assertEquals(conversation.id, id)
                mapOf(conversation.id to conversation, other.id to other).getValue(id)
            }
        suspend fun read(message: UIMessage, offset: Int = 0, limit: Int = 12_000): String =
            (tool.execute(buildJsonObject {
                put("messageId", message.id.toString())
                put("offset", offset)
                put("limit", limit)
            }).single() as UIMessagePart.Text).text
        assertEquals("cdef\n[Next offset: 6]", read(own, 2, 4))
        assertEquals("abcdef [image]", read(own))
        assertTrue("not found" in read(foreign))
    }

    @Test
    fun historyToolRequiresSelectedAndEligibleMessages() = runBlocking {
        val selected = UIMessage.user("selected")
        val alternative = UIMessage.user("alternative")
        val later = UIMessage.user("later")
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(
                MessageNode(messages = listOf(selected, alternative), selectIndex = 0),
                MessageNode(messages = listOf(later)),
            ),
        )
        val tool =
            createReadHistoryMessageTool(conversation.id, false, files.root, { setOf(selected.id, alternative.id) }) {
                conversation
            }
        suspend fun read(message: UIMessage) = tool.execute(buildJsonObject { put("messageId", message.id.toString()) })
        assertEquals(listOf(UIMessagePart.Text("selected")), read(selected))
        val notFound = listOf(UIMessagePart.Text("[ERROR, message not found in this conversation]"))
        assertEquals(notFound, read(alternative))
        assertEquals(notFound, read(later))
    }

    @Test
    fun historyToolRejectsUnmanagedAttachmentsIncludingToolOutput() = runBlocking {
        val privateFile = files.newFolder("datastore").resolve("secret.txt").apply { writeText("private") }
        val upload = files.newFolder("upload")
        val document = UIMessagePart.Document(privateFile.toURI().toString(), privateFile.name)
        val image = UIMessagePart.Image(privateFile.toURI().toString())
        val traversal = image.copy(url = upload.resolve("../datastore/secret.txt").toURI().toString())
        val parts = listOf(document, image, traversal, UIMessagePart.Tool("call", "test", "{}", listOf(document)))
        for (part in parts) {
            for (supportsImages in listOf(false, true)) {
                assertEquals(
                    listOf(UIMessagePart.Text("[ERROR, unauthorized attachment path]")),
                    readAttachment(part, supportsImages),
                )
            }
        }
        val managedImage = UIMessagePart.Image(
            upload.resolve("image.png").apply { writeText("fixture") }.toURI().toString()
        )
        assertTrue((readAttachment(managedImage, true).last() as UIMessagePart.Image).url.startsWith("file://"))
    }

    private suspend fun readAttachment(part: UIMessagePart, supportsImages: Boolean): List<UIMessagePart> {
        val message = UIMessage.user("").copy(parts = listOf(part))
        val conversation =
            Conversation(assistantId = Uuid.random(), messageNodes = listOf(MessageNode(messages = listOf(message))))
        val tool = createReadHistoryMessageTool(conversation.id, supportsImages, files.root, { setOf(message.id) }) {
            conversation
        }
        return tool.execute(buildJsonObject { put("messageId", message.id.toString()) })
    }

    @Test
    fun syntheticReminderDoesNotCountAsUserTurn() {
        val image = UIMessagePart.Image("file:///image.png")
        val old = UIMessage.user("").copy(parts = listOf(image))
        val previous = UIMessage.user("").copy(parts = listOf(image))
        val reminder = UIMessage.user("<time_reminder>Current time: Friday</time_reminder>").copy(isSynthetic = true)
        val messages = listOf(old, previous, reminder, UIMessage.user("latest"))
        val result = TransientContextPruner.prune(messages, true, Model(abilities = listOf(ModelAbility.TOOL)))
        assertTrue(result.first().parts.single() is UIMessagePart.Text)
        assertEquals(messages.drop(1), result.drop(1))
    }

    @Test
    fun ocrFreezeRetriesFailuresAndRetainsBoundedSuccess() = runBlocking {
        val freeze = TurnOcrFreeze()
        val turn = Uuid.random()
        val url = "file:///image.png"
        val failure = "[ERROR, OCR failed]"
        assertEquals(MISSING_OCR_MODEL, freeze.get(turn, url) { MISSING_OCR_MODEL })
        assertEquals(failure, freeze.get(turn, url) { failure })
        val success = "<image_file_ocr>" + "a".repeat(16_000) + "</image_file_ocr>"
        val result = freeze.get(turn, url) { success }
        assertEquals(success.take(16_000), result)
        assertEquals(result, freeze.get(turn, url) { error("Successful OCR should be frozen") })
    }
}
