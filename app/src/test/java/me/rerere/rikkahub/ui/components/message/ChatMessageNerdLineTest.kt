package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.NumberFormat

class ChatMessageNerdLineTest {
    @Test
    fun `full inline usage shows cumulative tokens and available timing and steps`() {
        val usage = TokenUsage(promptTokens = 1500, completionTokens = 125, cachedTokens = 800)
        val reply = UIMessage.assistant("reply").let {
            it.copy(
                finishedAt = it.createdAt,
                generationTimeMs = 2500,
                lastUsage = TokenUsage(promptTokens = 900, completionTokens = 25, cachedTokens = 500),
                stepCount = 3,
            )
        }
        val numbers = NumberFormat.getIntegerInstance()

        assertEquals(
            listOf(
                R.string.chat_message_usage_input to numbers.format(1500),
                R.string.chat_message_usage_cached to numbers.format(800),
                R.string.chat_message_usage_output to numbers.format(125),
                R.string.chat_message_usage_speed to "%.1f tok/s".format(50.0),
                R.string.chat_message_usage_duration to "%.1fs".format(2.5),
                R.string.chat_message_usage_step_count to numbers.format(3),
            ),
            reply.nerdStats(usage).fullUsageMetrics(),
        )
    }

    @Test
    fun `full inline usage omits zero cache unavailable timing and single step count`() {
        val usage = TokenUsage(promptTokens = 12, completionTokens = 4)
        val reply = UIMessage.assistant("reply")
        val numbers = NumberFormat.getIntegerInstance()

        assertEquals(
            listOf(
                R.string.chat_message_usage_input to numbers.format(12),
                R.string.chat_message_usage_output to numbers.format(4),
            ),
            reply.nerdStats(usage).fullUsageMetrics(),
        )
    }
}
