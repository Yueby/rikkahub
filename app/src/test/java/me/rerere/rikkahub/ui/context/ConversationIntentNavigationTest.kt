package me.rerere.rikkahub.ui.context

import androidx.navigation3.runtime.NavKey
import me.rerere.rikkahub.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ConversationIntentNavigationTest {
    private val chat = Screen.Chat("conversation", text = "original", nodeId = "node", assistantId = "assistant")

    @Test
    fun classicModeKeepsTopConversationWithExistingArguments() {
        val stack = mutableListOf<NavKey>(chat)

        Navigator(stack).navigateToConversationFromIntent(chat.id)

        assertSame(chat, stack.single())
    }

    @Test
    fun classicModePushesConversationWhenItIsNotOnTop() {
        val stack = mutableListOf<NavKey>(chat, Screen.History)

        Navigator(stack).navigateToConversationFromIntent(chat.id)

        assertEquals(listOf(chat, Screen.History, Screen.Chat(chat.id)), stack)
    }

    @Test
    fun imModeKeepsCurrentChatAndOpensAnotherDirectlyAboveHome() {
        val stack = mutableListOf<NavKey>(Screen.Home, chat)
        val navigator = Navigator(stack)

        navigator.navigateToConversationFromIntent(chat.id)
        assertSame(chat, stack.last())

        stack.add(Screen.History)
        navigator.navigateToConversationFromIntent("another")
        assertEquals(listOf(Screen.Home, Screen.Chat("another")), stack)
    }
}
