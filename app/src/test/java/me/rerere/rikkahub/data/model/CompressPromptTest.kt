package me.rerere.rikkahub.data.model

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class CompressPromptTest {
    @Test
    fun `older assistants default to empty compression instructions`() {
        val assistant = Json.decodeFromString<Assistant>("""{"name":"Narrator"}""")

        assertEquals("Narrator", assistant.name)
        assertEquals("", assistant.compressPrompt)
    }

    @Test
    fun `nonblank instructions are appended to the built-in prompt in both modes`() {
        val instructions = "Preserve plot continuity.\nTrack character states."

        for (midTurn in listOf(false, true)) {
            val builtIn = buildCompressPrompt("", "English", midTurn)

            assertEquals(
                "$builtIn\n\nAdditional instructions from user: $instructions",
                buildCompressPrompt(instructions, "English", midTurn),
            )
        }
    }

    @Test
    fun `blank instructions leave the built-in prompt unchanged`() {
        assertEquals(buildCompressPrompt("", "English"), buildCompressPrompt(" \n", "English"))
    }
}
