package me.rerere.rikkahub.ui.components.message

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.enhancement.cards.CardRenderConfig
import me.rerere.rikkahub.enhancement.extensions.ExtensionMessageRenderer
import me.rerere.rikkahub.enhancement.extensions.ExtensionRenderResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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
    fun onlySelectedAssistantHistoryCanAuthorizeAnAvatar() {
        val selected = "https://images.example/selected"
        val previous = MessageNode(
            messages = listOf(
                UIMessage.assistant("https://images.example/hidden"),
                UIMessage.assistant("avatar 阿橘 $selected"),
            ),
            selectIndex = 1,
        )
        val nodes = listOf(MessageNode.of(UIMessage.user("https://images.example/user")), previous)
        val history = previousAssistantImageUrls(nodes)
        assertEquals(setOf(selected), history)
        val otherBranch = previousAssistantImageUrls(listOf(previous.copy(selectIndex = 0)))
        assertEquals(setOf("https://images.example/hidden"), otherBranch)
        val card = """<img src="$selected"><img src="https://images.example/script">"""
        assertEquals(history, ExtensionMessageRenderer.cardImageUrls("next", card, history, false))
        assertTrue(ExtensionMessageRenderer.cardImageUrls("next", card, emptySet(), false).isEmpty())
        assertTrue(ExtensionMessageRenderer.cardImageUrls("next", "<div>local</div>", history, false).isEmpty())
    }

    @Test
    fun imagePermissionSurvivesProseButNotRewritesOrDisablingExternalResources() {
        val url = "https://cdn.example/avatar"
        val input = "avatar 阿橘 $url\n"
        val urls = setOf(url)
        val snapshot = preview(input, "<img src='$url'>").copy(imageUrls = urls)
        assertEquals(urls, snapshot.imageUrlsFor(input + "more text"))
        assertTrue(snapshot.imageUrlsFor("new response").isEmpty())
        val config = enabledConfig.copy(allowExternalResources = true)
        for (streaming in listOf(true, false)) {
            val restricted = checkNotNull(
                resolveStreamingCardRenderConfig(
                    MessageRole.ASSISTANT,
                    streaming,
                    config,
                    extensionsEnabled = true,
                    imageUrls = urls,
                )
            )
            assertFalse(restricted.allowExternalResources)
            assertTrue(restricted.hasNetworkAccess)
            assertEquals(urls, restricted.allowedImageUrls)
            assertEquals(
                restricted,
                resolveStreamingCardRenderConfig(
                    MessageRole.ASSISTANT,
                    streaming,
                    config,
                    transformed = true,
                    imageUrls = urls
                ),
            )
            assertEquals(
                enabledConfig,
                resolveStreamingCardRenderConfig(
                    MessageRole.ASSISTANT,
                    streaming,
                    enabledConfig,
                    true,
                    imageUrls = urls
                ),
            )
            assertEquals(
                config,
                resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, streaming, config, imageUrls = urls),
            )
        }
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
            "\rnext line",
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
        for (tail in listOf("", " ```", " ~~~", " > quote", "prefix <hud", "prefix [card", "prefix &lt;")) {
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
    fun `rewritten and wrapped prose never append raw tokens`() {
        for (snapshot in listOf(
            preview("Text", "TEXT"),
            preview("source\nText", "<div>\nText</div>"),
            preview("<hud>pri", "[Rendering preview]"),
        )) {
            assertEquals(snapshot.result, resolveStreamingExtensionResult(snapshot.input + " more", snapshot, true))
        }
    }

    @Test
    fun `a changed prefix cannot pass through even after an untransformed render`() {
        val snapshot = StreamingExtensionSnapshot("Text", ExtensionRenderResult("Text", false), streaming = true)
        assertEquals(snapshot.result, resolveStreamingExtensionResult("Changed prefix <hud>private", snapshot, true))
    }

    @Test
    fun `idle renderer processes prose and markup without advancing time`() = runTest {
        val texts = listOf("Text", "Text more", "Text more <hud>private", "Text more <hud>private</hud>")
        val input = mutableStateOf(texts.first())
        val rendered = mutableListOf<String>()
        backgroundScope.launch {
            collectStreamingExtensionInputs({ input.value }, Mutex()) { rendered += it }
        }
        testScheduler.runCurrent()
        for (text in texts.drop(1)) {
            Snapshot.withMutableSnapshot { input.value = text }
            testScheduler.runCurrent()
        }
        assertEquals(texts, rendered)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `slow render completes before only the newest pending text runs`() = runTest {
        val input = mutableStateOf("a")
        val release = CompletableDeferred<Unit>()
        val rendered = mutableListOf<String>()
        backgroundScope.launch {
            collectStreamingExtensionInputs({ input.value }, Mutex()) { text ->
                if (text == "a") release.await()
                rendered += text
            }
        }
        testScheduler.runCurrent()
        for (text in listOf("ab", "abc", "abcd")) {
            Snapshot.withMutableSnapshot { input.value = text }
            testScheduler.runCurrent()
        }
        assertEquals(emptyList<String>(), rendered)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(listOf("a", "abcd"), rendered)
    }

    @Test
    fun `waiting for the render lock reads the newest text exactly once`() = runTest {
        val input = mutableStateOf("old")
        val mutex = Mutex(locked = true)
        val rendered = mutableListOf<String>()
        backgroundScope.launch {
            collectStreamingExtensionInputs({ input.value }, mutex) { rendered += it }
        }
        testScheduler.runCurrent()
        Snapshot.withMutableSnapshot { input.value = "new" }
        testScheduler.runCurrent()
        assertEquals(emptyList<String>(), rendered)
        mutex.unlock()
        testScheduler.runCurrent()
        assertEquals(listOf("new"), rendered)
    }

    @Test
    fun `final collector renders identical streaming text again`() = runTest {
        val mutex = Mutex()
        val rendered = mutableListOf<Pair<String, Boolean>>()
        fun startCollector(streaming: Boolean) = backgroundScope.launch {
            collectStreamingExtensionInputs({ "same" }, mutex) { rendered += it to streaming }
        }

        val streaming = startCollector(true)
        testScheduler.runCurrent()
        streaming.cancelAndJoin()
        startCollector(false)
        testScheduler.runCurrent()
        assertEquals(listOf("same" to true, "same" to false), rendered)
    }

    private fun preview(input: String, output: String) =
        StreamingExtensionSnapshot(input, ExtensionRenderResult(output, transformed = true), streaming = true)
}
