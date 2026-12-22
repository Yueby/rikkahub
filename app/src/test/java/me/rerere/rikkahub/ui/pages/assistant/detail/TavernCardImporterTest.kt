package me.rerere.rikkahub.ui.pages.assistant.detail

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.InjectionPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TavernCardImporterTest {
    @Test
    fun importsV2PromptGreetingsAndLorebookArray() {
        val result = parseTavernCard(
            Json.parseToJsonElement(
                """
                {
                  "spec": "chara_card_v2",
                  "data": {
                    "name": "Casey",
                    "system_prompt": "Stay in character.",
                    "description": "A sailor.",
                    "personality": "Curious.",
                    "scenario": "At the harbor.",
                    "first_mes": "Welcome aboard.",
                    "alternate_greetings": ["Good morning.", " ", null, 1, "Ahoy!"],
                    "mes_example": "Casey: Set sail!",
                    "post_history_instructions": "Keep the story moving.",
                    "character_book": {
                      "name": "The Harbor",
                      "description": "Local knowledge.",
                      "scan_depth": 6,
                      "entries": [
                        {
                          "name": "Lighthouse", "content": "A red tower.", "constant": true,
                          "keys": ["light"], "secondary_keys": ["tower", "light"],
                          "position": "before_char", "insertion_order": 12,
                          "case_sensitive": true, "use_regex": true
                        },
                        {"comment": "Boats", "content": "Three boats.", "position": "after_char",
                         "priority": 9, "insertion_order": 3, "enabled": false},
                        {"name": "Empty", "content": " "}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ).jsonObject,
        )

        val assistant = result.assistant
        assertEquals("Casey", assistant.name)
        assertEquals("Welcome aboard.", assistant.presetMessages.single().toText())
        assertEquals(listOf("Good morning.", "Ahoy!"), assistant.alternateGreetings)
        assertEquals(Avatar.Dummy, assistant.avatar)
        assertFalse(assistant.useAssistantAvatar)
        assertNull(assistant.background)
        listOf(
            "You are roleplaying as Casey.",
            "Stay in character.",
            "A sailor.",
            "Curious.",
            "At the harbor.",
            "## Example Dialogue\nCasey: Set sail!",
            "## Post-History Instructions\nKeep the story moving.",
        ).forEach { assertTrue(assistant.systemPrompt.contains(it)) }

        val lorebook = requireNotNull(result.lorebook)
        assertEquals(setOf(lorebook.id), assistant.lorebookIds)
        assertEquals("The Harbor", lorebook.name)
        assertEquals("Local knowledge.", lorebook.description)
        assertEquals(2, lorebook.entries.size)
        val (lighthouse, boats) = lorebook.entries
        assertEquals("Lighthouse", lighthouse.name)
        assertEquals("A red tower.", lighthouse.content)
        assertEquals(listOf("light", "tower"), lighthouse.keywords)
        assertEquals(12, lighthouse.priority)
        assertEquals(6, lighthouse.scanDepth)
        assertEquals(InjectionPosition.BEFORE_SYSTEM_PROMPT, lighthouse.position)
        assertTrue(lighthouse.enabled)
        assertTrue(lighthouse.constantActive)
        assertTrue(lighthouse.caseSensitive)
        assertTrue(lighthouse.useRegex)
        assertEquals("Boats", boats.name)
        assertEquals(9, boats.priority)
        assertEquals(InjectionPosition.AFTER_SYSTEM_PROMPT, boats.position)
        assertFalse(boats.enabled)
    }

    @Test
    fun importsV3LorebookMapRegexScriptsAndPngUri() {
        val avatarUri = "file:///cards/river-avatar.png"
        val backgroundUri = "file:///cards/river-background.png"
        val result = parseTavernCard(
            Json.parseToJsonElement(
                """
                {
                  "spec": "chara_card_v3",
                  "data": {
                    "name": "River",
                    "character_book": {
                      "entries": {
                        "3": {"content": "At the bridge.", "disable": true, "key": ["bridge"],
                              "extensions": {"position": 4, "depth": 2, "role": 2}},
                        "7": {"content": "At the bank.", "position": "at_depth", "depth": 5, "role": "user"}
                      }
                    },
                    "extensions": {
                      "regex_scripts": [
                        {"scriptName": "Greeting", "findRegex": "/hello/gi", "replaceString": "hi",
                         "placement": [1, 2], "markdownOnly": true, "minDepth": 1, "maxDepth": 4},
                        {"scriptName": "Spacing", "findRegex": "/^word.$/ms", "disabled": true},
                        {"findRegex": " "},
                        {"findRegex": "//i"},
                        {"findRegex": "/[/g"}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ).jsonObject,
            avatarUri = avatarUri,
            backgroundUri = backgroundUri,
        )

        val assistant = result.assistant
        assertEquals(Avatar.Image(avatarUri), assistant.avatar)
        assertTrue(assistant.useAssistantAvatar)
        assertEquals(backgroundUri, assistant.background)
        assertTrue(assistant.presetMessages.isEmpty())
        val lorebook = requireNotNull(result.lorebook)
        assertEquals("River Lorebook", lorebook.name)
        assertEquals(setOf(lorebook.id), assistant.lorebookIds)
        val (bridge, bank) = lorebook.entries
        assertEquals(InjectionPosition.AT_DEPTH, bridge.position)
        assertEquals(2, bridge.injectDepth)
        assertEquals(MessageRole.ASSISTANT, bridge.role)
        assertEquals(listOf("bridge"), bridge.keywords)
        assertFalse(bridge.enabled)
        assertEquals(InjectionPosition.AT_DEPTH, bank.position)
        assertEquals(5, bank.injectDepth)
        assertEquals(MessageRole.USER, bank.role)

        assertEquals(2, assistant.regexes.size)
        val (greeting, spacing) = assistant.regexes
        assertEquals("Greeting", greeting.name)
        assertEquals("(?i)hello", greeting.findRegex)
        assertEquals("hi hi", "HELLO hello".replace(Regex(greeting.findRegex), greeting.replaceString))
        assertEquals(setOf(AssistantAffectScope.USER, AssistantAffectScope.ASSISTANT), greeting.affectingScope)
        assertTrue(greeting.enabled)
        assertTrue(greeting.visualOnly)
        assertEquals(1, greeting.minDepth)
        assertEquals(4, greeting.maxDepth)
        assertEquals("(?ms)^word.$", spacing.findRegex)
        assertEquals(setOf(AssistantAffectScope.ASSISTANT), spacing.affectingScope)
        assertFalse(spacing.enabled)
    }

    @Test
    fun emptyLorebookIsNotBoundAndOldAssistantJsonUsesDefaultGreetings() {
        val result = parseTavernCard(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v3","data":{"name":"River","character_book":{"entries":[]}}}""",
            ).jsonObject,
        )

        assertNull(result.lorebook)
        assertTrue(result.assistant.lorebookIds.isEmpty())
        assertTrue(Json.decodeFromString<Assistant>("""{"name":"Existing assistant"}""").alternateGreetings.isEmpty())
    }
}
