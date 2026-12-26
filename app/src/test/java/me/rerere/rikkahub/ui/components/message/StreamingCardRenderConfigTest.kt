package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.enhancement.cards.CardRenderConfig
import me.rerere.rikkahub.enhancement.extensions.ExtensionRenderResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingCardRenderConfigTest {
    private val enabledConfig = CardRenderConfig(
        enabled = true,
        autoRenderFencedHtml = true,
        allowExternalResources = false,
        maxActiveCards = 3,
    )

    @Test
    fun `assistant keeps card render config while streaming`() {
        assertEquals(
            enabledConfig,
            resolveStreamingCardRenderConfig(
                role = MessageRole.ASSISTANT,
                loading = true,
                cardConfig = enabledConfig,
            ),
        )
        assertEquals(
            enabledConfig,
            resolveStreamingCardRenderConfig(
                role = MessageRole.ASSISTANT,
                loading = false,
                cardConfig = enabledConfig,
            ),
        )
    }

    @Test
    fun `user message suppresses card render config only while loading`() {
        assertNull(
            resolveStreamingCardRenderConfig(
                role = MessageRole.USER,
                loading = true,
                cardConfig = enabledConfig,
            ),
        )
        assertEquals(
            enabledConfig,
            resolveStreamingCardRenderConfig(
                role = MessageRole.USER,
                loading = false,
                cardConfig = enabledConfig,
            ),
        )
    }

    @Test
    fun `external resources stay disabled across the first extension transformation`() {
        val config = enabledConfig.copy(allowExternalResources = true)
        val isolated = config.copy(allowExternalResources = false)
        assertEquals(config, resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, true, config))
        assertEquals(
            isolated,
            resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, true, config, extensionsEnabled = true),
        )
        assertEquals(
            isolated,
            resolveStreamingCardRenderConfig(
                MessageRole.ASSISTANT,
                true,
                config,
                extensionsEnabled = true,
                transformed = true
            ),
        )
        assertEquals(
            isolated,
            resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, false, config, extensionsEnabled = true),
        )
        assertEquals(
            isolated,
            resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, false, config, transformed = true),
        )
    }

    @Test
    fun `extension placeholders do not expose source tokens`() {
        val snapshot = preview("Before\n<hud>pri", "Before\n[Rendering preview]")

        assertEquals(snapshot.result, resolveStreamingExtensionResult("Before\n<hud>private", snapshot, loading = true))
    }

    @Test
    fun `extension result keeps its closing fence without a trailing newline`() {
        val snapshot = preview("Before\n<hud>Ready</hud>", "Before\n```rikka-card\n<div>Ready</div>\n```")

        assertEquals(
            snapshot.result,
            resolveStreamingExtensionResult(snapshot.input + " more", snapshot, loading = true)
        )
    }

    @Test
    fun `tokens extend unchanged trailing prose without waiting for the extension`() {
        val snapshot = preview("<hud>Ready</hud>\nMore", "```rikka-card\n<div>Ready</div>\n```\nMore")

        assertEquals(
            snapshot.result.copy(text = snapshot.result.text + " text"),
            resolveStreamingExtensionResult(snapshot.input + " text", snapshot, loading = true),
        )
        for (delta in listOf(
            " <hud",
            " [card",
            " `",
            " ~",
            "\nnext line",
            "\n&lt;html&gt;&lt;body&gt;Card&lt;/body&gt;&lt;/html&gt;",
            " &lt;div&gt;"
        )) {
            assertEquals(
                delta,
                snapshot.result,
                resolveStreamingExtensionResult(snapshot.input + delta, snapshot, loading = true),
            )
        }
    }

    @Test
    fun `tokens cannot extend an ambiguous trailing line even if it is unchanged`() {
        for (tail in listOf("", " ```", " ~~~", " > quote", "prefix <hud", "prefix [card")) {
            val snapshot = preview("source\n$tail", "preview\n$tail")
            assertEquals(
                tail,
                snapshot.result,
                resolveStreamingExtensionResult(snapshot.input + " more", snapshot, true)
            )
        }
        val snapshot = preview("source", "preview")
        assertEquals(snapshot.result, resolveStreamingExtensionResult("source more", snapshot, loading = true))
    }

    @Test
    fun `rewrites keep the previous preview through the final render handoff`() {
        val snapshot = preview("<hud>Sta", "[Rendering preview]")
        val rewritten = "Changed prefix\n<hud>Status</hud>"

        assertEquals(snapshot.result, resolveStreamingExtensionResult(rewritten, snapshot, loading = true))
        assertEquals(snapshot.result, resolveStreamingExtensionResult(rewritten, snapshot, loading = false))
        assertEquals(
            snapshot.result,
            resolveStreamingExtensionResult(snapshot.input + "tus</hud>", snapshot, loading = false),
        )

        val final = snapshot.copy(input = rewritten, streaming = false)
        assertEquals(final.result, resolveStreamingExtensionResult(rewritten, final, loading = false))
        assertEquals(
            ExtensionRenderResult("Edited", transformed = false),
            resolveStreamingExtensionResult("Edited", final, loading = false),
        )
    }

    @Test
    fun `untransformed prefixes render new text immediately`() {
        val snapshot =
            StreamingExtensionSnapshot("Plain", ExtensionRenderResult("Plain", transformed = false), streaming = true)
        val input = "Plain <hud"

        assertEquals(
            ExtensionRenderResult(input, transformed = false),
            resolveStreamingExtensionResult(input, null, true)
        )
        assertEquals(
            ExtensionRenderResult(input, transformed = false),
            resolveStreamingExtensionResult(input, snapshot, true)
        )
        assertEquals(snapshot.result, resolveStreamingExtensionResult(snapshot.input, snapshot, true))
    }

    @Test
    fun `closing tag wakes extension throttle on closing delimiter instead of premature prefix`() {
        assertFalse(hasAppendedExtensionBoundary("<hud>status", "<hud>status</"))
        assertFalse(hasAppendedExtensionBoundary("<hud>status</", "<hud>status</hud"))
        assertTrue(hasAppendedExtensionBoundary("<hud>status</hud", "<hud>status</hud>"))
        assertFalse(hasAppendedExtensionBoundary("<hud>status</hud>\n", "<hud>status</hud>\n后续正文"))
    }

    @Test
    fun `closing fence and bracket tags wake extension throttle`() {
        assertTrue(hasAppendedExtensionBoundary("```rikka-card\n<div/>\n``", "```rikka-card\n<div/>\n```"))
        assertTrue(hasAppendedExtensionBoundary("[card]body[/card", "[card]body[/card]"))
        assertTrue(hasAppendedExtensionBoundary("~~~rikka-card\n<div/>\n~~", "~~~rikka-card\n<div/>\n~~~"))
    }

    private fun preview(input: String, output: String) =
        StreamingExtensionSnapshot(input, ExtensionRenderResult(output, transformed = true), streaming = true)
}
