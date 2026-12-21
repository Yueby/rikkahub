package me.rerere.rikkahub.enhancement.context

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.enhancement.extensions.ExtensionPromptTransformer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PrefixStabilizerTest {
    @Test
    fun freezesDateUntilConversationIsCleared() {
        var today = LocalDate.of(2026, 12, 21)
        val dates = ConversationDates({ today }, LocalDate::toString)
        val messages = listOf(UIMessage.system("{{CUR_DATE}} / {cur_date}"))
        fun resolve(id: String) = dates.stabilize(messages, id, true).single().toText()

        assertEquals("2026-12-21 / 2026-12-21", resolve("chat"))
        today = today.plusDays(1)
        assertEquals("2026-12-21 / 2026-12-21", resolve("chat"))
        assertEquals("2026-12-22 / 2026-12-22", resolve("other"))
        dates.clear("chat")
        assertEquals("2026-12-22 / 2026-12-22", resolve("chat"))
    }

    @Test
    fun leavesPlaceholdersAloneWhenDisabledOrConversationIsMissing() {
        val dates = ConversationDates()
        val messages = listOf(UIMessage.system("{{cur_date}}"))
        assertSame(messages, dates.stabilize(messages, "chat", false))
        assertSame(messages, dates.stabilize(messages, null, true))
    }

    @Test
    fun mergesExtensionIntoLatestRealUserAndPreservesExistingMessages() {
        val prefix = listOf(
            UIMessage.system("system"),
            UIMessage.user("old"),
            UIMessage.assistant("answer"),
            UIMessage.user("<time_reminder/>").copy(isSynthetic = true)
        )
        val latest = UIMessage.user("new")
        val messages = prefix + latest
        val result = ExtensionPromptTransformer.injectPrompt(messages, "dynamic", stabilize = true)
        assertEquals(prefix, result.dropLast(1))
        assertEquals(latest.id, result.last().id)
        assertEquals("new\n\n<extension_context>\ndynamic\n</extension_context>", result.last().toText())
        val systemOnly = prefix.take(1)
        assertEquals(systemOnly, ExtensionPromptTransformer.injectPrompt(systemOnly, "dynamic", true).dropLast(1))
        assertTrue(ExtensionPromptTransformer.injectPrompt(systemOnly, "dynamic", true).last().isSynthetic)
        val legacy = ExtensionPromptTransformer.injectPrompt(messages, "dynamic", stabilize = false)
        assertEquals("system\n\ndynamic", legacy.first().toText())
        assertEquals(messages.drop(1), legacy.drop(1))
    }

    @Test
    fun preservesHistoricalPrefixAndClaudeUserBreakpointAcrossThreeTurns() {
        val system = UIMessage.system("system")
        val users = List(3) { UIMessage.user("user ${it + 1}") }
        val assistants = List(2) { UIMessage.assistant("answer ${it + 1}") }
        val history = listOf(system, users[0], assistants[0], users[1], assistants[1], users[2])
        val memories = listOf(MemoryFile("/user.md", "user memory", 0))
        val requests = users.indices.map { turn ->
            val messages = history.take(2 + 2 * turn)
            val extension = ExtensionPromptTransformer.injectPrompt(messages, "extension $turn", true)
            MemoryPreRecall.recall(extension, memories).also { request ->
                assertEquals(messages.size, request.size)
                assertTrue(request.zipWithNext().none { (first, second) ->
                    first.role == MessageRole.USER && second.role == MessageRole.USER
                })
                assertEquals("user ${turn + 1}", request.last().toText().substringBefore("\n"))
                assertTrue("<extension_context>" in request.last().toText())
                assertTrue("<memory_pre_recall>" in request.last().toText())
                if (turn >
                    0) {
                    assertEquals(users[turn - 1], request.filter { it.role == MessageRole.USER }.dropLast(1).last())
                }
            }
        }
        assertEquals(requests[1].take(3), requests[2].take(3))
    }

    @Test
    fun addsTextToAnAttachmentOnlyUserMessage() {
        val image = UIMessagePart.Image("file:///image.png")
        val user = UIMessage.user("").copy(parts = listOf(image))
        val result = appendDynamicContextToLatestRealUser(listOf(user), "context").single()
        assertEquals(listOf(image, UIMessagePart.Text("context")), result.parts)
        assertEquals(user.id, result.id)
    }
}
