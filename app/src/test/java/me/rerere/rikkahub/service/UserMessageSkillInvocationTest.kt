package me.rerere.rikkahub.service

import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.EXPLICIT_SKILL_INVOCATION_METADATA_KEY
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class UserMessageSkillInvocationTest {
    private val skill = "manual-skill"

    @Test
    fun `recognizes a skill enabled only on the conversation`() {
        val part = prepare("/$skill", storedSkills = emptySet(), conversationSkills = setOf(skill))

        assertEquals(JsonPrimitive(skill), part.metadata?.get(EXPLICIT_SKILL_INVOCATION_METADATA_KEY))
    }

    @Test
    fun `does not recognize a stored assistant skill disabled on the conversation`() {
        val part = prepare("/$skill", storedSkills = setOf(skill), conversationSkills = emptySet())

        assertNull(part.metadata?.get(EXPLICIT_SKILL_INVOCATION_METADATA_KEY))
    }

    @Test
    fun `a user regex cannot turn ordinary text into a confirmed skill invocation`() {
        val part = prepare("shorthand")

        assertEquals("/$skill", part.text)
        assertNull(part.metadata?.get(EXPLICIT_SKILL_INVOCATION_METADATA_KEY))
    }

    @Test
    fun `a user regex preserves confirmation when it rewrites a typed invocation`() {
        val part = prepare("/$skill original")

        assertEquals("/$skill rewritten", part.text)
        assertEquals(JsonPrimitive(skill), part.metadata?.get(EXPLICIT_SKILL_INVOCATION_METADATA_KEY))
    }

    private fun prepare(
        text: String,
        storedSkills: Set<String> = setOf(skill),
        conversationSkills: Set<String> = setOf(skill),
    ): UIMessagePart.Text {
        val assistant = Assistant(
            enabledSkills = storedSkills,
            regexes = listOf(regex("^shorthand$", "/$skill"), regex("original", "rewritten")),
        )
        val conversation = Conversation(
            assistantId = assistant.id,
            messageNodes = emptyList(),
            config = ConversationConfig(enabledSkills = conversationSkills),
        )
        return Settings(assistants = listOf(assistant))
            .prepareUserMessageParts(conversation, listOf(UIMessagePart.Text(text)))
            .single() as UIMessagePart.Text
    }

    private fun regex(pattern: String, replacement: String) = AssistantRegex(
        id = Uuid.random(),
        findRegex = pattern,
        replaceString = replacement,
        affectingScope = setOf(AssistantAffectScope.USER),
    )
}
